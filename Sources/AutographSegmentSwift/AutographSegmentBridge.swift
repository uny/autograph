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

    // Shared by every bridge: two trackers built at once over the same Analytics must not both find no
    // stamping plugin and each add one.
    private static let replacing = NSLock()

    public init(analytics: Analytics) {
        self.analytics = analytics
    }

    public func connect(stamper: SegmentStamper) {
        connect(stamping: stamper)
    }

    /// ``connect(stamper:)`` for a stamper from the app's own Kotlin framework. That framework has its
    /// own `SegmentBridge` protocol, which this class does not conform to; the app writes a class that
    /// does, and forwards each call here. See ``AutographSegmentStamping``.
    public func connect<Stamper: AutographSegmentStamping>(stamping stamper: Stamper) {
        // One stamping plugin per Analytics: the last tracker connected owns the sequence. A second
        // plugin behind the first would never stamp (the first marks every event), so its tracker's
        // reset() would rotate a session no event uses.
        Self.replacing.lock()
        defer { Self.replacing.unlock() }
        for existing in analytics.findAll(pluginType: AutographStampPlugin.self) ?? [] {
            analytics.remove(plugin: existing)
        }
        analytics.add(plugin: AutographStampPlugin(stamper: stamper))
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

    /// Resets analytics-swift's identity. `SegmentTransport` has already started a new session.
    public func reset() {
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

    private let stamper: any AutographSegmentStamping

    init(stamper: any AutographSegmentStamping) {
        self.stamper = stamper
    }

    func execute<T: RawEvent>(event: T?) -> T? {
        guard var event else { return nil }
        var context = event.context?.dictionaryValue ?? [:]
        let existing = context["instrumentation"] as? [String: Any]
        // Stricter than Android's "any instrumentation block": a block without an event_id is not a stamp.
        if existing?["event_id"] is String { return event }

        let stamp: (any AutographSegmentStamped)?
        if let millis = EnvelopeStamp.epochMillis(event.timestamp) {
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
}
