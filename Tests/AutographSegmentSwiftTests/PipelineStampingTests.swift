import Autograph
import Segment
import UIKit
import XCTest

@testable import AutographSegmentSwift

/// #347, end to end: a real `Analytics`, a real Autograph tracker over `SegmentTransport`, and the
/// `AutographSegmentBridge` stamping plugin in between. Events are read at an `.after` plugin, i.e.
/// as the destinations received them.
final class PipelineStampingTests: XCTestCase {

    private var analytics: Analytics!
    private var capture: CapturePlugin!
    private var tracker: Tracker!

    override func setUp() {
        super.setUp()
        // A unique write key per test: analytics-swift refuses a second live instance with the same one.
        let configuration = Configuration(writeKey: "autograph-test-\(UUID().uuidString)")
            .autoAddSegmentDestination(false)
            .trackApplicationLifecycleEvents(true)
            .flushAt(10_000)
        analytics = Analytics(configuration: configuration)
        capture = CapturePlugin()
        analytics.add(plugin: capture)
        tracker = AutographKt.Autograph { config in
            config.transport(transport: SegmentTransport(bridge: AutographSegmentBridge(analytics: self.analytics)))
            config.store = InMemorySeqStore()
        }
        analytics.waitUntilStarted()
        capture.clear()
    }

    override func tearDown() {
        tracker.close()
        tracker = nil
        analytics = nil
        super.tearDown()
    }

    /// The lifecycle events analytics-swift generates itself, fired by the real UIApplication
    /// notifications its lifecycle monitor listens to, take their `seq` from the tracker's own source.
    func testLifecycleEventsCarryTheEnvelopeInTheTrackersSequence() {
        tracker.track(name: "Before Background", properties: [:], target: nil)
        post(UIApplication.didEnterBackgroundNotification)
        post(UIApplication.willEnterForegroundNotification)
        tracker.identify(userId: "user-1", traits: [:])
        analytics.track(name: "Direct Call") // an app calling analytics-swift directly is stamped too
        analytics.group(groupId: "g-1")
        analytics.alias(newId: "user-2")
        // analytics-swift may re-check settings on foreground and hold events until then; wait for replay.
        waitUntil { self.capture.events.count >= 8 }

        let events = capture.events
        let names = events.map(\.name)
        XCTAssertEqual(
            names,
            ["Before Background", "Application Backgrounded", "Application Opened", "Application Foregrounded", "identify", "Direct Call", "group", "alias"],
            "the lifecycle monitor must have fired; the rest of the test reads these events"
        )
        XCTAssertEqual(events.map(\.seq), [1, 2, 3, 4, 5, 6, 7, 8], "one sequence, no collision, no gap")
        for event in events {
            XCTAssertEqual(event.messageId, event.eventId, "\(event.name): messageId is the Autograph event_id")
        }
        XCTAssertEqual(Set(events.compactMap(\.sessionId)).count, 1)
    }

    /// reset() rotates the session before it returns. An event analytics-swift is still holding (before
    /// settings load, or while a plugin pauses it) is stamped only when it is replayed, so it lands in
    /// the new session even though it was fired before the reset — the documented limit, pinned here.
    func testResetRotatesAtOnceEvenWhileEventsAreHeld() {
        tracker.track(name: "X", properties: [:], target: nil)
        let waiting = Waiter()
        analytics.pauseEventProcessing(plugin: waiting)
        // analytics-swift delivers the paused state to its startup queue on the main queue, later.
        waitUntil { self.analytics.find(pluginType: StartupQueue.self)?.running == false }
        tracker.track(name: "A", properties: [:], target: nil)
        tracker.reset()
        tracker.track(name: "B", properties: [:], target: nil)
        XCTAssertEqual(capture.events.map(\.name), ["X"], "A and B must have been held for this test to mean anything")

        let heldUntil = Date().addingTimeInterval(0.2)
        RunLoop.main.run(until: heldUntil)
        analytics.resumeEventProcessing(plugin: waiting)
        waitUntil { self.capture.events.count >= 3 }

        let events = capture.events
        XCTAssertEqual(events.map(\.name), ["X", "A", "B"])
        XCTAssertNotEqual(events[0].sessionId, events[1].sessionId, "the reset rotated before A was replayed")
        XCTAssertEqual(events[1].sessionId, events[2].sessionId)
        XCTAssertEqual(events.map(\.seq), [1, 1, 2])
        let fired = EnvelopeStamp.epochMillis(events[1].instrumentation?["event_timestamp"] as? String)
        XCTAssertLessThan(fired ?? .max, Int64(heldUntil.timeIntervalSince1970 * 1000), "event_timestamp is when A was fired, not its replay")
        let sessionStart = (events[1].instrumentation?["session_start"] as? NSNumber)?.int64Value
        // A was fired before reset() opened the session. analytics-swift's timestamp is rounded to the
        // millisecond and the session's start truncated, so allow one millisecond either way.
        XCTAssertLessThanOrEqual(fired ?? .max, (sessionStart ?? .min) + 1, "the tell-tale of a held event: fired before its session started")
    }

