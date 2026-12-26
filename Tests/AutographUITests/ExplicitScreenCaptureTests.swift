import Autograph
@testable import AutographUI
import SwiftUI
import XCTest

/// Exercises the Kotlin `AutographScreenCapture` facade **through the umbrella framework, from Swift** —
/// the exact path `AutographUI`'s `.autographScreen` drives. A fast linkage + behaviour check to sit
/// under the sample-ios XCUITest that drives the real SwiftUI lifecycle.
final class ExplicitScreenCaptureTests: XCTestCase {

    /// In-memory `Tracker` (the umbrella's exported protocol, implemented in Swift the same way
    /// `AutographSegmentBridge` implements `SegmentBridge`) that records the screen views it receives.
    final class RecordingTracker: Tracker {
        var screens: [(name: String, previous: String?)] = []
        var onScreen: ((String) -> Void)?

        func screen(name: String, properties: [String: Kotlinx_serialization_jsonJsonElement]) {
            let previous = properties["previous_screen"].map { String(describing: $0) }
            screens.append((name, previous))
            onScreen?(name)
        }

        func track(name: String, properties: [String: Kotlinx_serialization_jsonJsonElement], target: String?) {}
        func identify(userId: String, traits: [String: Kotlinx_serialization_jsonJsonElement]) {}
        func close() {}
        func flush() {}
        func reset() {}
        func notifyForeground() {}
        func notifyBackground() {}
    }

    func testAppearedEmitsScreenViewWithPreviousAndDisappearedIsIdempotent() {
        let tracker = RecordingTracker()
        let capture = AutographScreenCapture(tracker: tracker, scopeStack: ScopeStack())

        let first = capture.appeared(name: "First")
        let second = capture.appeared(name: "Second")

        XCTAssertEqual(tracker.screens.map(\.name), ["First", "Second"])
        // The first screen has no previous; the second carries the first (JsonPrimitive prints quoted).
        XCTAssertNil(tracker.screens[0].previous)
        XCTAssertEqual(tracker.screens[1].previous, "\"First\"")

        // disappeared() must be safe to call more than once, in any order.
        second.disappeared()
        first.disappeared()
        second.disappeared()
        first.disappeared()
    }

    /// Returning to a screen with nothing recorded in between must not name the screen its own
    /// previous_screen — the self-previous guard, mirrored from the UIKit swizzle.
    func testReEnteringTheSameScreenHasNoSelfPrevious() {
        let tracker = RecordingTracker()
        let capture = AutographScreenCapture(tracker: tracker, scopeStack: ScopeStack())

        capture.appeared(name: "Home").disappeared()
        // Nothing else recorded; re-entering Home sees Home as the last screen.
        capture.appeared(name: "Home")

        XCTAssertEqual(tracker.screens.map(\.name), ["Home", "Home"])
        XCTAssertNil(tracker.screens[0].previous)
        XCTAssertNil(tracker.screens[1].previous, "re-entry named itself as previous_screen")
    }

    /// Drives the **real** `AutographUI` `.autographScreen` modifier through an actual SwiftUI
    /// appearance: hosting the view in a window fires `onAppear`, which must call the facade and emit
    /// the screen. This is what proves the modifier's lifecycle binding, not just the facade in
    /// isolation — the binding to `onAppear`/`onDisappear` is exactly the class of thing unit tests of
    /// the Kotlin side can't see.
    @available(iOS 14.0, *)
    @MainActor
    func testRealModifierEmitsWhenHostedAndDrivenBySwiftUI() {
        let tracker = RecordingTracker()
        let capture = AutographScreenCapture(tracker: tracker, scopeStack: ScopeStack())

        let appeared = expectation(description: "onAppear reported the screen")
        tracker.onScreen = { if $0 == "Hosted" { appeared.fulfill() } }

        let window = UIWindow(frame: UIScreen.main.bounds)
        window.rootViewController = UIHostingController(
            rootView: Color.clear
                .autographScreen("Hosted")
                .autographScreenCapture(capture)
        )
        window.makeKeyAndVisible()

        wait(for: [appeared], timeout: 5)
        XCTAssertEqual(tracker.screens.map(\.name), ["Hosted"])

        window.isHidden = true
    }

    /// What `.autographScreen` reads, changeable while the view stays mounted.
    private final class ScreenModel: ObservableObject {
        @Published var name: String
        @Published var capture: AutographScreenCapture
        @Published var path: [String] = []

