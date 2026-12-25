import Autograph
@testable import AutographUI
import SwiftUI
import XCTest

/// Captures that are not `Autograph.xcframework` types, as an app with its own Kotlin framework passes them
/// (#345). These classes stand in for that framework's copies; sample-ios does the same with a real second
/// framework.
@MainActor
final class AppFrameworkCapturesTests: XCTestCase {

    private var window: UIWindow!

    override func tearDown() {
        window?.isHidden = true
        window = nil
        super.tearDown()
    }

    private final class AppScreenView: AutographScreenViewing {
        private let log: (String) -> Void
        init(log: @escaping (String) -> Void) { self.log = log }
        func setViewed(viewed: Bool) { log("viewed \(viewed)") }
        func renamed(name: String) { log("renamed \(name)") }
        func disappeared() { log("disappeared") }
    }

    private final class AppScreenCapture: AutographScreenCapturing {
        var log: [String] = []
        func entering(name: String) -> AppScreenView {
            log.append("entering \(name)")
            return AppScreenView { [weak self] in self?.log.append($0) }
        }
    }

    private final class AppElementCapture: AutographElementCapturing {
        var log: [String] = []
        func clicked(name: String, properties: [String: String], scope: [String: String], target: String?) {
            log.append("clicked \(name) \(properties) \(scope) \(target ?? "nil")")
        }
        func clickedJson(name: String, propertiesJson: String, scope: [String: String], target: String?) {
            log.append("clickedJson \(name) \(propertiesJson) \(scope) \(target ?? "nil")")
        }
        func buttonClicked(name: String, properties: [String: String], scope: [String: String], target: String?) {
            log.append("buttonClicked \(name) \(properties) \(scope) \(target ?? "nil")")
        }
    }

    private struct Tracks: View {
        @Environment(\.autograph) private var autograph
        var body: some View {
            Color.clear.onAppear {
                autograph.track("Saved", properties: ["a": "b"], target: "save")
                autograph.track("Rated", propertiesJson: "{\"stars\":5}")
                autograph.trackButtonTap("Paid", properties: [:], target: "pay")
            }
        }
    }

    private func host<Content: View>(_ content: Content) -> UIHostingController<Content> {
        let host = UIHostingController(rootView: content)
        window = UIWindow(frame: UIScreen.main.bounds)
        window.rootViewController = host
        window.makeKeyAndVisible()
        settle()
        return host
    }

    private func settle() {
        RunLoop.main.run(until: Date().addingTimeInterval(0.3))
    }

    func testScreenIsReportedAndRetiredThroughTheAppsCapture() {
        let capture = AppScreenCapture()
        func content(showing name: String?) -> some View {
            Group { if let name { Color.clear.autographScreen(name) } }.autographScreenCapture(capture)
        }

        let host = host(content(showing: "Home"))
        XCTAssertEqual(capture.log, ["entering Home", "viewed true"])

        host.rootView = content(showing: "Renamed")
        settle()
        XCTAssertEqual(capture.log, ["entering Home", "viewed true", "renamed Renamed"])

        host.rootView = content(showing: nil)
        settle()
        XCTAssertEqual(capture.log.last, "disappeared")
        XCTAssertEqual(capture.log.filter { $0 == "viewed true" }.count, 1)
    }

    func testEveryExplicitPathReachesTheAppsCaptureWithItsScope() {
        let capture = AppElementCapture()
        _ = host(Tracks().autographScope(["row": "1"]).autographElementCapture(capture))

        XCTAssertEqual(capture.log, [
            "clicked Saved [\"a\": \"b\"] [\"row\": \"1\"] save",
            "clickedJson Rated {\"stars\":5} [\"row\": \"1\"] nil",
            "buttonClicked Paid [:] [\"row\": \"1\"] pay",
        ])
    }

    /// The generic overloads must leave every existing spelling compiling, function references included.
    func testTheUmbrellaTypesStillResolveToTheExistingOverloads() {
        let screens: (AutographScreenCapture) -> some View = Color.clear.autographScreenCapture
        let elements: (AutographElementCapture) -> some View = Color.clear.autographElementCapture
        _ = (screens, elements)
    }
}