    /// The new session reaches the store before reset() returns: a tracker built afterwards on the same
    /// store, with no event in between, does not restore the old one. (That the store is flushed is
    /// core's `Stamper` to guarantee; an in-memory store cannot show it.)
    func testResetReachesTheStoreBeforeItReturns() {
        let store = InMemorySeqStore()
        let first = AutographKt.Autograph { config in
            config.transport(transport: SegmentTransport(bridge: AutographSegmentBridge(analytics: self.analytics)))
            config.store = store
        }
        first.track(name: "Before", properties: [:], target: nil)
        first.reset()
        first.close()
        let second = AutographKt.Autograph { config in
            config.transport(transport: SegmentTransport(bridge: AutographSegmentBridge(analytics: self.analytics)))
            config.store = store
        }
        defer { second.close() }
        second.track(name: "After", properties: [:], target: nil)

        let events = capture.events
        XCTAssertEqual(events.map(\.name), ["Before", "After"])
        XCTAssertNotEqual(events[0].sessionId, events[1].sessionId)
        XCTAssertEqual(events[1].seq, 1)
    }

    /// An app with its own Kotlin framework (#345) writes a bridge for that framework's `SegmentBridge` and
    /// forwards to `AutographSegmentBridge`, passing a stamper that is not an `Autograph.xcframework` type.
    func testABridgeForwardingFromTheAppsOwnFrameworkStampsEveryEvent() {
        let own = AutographKt.Autograph { config in
            config.transport(transport: SegmentTransport(bridge: AppSegmentBridge(analytics: self.analytics)))
            config.store = InMemorySeqStore()
        }
        defer { own.close() }
        own.track(name: "Forwarded", properties: [:], target: nil)
        analytics.track(name: "Direct Call")

        let events = capture.events
        XCTAssertEqual(events.map(\.name), ["Forwarded", "Direct Call"])
        XCTAssertEqual(events.map(\.seq), [1, 2])
        for event in events {
            XCTAssertNotNil(event.eventId)
            XCTAssertEqual(event.messageId, event.eventId)
        }
        XCTAssertEqual(
            analytics.findAll(pluginType: AutographStampPlugin.self)?.count, 1,
            "it replaces the plugin of the tracker built in setUp, as connect(stamper:) does"
        )
    }

    /// Metadata the core hands over (a screen view's id here) is merged into the stamped block.
    func testMetadataIsMergedIntoTheStampedInstrumentation() {
        AutographScreenCapture(tracker: tracker, scopeStack: ScopeStack()).appeared(name: "Detail")

        let screen = capture.events.first { $0.type == "screen" }
        XCTAssertNotNil(screen?.eventId)
        XCTAssertNotNil(screen?.instrumentation?["screen_view_id"] as? String)
        XCTAssertEqual(screen?.messageId, screen?.eventId)
    }

    /// An event that already carries a stamped block (a replay through `process(event:)`) is not stamped again.
    func testAnAlreadyStampedEventIsNotStampedAgain() {
        var event = TrackEvent(event: "Replayed", properties: nil)
        event.messageId = "evt-original"
        event.timestamp = EnvelopeStamp.iso8601(Date())
        event.context = try? JSON(["instrumentation": ["event_id": "evt-original", "seq": 41]])
        analytics.process(event: event)
        tracker.track(name: "Next", properties: [:], target: nil)

        let events = capture.events
        XCTAssertEqual(events.first?.messageId, "evt-original")
        XCTAssertEqual(events.first?.seq, 41)
        XCTAssertEqual(events.last?.seq, 1, "the replay consumed no sequence number")
    }