        init(name: String, capture: AutographScreenCapture) {
            self.name = name
            self.capture = capture
        }
    }

    private struct ChangingScreen: View {
        @ObservedObject var model: ScreenModel

        var body: some View {
            Color.clear
                .autographScreen(model.name)
                .autographScreenCapture(model.capture)
        }
    }

    @MainActor
    private func host<Root: View>(_ root: Root) -> UIWindow {
        let window = UIWindow(frame: UIScreen.main.bounds)
        window.rootViewController = UIHostingController(rootView: root)
        window.makeKeyAndVisible()
        return window
    }

    /// Runs the main loop until `tracker` has `count` screen views, then a little longer so that an
    /// unexpected extra one is seen too.
    @MainActor
    private func settle(_ tracker: RecordingTracker, count: Int) {
        let deadline = Date().addingTimeInterval(5)
        while tracker.screens.count < count, Date() < deadline {
            RunLoop.main.run(until: Date().addingTimeInterval(0.02))
        }
        RunLoop.main.run(until: Date().addingTimeInterval(0.3))
    }

    /// A name that changes while the view stays mounted is reported as the new name, not the one it
    /// replaced, and the stack names it for the taps that follow.
    @MainActor
    func testRenamingAMountedScreenReportsTheNewName() {
        let tracker = RecordingTracker()
        let stack = ScopeStack()
        let model = ScreenModel(name: "Home", capture: AutographScreenCapture(tracker: tracker, scopeStack: stack))
        let window = host(ChangingScreen(model: model))
        defer { window.isHidden = true }
        settle(tracker, count: 1)

        model.name = "Detail"
        settle(tracker, count: 2)
        XCTAssertEqual(stack.current().screen, "Detail")

        model.name = "Third"
        settle(tracker, count: 3)
        XCTAssertEqual(stack.current().screen, "Third")

        XCTAssertEqual(tracker.screens.map(\.name), ["Home", "Detail", "Third"])
        XCTAssertEqual(tracker.screens.map(\.previous), [nil, "\"Home\"", "\"Detail\""])
    }

    /// Swapping the capture under a mounted screen (a new tracker after logout) reports the screen to
    /// the new tracker only: the old one gets nothing more, and its stack no longer names the screen.
    @MainActor
    func testSwappingTheCaptureUnderAMountedScreenReportsToTheNewTracker() {
        let old = RecordingTracker()
        let new = RecordingTracker()
        let oldStack = ScopeStack()
        let newStack = ScopeStack()
        let model = ScreenModel(name: "Home", capture: AutographScreenCapture(tracker: old, scopeStack: oldStack))
        let window = host(ChangingScreen(model: model))
        defer { window.isHidden = true }
        settle(old, count: 1)

        model.capture = AutographScreenCapture(tracker: new, scopeStack: newStack)
        settle(new, count: 1)

        XCTAssertEqual(old.screens.map(\.name), ["Home"])
        XCTAssertEqual(new.screens.map(\.name), ["Home"])
        XCTAssertNil(oldStack.current().screen)
        XCTAssertEqual(newStack.current().screen, "Home")
    }

    private struct TwoPartScreen: View {
        @ObservedObject var model: ScreenModel

        var body: some View {
            VStack {
                Group {
                    Text("A")
                    if model.name == "both" { Text("B") }
                }
                .autographScreen("Home")
            }
            .autographScreenCapture(model.capture)
        }
    }

    @MainActor
    func testAScreenStaysWhenOneOfItsPartsLeaves() {
        let tracker = RecordingTracker()
        let stack = ScopeStack()
        let model = ScreenModel(name: "both", capture: AutographScreenCapture(tracker: tracker, scopeStack: stack))
        let window = host(TwoPartScreen(model: model))
        defer { window.isHidden = true }
        settle(tracker, count: 1)

        model.name = "one"
        settle(tracker, count: 1)

        XCTAssertEqual(tracker.screens.map(\.name), ["Home"])
        XCTAssertEqual(stack.current().screen, "Home")
    }

    private struct LoadingScreen: View {
        @ObservedObject var model: ScreenModel

        var body: some View {
            VStack {
                Group {
                    if model.name == "loading" { ProgressView() } else { Text("Loaded") }
                }
                .autographScreen("Home")
            }
            .autographScreenCapture(model.capture)
        }
    }

