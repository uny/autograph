import Autograph
import Foundation
import Segment

/// Reference implementation of `SegmentBridge` (see `SegmentTransport.kt`'s `iosMain`), wiring
/// Autograph's Kotlin core to Segment's `analytics-swift` SDK.
///
/// `analytics-swift`'s event model (`RawEvent`/`TrackEvent`) is built on Swift structs and
/// generics, neither of which bridge to Objective-C — so Kotlin/Native can't call into it
/// directly, even via a direct SwiftPM dependency. This adapter is plain Swift: it conforms to
/// the `SegmentBridge` protocol Kotlin exports through `Autograph.xcframework`, and
/// internally drives `analytics-swift`'s ordinary (non-ObjC) Swift API.
///
/// On `connect` it adds a `.before` plugin to `analytics` that stamps every event passing through
/// the timeline — the tracker's and the ones analytics-swift generates itself, such as its lifecycle
/// events — the way `AutographPlugin` does on Android (#347). Build the tracker right after
/// `Analytics`, before the app finishes launching: an event analytics-swift delivers before the plugin
/// is added carries no envelope. Events its startup queue holds until settings load are not yet
/// delivered, so they are stamped when replayed.
public final class AutographSegmentBridge: NSObject, SegmentBridge {

    private let analytics: Analytics
    private let lock = NSLock()
    private var plugin: AutographStampPlugin?

    public init(analytics: Analytics) {
        self.analytics = analytics
    }

    public func connect(stamper: SegmentStamper) {
        let added = AutographStampPlugin(stamper: stamper)
        // One stamping plugin per Analytics: the last tracker connected owns the sequence. A second
        // plugin behind the first would never stamp (the first marks every event), so its tracker's
        // reset() would rotate a session no event uses.
        for existing in analytics.findAll(pluginType: AutographStampPlugin.self) ?? [] {
            analytics.remove(plugin: existing)
        }
        analytics.add(plugin: added)
        lock.lock()
        plugin = added
        lock.unlock()
    }

    public func track(name: String, propertiesJson: String, metadataJson: String) {
        analytics.track(
            name: name,
            properties: EnvelopeStamp.decode(propertiesJson),
            enrichments: EnvelopeStamp.metadataEnrichments(metadataJson)
        )
    }

    public func screen(name: String, propertiesJson: String, metadataJson: String) {
        analytics.screen(
            title: name,
            properties: EnvelopeStamp.decode(propertiesJson),
            enrichments: EnvelopeStamp.metadataEnrichments(metadataJson)
        )
    }

    public func identify(userId: String, traitsJson: String) {
        analytics.identify(userId: userId, traits: EnvelopeStamp.decode(traitsJson))
    }

    public func flush() {
        analytics.flush()
    }

    public func reset() {
        lock.lock()
        let current = plugin
        lock.unlock()
        // The rotation goes through the timeline first, so it lands after every event analytics-swift
        // already accepted, including the ones its startup queue is holding; then the SDK's identity.
        current?.requestSessionRotation(through: analytics)
        analytics.reset()
    }
}

/// The `.before` plugin that stamps the Autograph envelope onto every event in analytics-swift's
/// timeline (see `SegmentBridge` in `SegmentTransport.kt`).
///
/// `event_timestamp` is the event's own `timestamp`, which analytics-swift sets when the event is
/// fired and keeps across a startup-queue replay; the current time is used only when it is missing.
/// A `.before` plugin the app added earlier runs first and may rewrite it or drop the event (a dropped
/// event consumes no `seq`).
///
/// Idempotent: an event whose `context.instrumentation` already has an `event_id` passes unchanged.
final class AutographStampPlugin: Plugin {
    let type: PluginType = .before
    weak var analytics: Analytics?

    static let rotationPrefix = "autograph-session-rotation-"

    private let stamper: SegmentStamper
    private let lock = NSLock()
    /// Markers this plugin sent and has not seen yet, with the epoch millis of their `reset()`.
    private var pendingRotations: [String: Int64] = [:]

    init(stamper: SegmentStamper) {
        self.stamper = stamper
    }

