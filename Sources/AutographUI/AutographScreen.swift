import Autograph
import SwiftUI
import UIKit
import os

/// SwiftUI screen tracking for Autograph.
///
/// The UIKit `viewDidAppear:` swizzle (`installAutographNativeScreenCapture`) cannot name SwiftUI
/// screens: the controllers SwiftUI hosts them in are system classes. So SwiftUI screens name
/// themselves, one line each:
///
/// ```swift
/// // Once, at the root — hand it the SAME AutographScreenCapture (built on the same ScopeStack you
/// // gave AutographProvider / the native capture, in a hybrid app):
/// ContentView().autographScreenCapture(capture)
///
/// // On each screen:
/// RecipeDetail().autographScreen("RecipeDetail")
/// ```
public extension View {

    /// Provides the ``AutographScreenCapture`` that ``SwiftUICore/View/autographScreen(_:)`` reads.
    /// Set it once, above every `.autographScreen` in the tree.
    func autographScreenCapture(_ capture: AutographScreenCapture) -> some View {
        environment(\.autographScreenCapture, capture)
    }

    /// ``SwiftUICore/View/autographScreenCapture(_:)`` for a capture from the app's own Kotlin framework.
    /// See ``AutographScreenCapturing``.
    func autographScreenCapture<Capture: AutographScreenCapturing>(_ capture: Capture) -> some View {
        environment(\.autographScreenCapture, capture)
    }

    /// Reports this view as a screen named [name] while it is on screen: a screen frame pushed onto the
    /// shared stack when the view appears, so taps under it carry the screen, a `Screen Viewed` (carrying
    /// the previous screen) once the user can see it, which is after the transition to it, and the frame
    /// removed on disappear.
    ///
    /// A screen that is covered before it is ever seen, as beneath a deep link, is not recorded until it
    /// is uncovered.
    ///
    /// Requires ``SwiftUICore/View/autographScreenCapture(_:)`` above it; without it, this warns (and
    /// traps in debug) rather than silently doing nothing.
    func autographScreen(_ name: String) -> some View {
        modifier(AutographScreenModifier(name: name))
    }
}

// MARK: - Environment plumbing

private struct AutographScreenCaptureKey: EnvironmentKey {
    // Deliberately nil, not a no-op capture: a forgotten `.autographScreenCapture(_:)` must be
    // distinguishable from a working one, so `.autographScreen` can warn instead of silently dropping
    // every screen view.
    static let defaultValue: (any AutographScreenCapturing)? = nil
}

extension EnvironmentValues {
    var autographScreenCapture: (any AutographScreenCapturing)? {
        get { self[AutographScreenCaptureKey.self] }
        set { self[AutographScreenCaptureKey.self] = newValue }
    }
}

// MARK: - The modifier

struct AutographScreenModifier: ViewModifier {
    let name: String

    @Environment(\.autographScreenCapture) private var capture
    @State private var report = ScreenReport()

    func body(content: Content) -> some View {
        content
            .background(
                ScreenSignal(report: report)
                    .frame(width: 0, height: 0)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
            )
            .onAppear { report.appeared(ScreenBinding(name: name, capture: capture)) }
            .onDisappear { report.disappeared() }
            // The name or the capture can change while this view keeps its identity (a reused row, a
            // provider swapped on logout), and SwiftUI does not re-run onAppear for that. Use the value
            // handed in: the closure belongs to the body from before the change, so its own `name` and
            // `capture` are still the old ones.
            .onChange(of: ScreenBinding(name: name, capture: capture)) { report.changed(to: $0) }
    }
}

/// Joins the two signals a screen view needs, and drives the capture with them.
///
/// SwiftUI's `onAppear` says the screen is arriving. It is not enough: it also fires for a screen that is
/// covered in the same update, which then gets no second one when it is uncovered (#358). UIKit's
/// `viewDidAppear`, from ``ScreenSignal``, says the screen is on display. It is not enough either: a lazy
/// container or a paged `TabView` can take a view away and bring it back without UIKit noticing.
///
/// On iOS 17, the root of a `NavigationStack` that starts with a path gets an onDisappear while it is
/// covered and no onAppear when it is uncovered. So after an onDisappear that came while the screen was off
/// display, UIKit's signal alone brings it back.
///
/// A class, so that both signals reach the same state whichever body they were captured in. Internal
/// rather than private so its rules can be tested without a SwiftUI lifecycle.
final class ScreenReport {
    private var view: (any AutographScreenViewing)?
    private var binding: ScreenBinding?
    // Between onAppear and onDisappear. Not the same as `view != nil`: a screen that appeared without a
    // capture has no `view`, and still has to be reported once it gets one.
    private var isShown = false
    // SwiftUI took the screen away while UIKit still had it on display, so only SwiftUI can bring it back.
    private var needsAppear = true
    // The ``ScreenSignal`` controllers there are, and those between UIKit's viewDidAppear and
    // viewDidDisappear. More than one when the content is a `Group`: SwiftUI gives each of its children a
    // background. The screen is on display while any of them is.
    private var signals: Set<ObjectIdentifier> = []
    private var signalsOnDisplay: Set<ObjectIdentifier> = []
    private var hasHadSignal = false

    // SwiftUI makes the controller before onAppear (measured on iOS 16.4, 17.5, 18.6 and 26.4), and makes
    // none where it does not support view controllers (a `UIHostingConfiguration` cell). There, onAppear is
    // all there is to go by.
    private var isOnDisplay: Bool { !hasHadSignal || !signalsOnDisplay.isEmpty }

