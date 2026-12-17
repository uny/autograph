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

    /// While analytics-swift is not running (before settings load, or while a plugin pauses it) events
    /// are held and replayed later, and only then stamped. A reset in that window must still split
    /// the session exactly where the app called it.
    func testResetWhileEventsAreHeldSplitsTheSessionInCallOrder() {
        let waiting = Waiter()
        analytics.pauseEventProcessing(plugin: waiting)
        // analytics-swift delivers the paused state to its startup queue on the main queue, later.
        waitUntil { self.analytics.find(pluginType: StartupQueue.self)?.running == false }
        tracker.track(name: "A", properties: [:], target: nil)
        tracker.reset()
        tracker.track(name: "B", properties: [:], target: nil)
        XCTAssertTrue(capture.events.isEmpty, "the events must have been held for this test to mean anything")

        let heldUntil = Date().addingTimeInterval(0.2)
        RunLoop.main.run(until: heldUntil)
        analytics.resumeEventProcessing(plugin: waiting)
        waitUntil { self.capture.events.count >= 2 }

        let events = capture.events
        XCTAssertEqual(events.map(\.name), ["A", "B"], "the rotation marker never reaches a destination")
        XCTAssertNotEqual(events[0].sessionId, events[1].sessionId)
        XCTAssertEqual(events[1].seq, 1, "B opens the new session")
        let fired = EnvelopeStamp.epochMillis(events[0].instrumentation?["event_timestamp"] as? String)
        XCTAssertLessThan(fired ?? .max, Int64(heldUntil.timeIntervalSince1970 * 1000), "event_timestamp is when A was fired, not its replay")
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

        // The first tracker is still open; its reset must not leak the rotation marker to destinations.
        tracker.reset()
        second.track(name: "After", properties: [:], target: nil)
        XCTAssertEqual(capture.events.map(\.name), ["After"])
    }

    /// A marker still held when a second tracker replaces the plugin must not reach destinations, nor
    /// rotate the new tracker's session.
    func testAHeldMarkerOutlivingItsPluginIsDropped() {
        let waiting = Waiter()
        analytics.pauseEventProcessing(plugin: waiting)
        waitUntil { self.analytics.find(pluginType: StartupQueue.self)?.running == false }
        tracker.reset()
        let second = AutographKt.Autograph { config in
            config.transport(transport: SegmentTransport(bridge: AutographSegmentBridge(analytics: self.analytics)))
            config.store = InMemorySeqStore()
        }
        defer { second.close() }
        second.track(name: "One", properties: [:], target: nil)
        analytics.resumeEventProcessing(plugin: waiting)
        waitUntil { self.capture.events.count >= 1 }
        second.track(name: "Two", properties: [:], target: nil)

        let events = capture.events
        XCTAssertEqual(events.map(\.name), ["One", "Two"])
        XCTAssertEqual(events.map(\.seq), [1, 2], "the other tracker's reset did not rotate this session")
        XCTAssertEqual(events[0].sessionId, events[1].sessionId)
    }

    /// An app plugin added before the tracker that drops unknown events (a tracking-plan allowlist) also
    /// drops the rotation marker. The session must rotate anyway, running and while events are held.
    func testResetSurvivesAnEarlierPluginDroppingTheMarker() {
        let configuration = Configuration(writeKey: "autograph-test-\(UUID().uuidString)")
            .autoAddSegmentDestination(false)
            .trackApplicationLifecycleEvents(false)
        let filtered = Analytics(configuration: configuration)
        filtered.add(plugin: Allowlist(allowed: ["A", "B", "C", "D"]))
        let seen = CapturePlugin()
        filtered.add(plugin: seen)
        let filteredTracker = AutographKt.Autograph { config in
            config.transport(transport: SegmentTransport(bridge: AutographSegmentBridge(analytics: filtered)))
            config.store = InMemorySeqStore()
        }
        defer { filteredTracker.close() }
        filtered.waitUntilStarted()

        filteredTracker.track(name: "A", properties: [:], target: nil)
        filteredTracker.reset()
        filteredTracker.track(name: "B", properties: [:], target: nil)

        let waiting = Waiter()
        filtered.pauseEventProcessing(plugin: waiting)
        waitUntil { filtered.find(pluginType: StartupQueue.self)?.running == false }
        filteredTracker.track(name: "C", properties: [:], target: nil)
        filteredTracker.reset()
        RunLoop.main.run(until: Date().addingTimeInterval(0.01)) // D lands in a later millisecond
        filteredTracker.track(name: "D", properties: [:], target: nil)
        filtered.resumeEventProcessing(plugin: waiting)
        waitUntil { seen.events.count >= 4 }

        let events = seen.events
        XCTAssertEqual(events.map(\.name), ["A", "B", "C", "D"])
        XCTAssertNotEqual(events[0].sessionId, events[1].sessionId, "running: rotated although the marker was dropped")
        XCTAssertEqual(events[1].sessionId, events[2].sessionId)
        XCTAssertNotEqual(events[2].sessionId, events[3].sessionId, "held: rotated before the first later event")
        XCTAssertEqual(events.map(\.seq), [1, 1, 2, 1])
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

private final class Allowlist: Plugin {
    let type: PluginType = .before
    weak var analytics: Analytics?
    let allowed: Set<String>
    init(allowed: Set<String>) { self.allowed = allowed }
    func execute<T: RawEvent>(event: T?) -> T? {
        guard let track = event as? TrackEvent else { return event }
        return allowed.contains(track.event) ? event : nil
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
