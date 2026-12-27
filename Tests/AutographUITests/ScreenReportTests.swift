import Autograph
@testable import AutographUI
import XCTest

/// The rules that join SwiftUI's and UIKit's signals for one screen, in orders that SwiftUI produces but a
/// test cannot make it produce: a deep link's covered screen, and content with several signal controllers.
final class ScreenReportTests: XCTestCase {

    private final class Log { var entries: [String] = [] }

    private final class LoggedView: AutographScreenViewing {
        private let log: Log
        init(_ log: Log) { self.log = log }
        func setViewed(viewed: Bool) { log.entries.append("viewed \(viewed)") }
        func renamed(name: String) { log.entries.append("renamed \(name)") }
        func disappeared() { log.entries.append("disappeared") }
    }

    private final class LoggedCapture: AutographScreenCapturing {
        let log = Log()
        func entering(name: String) -> LoggedView {
            log.entries.append("entering \(name)")
            return LoggedView(log)
        }
    }

    private let report = ScreenReport()
    private let signal = NSObject()

    /// A new capture for a screen that a deep link covers must not put a frame on the new stack, over the one
    /// of the screen on display, until the screen is uncovered.
    func testACoveredScreenEntersANewCaptureOnlyWhenItIsUncovered() {
        let old = LoggedCapture()
        let new = LoggedCapture()
        report.signalMade(signal)
        report.appeared(ScreenBinding(name: "Home", capture: old))

        report.changed(to: ScreenBinding(name: "Home", capture: new))
        report.changed(to: ScreenBinding(name: "Renamed", capture: new))
        XCTAssertEqual(old.log.entries, ["entering Home", "disappeared"])
        XCTAssertEqual(new.log.entries, [])

        report.setOnDisplay(true, signal)
        XCTAssertEqual(new.log.entries, ["entering Renamed", "viewed true"])
    }

    /// What iOS 17 does to the root of a `NavigationStack` that starts with a path: an onDisappear while it is
    /// covered, and no onAppear when it is uncovered.
    func testAScreenThatWasNeverOnDisplayComesBackWithUIKitsSignalAlone() {
        let capture = LoggedCapture()
        report.signalMade(signal)
        report.appeared(ScreenBinding(name: "Home", capture: LoggedCapture()))
        report.disappeared()
        report.changed(to: ScreenBinding(name: "Renamed", capture: capture))
        XCTAssertEqual(capture.log.entries, [])

        report.setOnDisplay(true, signal)
        XCTAssertEqual(capture.log.entries, ["entering Renamed", "viewed true"])
        report.appeared(ScreenBinding(name: "Renamed", capture: capture))
        XCTAssertEqual(capture.log.entries.count, 2)
    }

    /// A page of a paged `TabView` that was swiped away stays a child of its controller, so UIKit's signal
    /// comes for it too when what covered the pager goes.
    func testAScreenThatDisappearedOnDisplayWaitsForOnAppear() {
        let capture = LoggedCapture()
        report.signalMade(signal)
        report.appeared(ScreenBinding(name: "Page", capture: capture))
        report.setOnDisplay(true, signal)
        report.disappeared()
        let before = capture.log.entries

        report.setOnDisplay(false, signal)
        report.setOnDisplay(true, signal)
        XCTAssertEqual(capture.log.entries, before)
    }

    /// A page of a paged `TabView`, or a row of a lazy stack, that is left while a pushed screen covers it:
    /// UIKit's signal comes for it when the user goes back, because it is still a child of its controller.
    func testAScreenLeftWhileCoveredDoesNotComeBackWithUIKitsSignalAlone() {
        let capture = LoggedCapture()
        report.signalMade(signal)
        report.appeared(ScreenBinding(name: "Page", capture: capture))
        report.setOnDisplay(true, signal)
        report.setOnDisplay(false, signal)
        report.disappeared()
        let before = capture.log.entries

        report.setOnDisplay(true, signal)
        XCTAssertEqual(capture.log.entries, before)
    }

    /// The names a Kotlin framework from another release, and other SDKs' settings, know the controller by
    /// (ADR 0001 §4).
    func testTheSignalControllerKeepsItsNames() throws {
        let controller = try XCTUnwrap(NSClassFromString("AutographScreenSignalController"))
        XCTAssertTrue(controller.instancesRespond(to: NSSelectorFromString("autographIsScreenSignal")))
    }

    /// `Group { A(); if flag { B() } }.autographScreen(_:)` has a controller per child, and loses one while
    /// the screen stays.
    func testTheScreenIsOnDisplayWhileAnyOfItsSignalsIs() {
        let capture = LoggedCapture()
        let second = NSObject()
        report.signalMade(signal)
        report.signalMade(second)
        report.appeared(ScreenBinding(name: "Home", capture: capture))
        report.setOnDisplay(true, signal)
        report.setOnDisplay(true, second)

        report.setOnDisplay(false, second)
        report.signalDismantled(second)
        XCTAssertFalse(capture.log.entries.contains("viewed false"))

        report.setOnDisplay(false, signal)
        XCTAssertEqual(capture.log.entries.last, "viewed false")
    }
}
