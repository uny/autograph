import Autograph
import SwiftUI
import os

/// SwiftUI screen tracking for Autograph.
///
/// The UIKit `viewDidAppear:` swizzle (`installAutographNativeScreenCapture`) cannot see SwiftUI
/// screens: every SwiftUI screen is one system-bundle `UIHostingController`, and `NavigationStack`
/// swaps its destinations inside that single host with no per-destination `viewDidAppear:`. So SwiftUI
/// screens name themselves, one line each:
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

    /// Reports this view as a screen named `name` while it is on screen: one `Screen Viewed`, carrying the
    /// previous screen, and the screen's name on the taps made while it is up. A new `name`, or a new capture
    /// from ``SwiftUICore/View/autographScreenCapture(_:)``, is reported as another screen view. What
    /// happens while a sheet or a full-screen cover is over the screen is a known limit, not a promise.
    ///
    /// SwiftUI's `onAppear` and `onDisappear` currently decide when that is. They also run for some screens
    /// nobody sees, and miss some returns: see "Known limits" under "iOS: SwiftUI screens" in the README. The
    /// signal is not part of the API, and a 1.x release may replace it.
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
    @State private var view: (any AutographScreenViewing)?
    // Between onAppear and onDisappear. Not the same as `view != nil`: a screen that appeared without a
    // capture has no `view`, and still has to be reported once it gets one.
    @State private var isShown = false

    func body(content: Content) -> some View {
        content
            .onAppear {
                isShown = true
                activate(ScreenBinding(name: name, capture: capture))
            }
            .onDisappear {
                isShown = false
                deactivate()
            }
            // The name or the capture can change while this view keeps its identity (a reused row, a
            // provider swapped on logout). SwiftUI does not re-run onAppear for that, so reconcile
            // here: retire the old frame and report the new one. Keyed on both, folded into one value.
            // Use the value handed in: the closure belongs to the body from before the change, so its
            // own `name` and `capture` are still the old ones. It also runs for a screen that is mounted
            // but covered (under a `NavigationStack` push), which nobody is viewing: that one is
            // reported by its next onAppear.
            .onChange(of: ScreenBinding(name: name, capture: capture)) { changed in
                guard isShown else { return }
                deactivate()
                activate(changed)
            }
    }

    private func activate(_ binding: ScreenBinding) {
        // Idempotent: a second onAppear with no onDisappear in between (SwiftUI can do this) must not
        // push a second frame.
        guard view == nil else { return }
        guard let capture = binding.capture else {
            AutographScreenDiagnostics.missingCapture(binding.name)
            return
        }
        view = capture.appeared(name: binding.name)
    }

    private func deactivate() {
        view?.disappeared()
        view = nil
    }
}

/// What a screen reports, and the key `onChange` fires on: the name or the capture *instance* changed.
private struct ScreenBinding: Equatable {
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