    /// A second tracker on the same Analytics replaces the first one's plugin rather than queueing behind it.
    func testReconnectingReplacesThePlugin() {
        let second = AutographKt.Autograph { config in
            config.transport(transport: SegmentTransport(bridge: AutographSegmentBridge(analytics: self.analytics)))
            config.store = InMemorySeqStore()
        }
        defer { second.close() }
        XCTAssertEqual(analytics.findAll(pluginType: AutographStampPlugin.self)?.count, 1)

        // The first tracker is still open; its reset sends nothing through the pipeline.
        tracker.reset()
        second.track(name: "After", properties: [:], target: nil)
        XCTAssertEqual(capture.events.map(\.name), ["After"])
    }

    /// reset() sends nothing through analytics-swift's pipeline: an app plugin added before the tracker
    /// sees only the app's events, and the session rotates whatever that plugin does.
    func testResetSendsNothingThroughThePipeline() {
        let configuration = Configuration(writeKey: "autograph-test-\(UUID().uuidString)")
            .autoAddSegmentDestination(false)
            .trackApplicationLifecycleEvents(false)
        let observed = Analytics(configuration: configuration)
        let earlier = Recorder()
        observed.add(plugin: earlier)
        let seen = CapturePlugin()
        observed.add(plugin: seen)
        let observedTracker = AutographKt.Autograph { config in
            config.transport(transport: SegmentTransport(bridge: AutographSegmentBridge(analytics: observed)))
            config.store = InMemorySeqStore()
        }
        defer { observedTracker.close() }
        observed.waitUntilStarted()

        observedTracker.track(name: "A", properties: [:], target: nil)
        observedTracker.reset()
        observedTracker.track(name: "B", properties: [:], target: nil)

        XCTAssertEqual(earlier.names, ["A", "B"])
        let events = seen.events
        XCTAssertEqual(events.map(\.name), ["A", "B"])
        XCTAssertNotEqual(events[0].sessionId, events[1].sessionId)
        XCTAssertEqual(events.map(\.seq), [1, 1])
    }

    /// An app plugin added before the tracker that holds events and replays them later (a consent
    /// manager waiting for the user's choice) holds them past the reset too: they are stamped on replay,
    /// into the new session — the same documented limit as analytics-swift's startup queue.
    func testEventsAnEarlierPluginBuffersAcrossAResetLandInTheNewSession() {
        let configuration = Configuration(writeKey: "autograph-test-\(UUID().uuidString)")
            .autoAddSegmentDestination(false)
            .trackApplicationLifecycleEvents(false)
        let buffered = Analytics(configuration: configuration)
        let buffer = Buffer()
        buffered.add(plugin: buffer)
        let seen = CapturePlugin()
        buffered.add(plugin: seen)
        let bufferedTracker = AutographKt.Autograph { config in
            config.transport(transport: SegmentTransport(bridge: AutographSegmentBridge(analytics: buffered)))
            config.store = InMemorySeqStore()
        }
        defer { bufferedTracker.close() }
        buffered.waitUntilStarted()

        bufferedTracker.track(name: "A", properties: [:], target: nil)
        bufferedTracker.reset()
        bufferedTracker.track(name: "B", properties: [:], target: nil)
        XCTAssertTrue(seen.events.isEmpty, "the buffer must have held the events")
        buffer.release(into: buffered)
        waitUntil { seen.events.count >= 2 }

        let events = seen.events
        XCTAssertEqual(events.map(\.name), ["A", "B"])
        XCTAssertEqual(events[0].sessionId, events[1].sessionId, "both were stamped after the rotation")
        XCTAssertEqual(events.map(\.seq), [1, 2])
    }

    private func post(_ name: Notification.Name) {
        // The monitor observes with `object: UIApplication.shared`; posting from it reaches the observer
        // either way (an observer registered with a nil object receives every sender).
        NotificationCenter.default.post(name: name, object: UIApplication.shared)
    }

    private func waitUntil(timeout: TimeInterval = 5, _ condition: @escaping () -> Bool) {
        let deadline = Date().addingTimeInterval(timeout)
        while !condition() && Date() < deadline {
            RunLoop.main.run(until: Date().addingTimeInterval(0.01))
        }
    }
}