    func appeared(_ binding: ScreenBinding) {
        probeTrace("  onAppear \(binding.name)")
        isShown = true
        needsAppear = false
        enter(binding)
    }

    func disappeared() {
        probeTrace("  onDisappear \(binding?.name ?? "-") onDisplay=\(isOnDisplay)")
        isShown = false
        needsAppear = isOnDisplay
        leave()
    }

    func signalMade(_ signal: AnyObject) {
        probeTrace("  made")
        hasHadSignal = true
        signals.insert(ObjectIdentifier(signal))
    }

    func signalDismantled(_ signal: AnyObject) {
        probeTrace("  dismantled \(binding?.name ?? "-")")
        signals.remove(ObjectIdentifier(signal))
        // `Group { if isLoaded { Recipe() } else { ProgressView() } }` swaps its child, and the controller
        // with it, on a screen that stays on display. The new one is made before the old one goes, but
        // reports only after it.
        if signalsOnDisplay == [ObjectIdentifier(signal)] { signalsOnDisplay.formUnion(signals) }
        setOnDisplay(false, signal)
    }

    func setOnDisplay(_ onDisplay: Bool, _ signal: AnyObject) {
        probeTrace("  display=\(onDisplay) \(binding?.name ?? "-")")
        if onDisplay {
            signalsOnDisplay.insert(ObjectIdentifier(signal))
        } else {
            signalsOnDisplay.remove(ObjectIdentifier(signal))
        }
        if let view {
            view.setViewed(viewed: !signalsOnDisplay.isEmpty)
        } else if onDisplay, !needsAppear, let binding {
            isShown = true
            enter(binding)
        }
    }

    func changed(to new: ScreenBinding) {
        // Also runs for a screen that is mounted but covered, which nobody is viewing. One that had its
        // onDisappear is reported under the new values when it comes back.
        guard isShown else {
            binding = new
            return
        }
        if let view, let binding, new.capture === binding.capture {
            self.binding = new
            view.renamed(name: new.name)
            return
        }
        leave()
        binding = new
        // One covered by a deep link has had no onDisappear and gets no onAppear. Entering it on the new
        // capture now could put its frame over the frame of the screen that is on display, so it enters
        // when it is uncovered.
        if isOnDisplay { enter(new) }
    }

    private func enter(_ binding: ScreenBinding) {
        // Idempotent: a second onAppear with no onDisappear in between (SwiftUI can do this) must not
        // push a second frame.
        guard view == nil else { return }
        self.binding = binding
        guard let capture = binding.capture else {
            AutographScreenDiagnostics.missingCapture(binding.name)
            return
        }
        view = capture.entering(name: binding.name)
        if isOnDisplay { view?.setViewed(viewed: true) }
    }

    private func leave() {
        view?.disappeared()
        view = nil
    }
}

/// An empty controller behind the screen's content, for the one thing SwiftUI does not say: whether UIKit
/// has the content on display.
private struct ScreenSignal: UIViewControllerRepresentable {
    let report: ScreenReport

    func makeUIViewController(context: Context) -> Controller {
        let controller = Controller(report: report)
        report.signalMade(controller)
        return controller
    }

    func updateUIViewController(_ controller: Controller, context: Context) {}

    static func dismantleUIViewController(_ controller: Controller, coordinator: ()) {
        controller.report.signalDismantled(controller)
    }

    // A fixed name, because the README gives it to apps that must exclude this class from another SDK.
    @objc(AutographScreenSignalController)
    final class Controller: UIViewController {
        let report: ScreenReport

        init(report: ScreenReport) {
            self.report = report
            super.init(nibName: nil, bundle: nil)
        }

        @available(*, unavailable)
        required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

        /// Never called. Autograph's UIKit screen capture looks for this selector, and does not report a
        /// controller that has it as a screen. The name is shared with `isCapturableScreen` in
        /// `NativeScreenCapture.kt`.
        @objc func autographIsScreenSignal() {}

        override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            report.setOnDisplay(true, self)
        }

        override func viewDidDisappear(_ animated: Bool) {
            super.viewDidDisappear(animated)
            report.setOnDisplay(false, self)
        }
    }
}

/// What a screen reports, and the key `onChange` fires on: the name or the capture *instance* changed.
struct ScreenBinding: Equatable {
    let name: String
    let capture: (any AutographScreenCapturing)?

    static func == (lhs: ScreenBinding, rhs: ScreenBinding) -> Bool {
        lhs.name == rhs.name && lhs.capture === rhs.capture
    }
}

private enum AutographScreenDiagnostics {
    private static let log = Logger(subsystem: "dev.ynagai.autograph", category: "AutographUI")

    /// Loud on a missing capture: trap in debug (a wiring bug the developer should see immediately),
    /// and log at fault level in release so the silence of "no screen views" is at least traceable.
    static func missingCapture(_ name: String) {
        assertionFailure(
            "`.autographScreen(\"\(name)\")` has no AutographScreenCapture in its environment — call "
                + "`.autographScreenCapture(_:)` above it. No screen view was reported."
        )
        log.fault(
            "`.autographScreen(\"\(name, privacy: .public)\")` has no capture in its environment; screen view dropped."
        )
    }
}

func probeTrace(_ line: String) {
    guard ProcessInfo.processInfo.arguments.contains("-probe-auto") else { return }
    let url = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("probe.txt")
    let old = (try? String(contentsOf: url, encoding: .utf8)) ?? ""
    try? (old + line + "\n").write(to: url, atomically: true, encoding: .utf8)
}