    @MainActor
    func testAScreenStaysWhenItsContentIsReplaced() {
        let tracker = RecordingTracker()
        let stack = ScopeStack()
        let model = ScreenModel(name: "loading", capture: AutographScreenCapture(tracker: tracker, scopeStack: stack))
        let window = host(LoadingScreen(model: model))
        defer { window.isHidden = true }
        settle(tracker, count: 1)

        model.name = "loaded"
        settle(tracker, count: 1)

        XCTAssertEqual(tracker.screens.map(\.name), ["Home"])
        XCTAssertEqual(stack.current().screen, "Home")
    }

    /// `model`'s screen with "Detail" pushed over it.
    @available(iOS 16.0, *)
    private struct CoveredScreen: View {
        @ObservedObject var model: ScreenModel

        var body: some View {
            NavigationStack(path: $model.path) {
                Color.clear
                    .autographScreen(model.name)
                    .navigationDestination(for: String.self) { Color.clear.autographScreen($0) }
            }
            .autographScreenCapture(model.capture)
        }
    }

    /// A screen under a `NavigationStack` push stays mounted, so its name and capture can change while
    /// nobody is viewing it. It is not reported, and does not take the taps of the screen above it,
    /// until it is uncovered.
    @available(iOS 16.0, *)
    @MainActor
    func testChangingACoveredScreenReportsItOnlyOnceItIsShownAgain() {
        let old = RecordingTracker()
        let new = RecordingTracker()
        let oldStack = ScopeStack()
        let newStack = ScopeStack()
        let model = ScreenModel(name: "Home", capture: AutographScreenCapture(tracker: old, scopeStack: oldStack))
        model.path = ["Detail"]
        let window = host(CoveredScreen(model: model))
        defer { window.isHidden = true }
        settle(old, count: 1)
        // Home was covered before anyone saw it.
        XCTAssertEqual(old.screens.map(\.name), ["Detail"])

        model.name = "Renamed"
        settle(old, count: 1)
        XCTAssertEqual(old.screens.map(\.name), ["Detail"])
        XCTAssertEqual(oldStack.current().screen, "Detail")

        model.capture = AutographScreenCapture(tracker: new, scopeStack: newStack)
        settle(new, count: 1)
        XCTAssertEqual(new.screens.map(\.name), ["Detail"])

        model.path = []
        settle(new, count: 2)
        XCTAssertEqual(new.screens.map(\.name), ["Detail", "Renamed"])
        XCTAssertEqual(newStack.current().screen, "Renamed")
        XCTAssertEqual(old.screens.count, 1)
    }

    /// The screen on display is recorded wherever UIKit code puts SwiftUI content, not only under a
    /// `UIHostingController` that is its window's root.
    @MainActor
    func testAHostingViewAddedWithoutItsControllerIsReported() {
        let tracker = RecordingTracker()
        let capture = AutographScreenCapture(tracker: tracker, scopeStack: ScopeStack())
        let hosting = UIHostingController(rootView: Color.clear.autographScreen("Loose").autographScreenCapture(capture))
        let root = UIViewController()
        root.view.addSubview(hosting.view) // No addChild: a common omission.
        hosting.view.frame = root.view.bounds
        let window = UIWindow(frame: UIScreen.main.bounds)
        window.rootViewController = root
        window.makeKeyAndVisible()
        defer { window.isHidden = true }
        settle(tracker, count: 1)

        XCTAssertEqual(tracker.screens.map(\.name), ["Loose"])
    }

    /// SwiftUI makes no view controllers in a cell's `UIHostingConfiguration`, so there is no UIKit signal to
    /// wait for.
    @available(iOS 16.0, *)
    @MainActor
    func testAHostingConfigurationIsReported() {
        let tracker = RecordingTracker()
        let capture = AutographScreenCapture(tracker: tracker, scopeStack: ScopeStack())
        let content = UIHostingConfiguration {
            Color.clear.frame(width: 100, height: 100).autographScreen("Cell").autographScreenCapture(capture)
        }.makeContentView()
        let root = UIViewController()
        root.view.addSubview(content)
        content.frame = root.view.bounds
        let window = UIWindow(frame: UIScreen.main.bounds)
        window.rootViewController = root
        window.makeKeyAndVisible()
        defer { window.isHidden = true }
        settle(tracker, count: 1)

        XCTAssertEqual(tracker.screens.map(\.name), ["Cell"])
    }
}