    /// Orders a session rotation behind the events already in the timeline: a marker event goes
    /// through `process(event:)`, which queues it behind held events while analytics-swift is not yet
    /// running, and this plugin consumes it (it reaches no destination) and rotates there.
    ///
    /// A `.before` plugin the app added earlier sees the marker and may drop it (a tracking-plan
    /// allowlist, say), and the startup queue drops its oldest events past 1000. A lost marker must not
    /// lose the rotation, so there are two fallbacks:
    /// - while analytics-swift is running, `process(event:)` is synchronous: a marker still pending when
    ///   it returns was dropped, and the session rotates right there;
    /// - while events are held, the first event fired in a later millisecond than the reset proves the
    ///   marker should already have arrived (the queue is FIFO), so the session rotates before that
    ///   event is stamped. Events fired in the reset's own millisecond keep the old session.
    func requestSessionRotation(through analytics: Analytics) {
        let installed = analytics.findAll(pluginType: AutographStampPlugin.self)?.contains { $0 === self } ?? false
        guard analytics.enabled, installed else {
            // `process(event:)` drops every event while disabled, the marker included; and once a later
            // connect has replaced this plugin, nothing would consume the marker, so it would reach
            // the destinations as a real event. This plugin's session then stamps nothing anyway.
            _ = stamper.rotateSession()
            return
        }
        let token = Self.rotationPrefix + UUID().uuidString
        let now = Date()
        let resetMillis = EnvelopeStamp.epochMillis(EnvelopeStamp.iso8601(now)) ?? Int64(now.timeIntervalSince1970 * 1000)
        lock.lock()
        pendingRotations[token] = resetMillis
        lock.unlock()
        var marker = TrackEvent(event: "Autograph Session Rotation", properties: nil)
        marker.messageId = token
        marker.timestamp = EnvelopeStamp.iso8601(now)
        let synchronous = analytics.find(pluginType: StartupQueue.self)?.running ?? true
        analytics.process(event: marker)
        if synchronous, consumeRotation(token) {
            _ = stamper.rotateSession()
        }
    }

    func execute<T: RawEvent>(event: T?) -> T? {
        guard var event else { return nil }
        if let id = event.messageId, id.hasPrefix(Self.rotationPrefix) {
            // Every stamping plugin drops a marker; only the one that sent it rotates. A marker held in the
            // startup queue can outlive its plugin (a later connect replaced it), and the replacement must
            // neither deliver it nor rotate its own tracker's session for another tracker's reset.
            if consumeRotation(id) { _ = stamper.rotateSession() }
            return nil
        }
        var context = event.context?.dictionaryValue ?? [:]
        let existing = context["instrumentation"] as? [String: Any]
        // Stricter than Android's "any instrumentation block": a block without an event_id is not a stamp.
        if existing?["event_id"] is String { return event }

        let stamp: SegmentStamp?
        if let millis = EnvelopeStamp.epochMillis(event.timestamp) {
            if consumeRotations(resetBefore: millis) { _ = stamper.rotateSession() }
            stamp = stamper.stamp(eventTimestampMillis: millis)
        } else {
            stamp = stamper.stampNow()
        }
        guard let stamp, let envelope = EnvelopeStamp.decode(stamp.instrumentationJson) else { return event }
        // A block some earlier plugin left without an `event_id` is kept, under the envelope's keys.
        context["instrumentation"] = (existing ?? [:]).merging(envelope) { _, stamped in stamped }
        // Only overwrite context on a successful re-encode: failing it must not wipe the whole context.
        // The stamp is spent by then, so that rare failure leaves a gap in `seq`.
        guard let merged = try? JSON(context) else { return event }
        event.context = merged
        event.messageId = stamp.eventId
        return event
    }

    private func consumeRotation(_ id: String) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return pendingRotations.removeValue(forKey: id) != nil
    }

    /// Removes the pending markers whose reset came strictly before `millis`; true if there were any.
    private func consumeRotations(resetBefore millis: Int64) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        let overdue = pendingRotations.filter { $0.value < millis }.keys
        overdue.forEach { pendingRotations.removeValue(forKey: $0) }
        return !overdue.isEmpty
    }
}
