import AutographUI
import SwiftUI
import sample_shared

/// Launch argument for the SwiftUI screen that exercises `.autographIgnore()`'s window-region opt-out.
let ignoreSampleLaunchArgument = "-autograph-ignore-sample"

/// Launch argument for the *baseline* variant: the same button with **no** `.autographIgnore()`, so
/// a UI test can prove the button is capturable to begin with — the check the first PR-B attempt lacked,
/// which let a never-capturable button read as "successfully excluded".
let ignoreBaselineLaunchArgument = "-autograph-ignore-baseline"

/// A SwiftUI screen exercising the native tap opt-out end to end, through real synthetic touches.
///
/// This is the shape of an app with its own Kotlin framework: `sample_shared` installs the tap capture,
/// and the shipped `.autographIgnore()` registers the region through `Autograph.xcframework`. Kotlin/Native
/// gives each framework its own copy of `autograph-uikit`, so the exclusion holds only because the two
/// copies share one process-wide registry (#345). Under a real touch it also shows that the wrapped
/// button's action still fires (its tap counter increments) although the tap is not autocaptured.
///
/// **The buttons are UIKit (`UIKitButton`) inside the SwiftUI layout, and that is now the point rather
/// than an implementation detail.** #191 stopped native capture resolving SwiftUI elements, so a pure
/// SwiftUI button could no longer serve as this suite's non-vacuity baseline — "the same button without
/// the modifier IS captured" would simply be false. It also makes the screen demonstrate the region
/// opt-out's remaining job precisely: excluding UIKit content that a SwiftUI subtree hosts, where no
/// `UIView` reference is available to hand `registerAutographIgnoredView`.
struct IgnoreSampleView: View {
    @StateObject private var events = NativeSampleEvents()
    @State private var shownTaps = 0
    @State private var ignoredTaps = 0

    /// When true, the button under test carries no opt-out modifier (the capturability baseline).
    let baseline: Bool

    var body: some View {
        VStack(spacing: 12) {
            Text("Last event target: \(events.lastEvent)")
                .accessibilityIdentifier("native_last_event_label")
            Text("Shown taps: \(shownTaps)")
                .accessibilityIdentifier("ignore_shown_tap_count")
            Text("Ignored taps: \(ignoredTaps)")
                .accessibilityIdentifier("ignore_ignored_tap_count")

            // A control that is never excluded: proves capture is live and that an un-ignored button is
            // reported. Also the neighbour that must keep reporting — the exclusion is one button's, not
            // the screen's.
            UIKitButton(title: "Shown", identifier: "ignore_shown_button") { shownTaps += 1 }
                .frame(height: 32)

            ignoredButton
        }
        .onAppear {
            NativeSampleCaptureKt.installNativeSampleCapture { target, props in
                events.lastEvent = target
                events.lastProps = props
            }
        }
    }

    @ViewBuilder private var ignoredButton: some View {
        let button = UIKitButton(title: "Ignored", identifier: "ignore_ignored_button") { ignoredTaps += 1 }
            .frame(height: 32)
        if baseline {
            button
        } else {
            button.autographIgnore()
        }
    }
}