private final class Recorder: Plugin {
    let type: PluginType = .before
    weak var analytics: Analytics?
    private let lock = NSLock()
    private var seen: [String] = []
    var names: [String] {
        lock.lock()
        defer { lock.unlock() }
        return seen
    }
    func execute<T: RawEvent>(event: T?) -> T? {
        if let track = event as? TrackEvent {
            lock.lock()
            seen.append(track.event)
            lock.unlock()
        }
        return event
    }
}

/// Holds every event until `release`, then replays them in order through `process(event:)`, the way a
/// consent manager does once the user has chosen.
private final class Buffer: Plugin {
    let type: PluginType = .before
    weak var analytics: Analytics?
    private let lock = NSLock()
    private var holding = true
    private var held: [RawEvent] = []

    func execute<T: RawEvent>(event: T?) -> T? {
        guard let event else { return nil }
        lock.lock()
        defer { lock.unlock() }
        guard holding else { return event }
        held.append(event)
        return nil
    }

    func release(into analytics: Analytics) {
        lock.lock()
        holding = false
        let replay = held
        held.removeAll()
        lock.unlock()
        for event in replay {
            switch event {
            case let track as TrackEvent: analytics.process(event: track)
            case let screen as ScreenEvent: analytics.process(event: screen)
            case let identify as IdentifyEvent: analytics.process(event: identify)
            default: break
            }
        }
    }
}

private final class Waiter: WaitingPlugin {
    let type: PluginType = .utility
    weak var analytics: Analytics?
}

private final class CapturePlugin: Plugin {
    struct Captured {
        let type: String?
        let name: String
        let messageId: String?
        let instrumentation: [String: Any]?
        var eventId: String? { instrumentation?["event_id"] as? String }
        var sessionId: String? { instrumentation?["session_id"] as? String }
        var seq: Int? { instrumentation?["seq"] as? Int }
    }

    let type: PluginType = .after
    weak var analytics: Analytics?
    private let lock = NSLock()
    private var captured: [Captured] = []

    var events: [Captured] {
        lock.lock()
        defer { lock.unlock() }
        return captured
    }

    func clear() {
        lock.lock()
        captured.removeAll()
        lock.unlock()
    }

    func execute<T: RawEvent>(event: T?) -> T? {
        guard let event else { return nil }
        let name: String
        switch event {
        case let track as TrackEvent: name = track.event
        case let screen as ScreenEvent: name = screen.name ?? "screen"
        default: name = event.type ?? "?"
        }
        let instrumentation = event.context?.dictionaryValue?["instrumentation"] as? [String: Any]
        lock.lock()
        captured.append(Captured(type: event.type, name: name, messageId: event.messageId, instrumentation: instrumentation))
        lock.unlock()
        return event
    }
}

/// Stands in for the class an app writes against its own framework: the README's forwarding bridge.
private final class AppSegmentBridge: NSObject, SegmentBridge {
    private let segment: AutographSegmentBridge

    init(analytics: Analytics) { segment = AutographSegmentBridge(analytics: analytics) }

    func connect(stamper: SegmentStamper) { segment.connect(stamping: AppStamper(stamper)) }
    func track(name: String, propertiesJson: String, metadataJson: String) {
        segment.track(name: name, propertiesJson: propertiesJson, metadataJson: metadataJson)
    }
    func screen(name: String, propertiesJson: String, metadataJson: String) {
        segment.screen(name: name, propertiesJson: propertiesJson, metadataJson: metadataJson)
    }
    func identify(userId: String, traitsJson: String) { segment.identify(userId: userId, traitsJson: traitsJson) }
    func flush() { segment.flush() }
    func reset() { segment.reset() }
}

private final class AppStamp: AutographSegmentStamped {
    let eventId: String
    let instrumentationJson: String
    init(_ stamp: SegmentStamp) {
        eventId = stamp.eventId
        instrumentationJson = stamp.instrumentationJson
    }
}

private final class AppStamper: AutographSegmentStamping {
    private let stamper: SegmentStamper
    init(_ stamper: SegmentStamper) { self.stamper = stamper }
    func stamp(eventTimestampMillis: Int64) -> AppStamp? {
        stamper.stamp(eventTimestampMillis: eventTimestampMillis).map(AppStamp.init)
    }
    func stampNow() -> AppStamp? { stamper.stampNow().map(AppStamp.init) }
}
