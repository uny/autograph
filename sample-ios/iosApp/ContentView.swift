import AutographUI
import SwiftUI
import UIKit
import sample_shared

/// Hosts `sample-shared`'s `MainViewController()` — the Compose UI (see `App.kt`) that exercises
/// every README snippet against a `LoggingTracker` printing via `NSLog`.
struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

/// Launch argument that swaps the Compose sample for the SwiftUI-only one.
///
/// A launch argument rather than in-app navigation so the two screens stay independent: the Compose
/// XCUITests launch with no arguments and are unaffected by anything the native screen does, and the
/// native screen is reached without a tap that the native capture would itself observe.
let nativeSampleLaunchArgument = "-autograph-native-sample"

/// Holds what the native capture last reported, so the SwiftUI screen can display it.
///
/// A class rather than `@State` on the view: the callback handed to Kotlin escapes, and a struct's
/// `@State` cannot be written from an escaping closure that captured a copy of the struct.
final class NativeSampleEvents: ObservableObject {
    @Published var lastEvent = "(none yet)"
    /// The full properties JSON of the last reported tap, so a UI test can observe the `screen` /
    /// `section` a native tap was enriched with — not just its target.
    @Published var lastProps = "(none yet)"
}

/// A real `UIButton` in a SwiftUI layout — what native tap capture resolves, since #191 dropped the
/// accessibility route that was the only way a SwiftUI element could ever be named.
///
/// `UIButton` rather than a bare `UIView` with a recognizer so the disabled case is the real one:
/// `isEnabled` is what makes UIKit decline the touch, and no gesture recognizer reproduces that.
///
/// **Disable it with SwiftUI's `.disabled(true)`, never by setting `isEnabled` here.** Measured: a
/// representable-hosted `UIControl` has its `isEnabled` driven from the SwiftUI environment *after*
/// `updateUIView` returns, so an `isEnabled = false` written in `makeUIView` or `updateUIView` is
/// silently undone — all three construction variants tried (`primaryAction` plus `isEnabled`, a
/// `UIAction` carrying `.disabled`, and `addAction` plus `isEnabled`) came back enabled, while the same
/// button disabled late, off a delayed dispatch, stayed disabled. The failure is quiet and looks exactly
/// like a capture bug: the control stays tappable, so `hitTest` reaches it and the tap is reported,
/// which is what a test asserting "a disabled control reports nothing" would blame on the library.
struct UIKitButton: UIViewRepresentable {
    let title: String
    let identifier: String?
    var action: () -> Void = {}

    func makeCoordinator() -> Coordinator { Coordinator(action: action) }

    func makeUIView(context: Context) -> UIButton {
        let coordinator = context.coordinator
        let button = UIButton(
            type: .system,
            primaryAction: UIAction(title: title) { _ in coordinator.action() }
        )
        button.accessibilityIdentifier = identifier
        return button
    }

    func updateUIView(_ uiView: UIButton, context: Context) {
        // The action closure captures SwiftUI state that is re-made on every update, so it is refreshed
        // through the coordinator rather than baked into the UIAction at creation — otherwise a tap
        // counter would keep incrementing a stale copy and never move on screen.
        context.coordinator.action = action
        // Title and identifier are re-applied here, not left to makeUIView, because makeUIView runs
        // once per *UIView* while updateUIView runs per value change — and a `List` row's representable
        // can be handed a surviving UIButton for a different index. Baking the identifier in at
        // creation risks a button labelled "Row 2" still reporting `native_row_17`, which the XCUITest
        // suite could not catch: it locates the row by the same stale identifier it then asserts on.
        uiView.setTitle(title, for: .normal)
        uiView.accessibilityIdentifier = identifier
    }

    final class Coordinator {
        var action: () -> Void
        init(action: @escaping () -> Void) { self.action = action }
    }
}

/// A non-Compose screen exercising `autograph-uikit`'s native tap capture end to end, through real
/// synthetic touches.
///
/// The content is chosen to cover the shapes that have actually broken:
/// - a `List`, whose full-screen `_UITouchPassthroughView` overlay swallowed every tap until #82
/// - enough rows to scroll, because a scroll leaves a touch-begin position behind and the *next* tap
///   used to be resolved against it (#83)
/// - a control carrying no `accessibilityIdentifier`, which must be dropped rather than reported
///   under some fallback name
///
/// **The tappable controls are UIKit (`UIKitButton`), inside a SwiftUI layout.** They were SwiftUI
/// `Button`s until #191, which stopped native capture resolving SwiftUI at all — leaving these tests
/// asserting a behaviour that no longer exists. UIKit controls are what the pipeline names now, so
/// hosting them here keeps the coverage above on the surface that is actually captured, rather than
/// deleting it. The SwiftUI shell is retained deliberately: it is the real hierarchy the resolver has
/// to walk out of, and the `native_swiftui_button` fixture below pins the other half (asserted by
/// `NativeSampleUITests.testNativeSwiftUIButtonIsNotReported`).
struct NativeSampleView: View {
    @StateObject private var events = NativeSampleEvents()

    var body: some View {
        VStack(spacing: 12) {
            Text("Last event target: \(events.lastEvent)")
                .accessibilityIdentifier("native_last_event_label")
            Text("Last event props: \(events.lastProps)")
                .accessibilityIdentifier("native_last_event_props_label")

            UIKitButton(title: "Plain", identifier: "native_plain_button")
                .frame(height: 32)

            // Deliberately no accessibilityIdentifier: there is no stable name to report this under,
            // and identification must not fall back to the displayed text.
            UIKitButton(title: "Unidentified", identifier: nil)
                .frame(height: 32)

            // Disabled: capture must report nothing rather than invent a click. See #134 — and note the
            // mechanism changed with #189: `hitTest` declines a disabled UIControl outright, so it never
            // reaches the resolver, where before a trait veto dropped it. The touch therefore passes
            // through to whatever is drawn behind; nothing is reported here because that is inert, not
            // because the pipeline refuses to look underneath.
            UIKitButton(title: "Disabled", identifier: "native_disabled_button")
                .frame(height: 32)
                .disabled(true)

            // A SwiftUI button, kept as the negative fixture: #191 means this must NOT be reported.
            Button("SwiftUI") {}
                .accessibilityIdentifier("native_swiftui_button")

            List(0..<40, id: \.self) { index in
                UIKitButton(title: "Row \(index)", identifier: "native_row_\(index)")
                    .frame(height: 28)
            }
            .accessibilityIdentifier("native_list")
        }
        .onAppear {
            NativeSampleCaptureKt.installNativeSampleCapture { target, props in
                events.lastEvent = target
                events.lastProps = props
            }
        }
    }
}

/// Launch argument for the hybrid screen: SwiftUI content and a Compose host in one window, with the
/// native capture running and Compose autocapture off.
let hybridSampleLaunchArgument = "-autograph-hybrid-sample"

/// Hosts `HybridViewController()` — Compose with autocapture *off*, embedded in the native screen.
struct ComposeHybridView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        HybridSampleKt.HybridViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

/// A hybrid screen: native SwiftUI content and Compose content in the same window, with the native
/// capture installed.
///
/// The boundary this exercises is a privacy invariant, not a de-duplication nicety. Content under a
/// Compose host belongs to the Compose pipeline *exclusively* — not "content the Compose pipeline
/// reported". Here Compose reports nothing at all, so if the native side is not held off the Compose
/// subtree it will happily walk in and report elements whose exclusions it cannot see.
struct HybridSampleView: View {
    @StateObject private var events = NativeSampleEvents()

    var body: some View {
        VStack(spacing: 12) {
            Text("Last event target: \(events.lastEvent)")
                .accessibilityIdentifier("native_last_event_label")

            // UIKit, not SwiftUI: this button is the suite's proof that native capture is live, and
            // since #191 a SwiftUI button reports nothing — which would make "Compose content was not
            // reported" vacuously true.
            UIKitButton(title: "Native", identifier: "native_button_in_hybrid")
                .frame(height: 32)

            ComposeHybridView()
        }
        .onAppear {
            NativeSampleCaptureKt.installNativeSampleCapture { target, props in
                events.lastEvent = target
                events.lastProps = props
            }
        }
    }
}

/// Launch argument for the UIKit-navigation sample that exercises #65's native screen capture.
let nativeScreensLaunchArgument = "-autograph-native-screens"

struct ContentView: View {
    var body: some View {
        let arguments = ProcessInfo.processInfo.arguments
        if arguments.contains(nativeSampleLaunchArgument) {
            NativeSampleView()
        } else if arguments.contains(ignoreSampleLaunchArgument) {
            IgnoreSampleView(baseline: arguments.contains(ignoreBaselineLaunchArgument))
        } else if arguments.contains(hybridSampleLaunchArgument) {
            HybridSampleView()
        } else if arguments.contains(nativeScreensLaunchArgument) {
            NativeScreensRootView()
        } else if arguments.contains(swiftUIScreensLaunchArgument) {
            SwiftUIScreensView()
        } else if arguments.contains(swiftUIExplicitLaunchArgument) {
            SwiftUIExplicitSampleView()
        } else {
            ComposeView()
        }
    }
}

// MARK: - UIKit navigation sample for native screen capture (#65)

/// Hosts a real `UINavigationController` stack of UIKit `UIViewController`s, the hierarchy #65's
/// `viewDidAppear:` swizzle actually fires on. A SwiftUI screen cannot serve this: its host is a
/// system-bundle controller the swizzle excludes. Here each push, each presented sheet, and
/// each tab switch is a distinct app controller appearing — exactly what native screen capture reports.
///
/// The capture is installed in `makeUIViewController`, before the hierarchy enters the window, so the
/// very first screen's `viewDidAppear:` is already swizzled and reported.
struct NativeScreensRootView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        NativeScreensEvents.shared.installOnce()
        return AppNavigationController(rootViewController: FirstScreen())
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

/// An **app-defined** navigation container — the common pattern of subclassing `UINavigationController`.
/// It lives in the app bundle, so the bundle filter alone would let it through; only the container-kind
/// check (which is inheritance-aware) keeps it from reporting itself as a screen on every push. Using it
/// here, rather than a plain `UINavigationController`, is what makes the container exclusion actually
/// load-bearing in the tests: with a stock container the bundle check would mask a broken kind check.
final class AppNavigationController: UINavigationController {}

/// An app-defined tab container, for the same reason. See `AppNavigationController`.
final class AppTabBarController: UITabBarController {}

/// Screen-independent observation state, shared across every screen so the XCUITest suite can read the
/// cumulative screen-view log and the last tap regardless of which screen is on top. Kotlin's capture
/// callbacks write here; whichever screen is currently visible renders it through its own labels.
final class NativeScreensEvents {
    static let shared = NativeScreensEvents()

    private(set) var screenLog = "(none yet)"
    private(set) var lastTarget = "(none yet)"
    private(set) var lastProps = "(none yet)"

    /// Every screen's label trio, held weakly. Each event updates them *all*, so whichever screen is
    /// currently on top — the only one XCUITest can query, since a presented screen fully covers its
    /// presenter — always shows the current shared state. Updating one screen's labels on a "bind on
    /// appear" would miss the presenter after an over-full-screen dismiss, which fires it no appearance
    /// callback; updating all of them sidesteps that entirely.
    private let labelSets = NSHashTable<ScreenLabels>.weakObjects()

    /// Installs the native screen + tap capture once (the swizzle is process-global), wiring both
    /// callbacks to this object.
    func installOnce() {
        NativeScreensCaptureKt.installNativeScreensCapture(
            onScreenLog: { [weak self] log in
                self?.screenLog = log
                self?.renderAll()
            },
            onTap: { [weak self] target, props in
                self?.lastTarget = target
                self?.lastProps = props
                self?.renderAll()
            }
        )
    }

    func register(_ labels: ScreenLabels) {
        labelSets.add(labels)
        labels.apply(self)
    }

    private func renderAll() {
        for labels in labelSets.allObjects {
            labels.apply(self)
        }
    }
}

/// One screen's three observation labels. Held strongly by the screen that owns them, weakly by
/// `NativeScreensEvents`, so a screen's set drops out of the shared table when the screen deallocates.
final class ScreenLabels {
    let screenLog = ScreenLabels.make("native_screen_view_log_label")
    let lastTarget = ScreenLabels.make("native_last_event_label")
    let lastProps = ScreenLabels.make("native_last_event_props_label")

    func apply(_ events: NativeScreensEvents) {
        screenLog.text = "Screen views: \(events.screenLog)"
        lastTarget.text = "Last event target: \(events.lastTarget)"
        lastProps.text = "Last event props: \(events.lastProps)"
    }

    private static func make(_ id: String) -> UILabel {
        let label = UILabel()
        label.numberOfLines = 0
        label.accessibilityIdentifier = id
        return label
    }
}

/// A UIKit screen: a title, screen-specific action buttons, and the three shared observation labels.
/// Concrete screens override `actionViews()`; the class name (module prefix stripped by the Kotlin
/// naming override) is what native screen capture reports.
class NativeScreenBaseViewController: UIViewController {
    private let labels = ScreenLabels()

    /// Buttons/content specific to the concrete screen. Overridden by subclasses.
    func actionViews() -> [UIView] { [] }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .systemBackground

        let titleLabel = UILabel()
        titleLabel.text = title
        titleLabel.font = .boldSystemFont(ofSize: 22)

        let stack = UIStackView(
            arrangedSubviews: [titleLabel] + actionViews() + [labels.screenLog, labels.lastTarget, labels.lastProps]
        )
        stack.axis = .vertical
        stack.spacing = 12
        stack.alignment = .leading
        stack.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor, constant: 16),
            stack.leadingAnchor.constraint(equalTo: view.leadingAnchor, constant: 16),
            stack.trailingAnchor.constraint(equalTo: view.trailingAnchor, constant: -16),
        ])

        NativeScreensEvents.shared.register(labels)
    }

    func actionButton(_ label: String, id: String, _ action: @escaping () -> Void) -> UIButton {
        let button = UIButton(type: .system, primaryAction: UIAction(title: label) { _ in action() })
        button.accessibilityIdentifier = id
        return button
    }

    /// The same button, disabled. It keeps a primary action so that "nothing was reported" means the
    /// action was suppressed rather than that there was none to run.
    func disabledActionButton(_ label: String, id: String) -> UIButton {
        let button = actionButton(label, id: id) {}
        button.isEnabled = false
        return button
    }
}

/// The navigation root. Pushes a second screen, presents a page sheet, and presents a tab bar.
final class FirstScreen: NativeScreenBaseViewController {
    override func viewDidLoad() {
        title = "First"
        super.viewDidLoad()
    }

    override func actionViews() -> [UIView] {
        [
            actionButton("Push Second", id: "native_push_second") { [weak self] in
                self?.navigationController?.pushViewController(SecondScreen(), animated: false)
            },
            actionButton("Present Sheet", id: "native_present_sheet") { [weak self] in
                let sheet = SheetScreen()
                // .overFullScreen, not .pageSheet: the property under test is that the presenter gets
                // no viewDidDisappear: (so its frame survives underneath and is restored on dismiss),
                // which .overFullScreen preserves exactly — while a page sheet leaves the presenter
                // partly on screen, so its identically-identified observation labels would collide with
                // the presented screen's and the test would read the wrong one. Covering fully keeps the
                // one queryable set of labels the presented screen's, without sending the presenter a
                // disappear it must not get.
                sheet.modalPresentationStyle = .overFullScreen
                self?.present(sheet, animated: false)
            },
            actionButton("Present Tabs", id: "native_present_tabs") { [weak self] in
                let tabs = makeTabsController()
                // .fullScreen: this case only exercises tab-switch screen views, so covering the
                // presenter (and letting it disappear) is fine and keeps one queryable label set.
                tabs.modalPresentationStyle = .fullScreen
                self?.present(tabs, animated: false)
            },
            actionButton("Present Excluded", id: "native_present_excluded") { [weak self] in
                // A SwiftUI screen — a system-bundle UIHostingController the capture excludes. Presented
                // .fullScreen so First genuinely disappears and reappears around it, with nothing
                // capturable recorded in between: the case where a naive `previous_screen` would name
                // First as its own previous.
                let excluded = UIHostingController(
                    rootView: ExcludedModalView { [weak self] in self?.dismiss(animated: false) }
                )
                excluded.modalPresentationStyle = .fullScreen
                self?.present(excluded, animated: false)
            },
            // A plain button so a tap on this screen can be shown to carry screen = "First".
            actionButton("First tap target", id: "native_first_button") {},
            // A real, disabled UIKit control. `UIButton.isEnabled = false` is what publishes
            // `UIAccessibilityTraitNotEnabled`, and only a test with an accessibility client attached
            // can observe that — measured, a `UIButton` in a headless unit-test process reports no
            // traits at all. See #134.
            disabledActionButton("Disabled UIKit target", id: "native_first_disabled_button"),
        ]
    }
}

/// Pushed onto the navigation stack. Pushing it sends `First` a `viewDidDisappear:` (the frame leaves),
/// popping sends `First` a fresh `viewDidAppear:` (a new screen view, previous_screen = "Second").
final class SecondScreen: NativeScreenBaseViewController {
    override func viewDidLoad() {
        title = "Second"
        super.viewDidLoad()
    }

    override func actionViews() -> [UIView] {
        [
            actionButton("Second tap target", id: "native_second_button") {},
            actionButton("Back", id: "native_pop") { [weak self] in
                self?.navigationController?.popViewController(animated: false)
            },
        ]
    }
}

/// Presented `.overFullScreen`. The presenter (`First`) gets *no* `viewDidDisappear:` on present nor
/// `viewDidAppear:` on dismiss — so a single "current screen" slot would drop to nothing after the
/// sheet closes. The stack model keeps `First`'s frame underneath and restores it when the sheet's
/// frame is removed on dismiss.
final class SheetScreen: NativeScreenBaseViewController {
    override func viewDidLoad() {
        title = "Sheet"
        super.viewDidLoad()
    }

    override func actionViews() -> [UIView] {
        [
            actionButton("Sheet tap target", id: "native_sheet_button") {},
            actionButton("Dismiss", id: "native_dismiss_sheet") { [weak self] in
                self?.dismiss(animated: false)
            },
        ]
    }
}

/// Two tabs in a `UITabBarController` (itself a container, excluded — only the selected content
/// controller is a screen). Switching from `TabA` to `TabB` fires `TabB`'s `viewDidAppear:`.
final class TabAScreen: NativeScreenBaseViewController {
    override func viewDidLoad() {
        title = "TabA"
        super.viewDidLoad()
    }

    override func actionViews() -> [UIView] {
        [actionButton("TabA tap target", id: "native_tab_a_button") {}]
    }
}

final class TabBScreen: NativeScreenBaseViewController {
    override func viewDidLoad() {
        title = "TabB"
        super.viewDidLoad()
    }

    override func actionViews() -> [UIView] {
        [actionButton("TabB tap target", id: "native_tab_b_button") {}]
    }
}

/// A SwiftUI screen presented as an excluded modal — native screen capture reports nothing for it
/// (its host is a system-bundle `UIHostingController`). Its only job is to be an untracked screen the
/// UIKit sample can pass through and return from.
struct ExcludedModalView: View {
    let onDismiss: () -> Void

    var body: some View {
        VStack(spacing: 12) {
            Text("SwiftUI modal — excluded from native screen capture")
            Button("Dismiss Excluded", action: onDismiss)
                .accessibilityIdentifier("native_dismiss_excluded")
        }
    }
}

private func makeTabsController() -> UITabBarController {
    let tabs = AppTabBarController()
    let a = TabAScreen()
    a.tabBarItem = UITabBarItem(title: "TabA", image: nil, tag: 0)
    let b = TabBScreen()
    b.tabBarItem = UITabBarItem(title: "TabB", image: nil, tag: 1)
    tabs.viewControllers = [a, b]
    return tabs
}

// MARK: - SwiftUI navigation sample for the explicit `.autographScreen` API (#65 PR-D2b)

/// Launch argument for the SwiftUI `NavigationStack` sample that exercises #65's explicit screen API.
let swiftUIScreensLaunchArgument = "-autograph-swiftui-screens"

/// With `swiftUIScreensLaunchArgument`: starts on a deep link two levels below First, and installs the
/// UIKit screen capture beside `.autographScreen`, as a hybrid app has it (#358).
let swiftUIDeepLinkLaunchArgument = "-autograph-swiftui-deep-link"

/// With `swiftUIDeepLinkLaunchArgument`: the path is there from the start, as when an app restores it.
let swiftUIRestoredPathLaunchArgument = "-autograph-swiftui-restored-path"

/// With `swiftUIScreensLaunchArgument`: two tabs, the first of which presents a sheet, a full-screen cover
/// and an alert over itself (#358).
let swiftUITabsLaunchArgument = "-autograph-swiftui-tabs"

/// With `swiftUIScreensLaunchArgument`: the same screens in a `NavigationView`, the only navigation container
/// before iOS 16.
let swiftUINavigationViewLaunchArgument = "-autograph-swiftui-navigation-view"

/// With `swiftUIScreensLaunchArgument`: two pages, the first of which pushes a screen over them that turns the
/// page (#358).
let swiftUIPagesLaunchArgument = "-autograph-swiftui-pages"

// `sample_shared` is this app's own Kotlin framework, so its captures are different types from the ones
// `AutographUI` is built against. These are the lines the README asks such an app to write once.
extension sample_shared.AutographScreenView: AutographUI.AutographScreenViewing {}
extension sample_shared.AutographScreenCapture: AutographUI.AutographScreenCapturing {}
#if !TRIAL_OLD
extension sample_shared.AutographScreenView: AutographUI.AutographScreenDisplayViewing {}
extension sample_shared.AutographScreenCapture: AutographUI.AutographScreenDisplayCapturing {}
#endif
extension sample_shared.AutographElementCapture: AutographUI.AutographElementCapturing {}

/// Holds the captures and what they reported, for the always-visible labels the XCUITest reads.
final class SwiftUIScreensEvents: ObservableObject {
    @Published var screenLog = "(none yet)"
    @Published var lastClick = "(none yet)"

    private(set) var captures: SwiftUIScreensCaptures!

    init() {
        captures = SwiftUIScreensCaptures(
            onScreenLog: { [weak self] log in self?.screenLog = log },
            onClick: { [weak self] target, screen in self?.lastClick = "\(target) on \(screen)" }
        )
    }
}

/// Guards the `NavigationStack` sample behind iOS 16 (the sample app targets iOS 15). The
/// `.autographScreen` mechanism itself needs no such floor — only this sample's `NavigationStack`
/// container does.
struct SwiftUIScreensView: View {
    var body: some View {
        if let i = ProcessInfo.processInfo.arguments.firstIndex(of: "-probe-auto") {
            ProbeAuto(scenario: ProcessInfo.processInfo.arguments[i + 1].replacingOccurrences(of: "@main", with: ""))
        } else if #available(iOS 16.0, *) {
            SwiftUIScreensNavigation()
        } else {
            Text("The SwiftUI screens sample needs iOS 16 (NavigationStack).")
        }
    }
}

@available(iOS 16.0, *)
struct SwiftUIScreensNavigation: View {
    @StateObject private var events = SwiftUIScreensEvents()

    @State private var nativeLog = "(none yet)"

    private let isDeepLink = ProcessInfo.processInfo.arguments.contains(swiftUIDeepLinkLaunchArgument)
    private let isTabs = ProcessInfo.processInfo.arguments.contains(swiftUITabsLaunchArgument)

    var body: some View {
        Group {
            if isDeepLink {
                SwiftUIDeepLinkNavigation { nativeLog = $0 }
            } else if isTabs {
                SwiftUITabs(captures: events.captures)
            } else if ProcessInfo.processInfo.arguments.contains(swiftUIPagesLaunchArgument) {
                SwiftUIPages()
            } else if ProcessInfo.processInfo.arguments.contains(swiftUINavigationViewLaunchArgument) {
                NavigationView { SwiftUIFirstScreen() }.navigationViewStyle(.stack)
            } else {
                NavigationStack { SwiftUIFirstScreen() }
            }
        }
        .autographScreenCapture(events.captures.screenCapture)
        .autographElementCapture(events.captures.elementCapture)
        // Outside the navigation content, so the log stays visible and queryable no matter which screen
        // is pushed on top.
        .safeAreaInset(edge: .bottom) {
            VStack {
                Text("Screen views: \(events.screenLog)")
                    .accessibilityIdentifier("swiftui_screen_view_log_label")
                Text("Last click: \(events.lastClick)")
                    .accessibilityIdentifier("swiftui_last_click_label")
                if isDeepLink {
                    Text("UIKit screen views: \(nativeLog)")
                        .accessibilityIdentifier("swiftui_native_screen_view_log_label")
                }
            }
            .padding(8)
        }
    }
}

/// First, List and Detail, opened on Detail by a path set as First appears or already there. Every level has
/// a save button, whose click names the screen it was tapped on.
@available(iOS 16.0, *)
struct SwiftUIDeepLinkNavigation: View {
    let onNativeScreenLog: (String) -> Void

    @State private var path: [String] = isRestored ? ["List", "Detail"] : []

    private static let isRestored = ProcessInfo.processInfo.arguments.contains(swiftUIRestoredPathLaunchArgument)

    var body: some View {
        NavigationStack(path: $path) {
            level("First").navigationDestination(for: String.self) { level($0) }
        }
        .onAppear {
            NativeScreensCaptureKt.installNativeScreensCapture(onScreenLog: onNativeScreenLog, onTap: { _, _ in })
            path = ["List", "Detail"]
        }
    }

    private func level(_ name: String) -> some View {
        AutographButton("Save", event: "Recipe Saved", target: "save_\(name)") {}
            .accessibilityIdentifier("save_\(name)")
            .navigationTitle(name)
            .autographScreen(name)
    }
}

/// Pages One and Two, and Detail pushed over them, which can turn the page. Going back is left to the back
/// button: on iOS 17.5 and 18.6, changing the page and the path in one update left the page as it was.
@available(iOS 16.0, *)
struct SwiftUIPages: View {
    @State private var path: [String] = []
    @State private var page = "One"

    var body: some View {
        NavigationStack(path: $path) {
            TabView(selection: $page) {
                Button("Go to Detail") { path = ["Detail"] }.autographScreen("One").tag("One")
                AutographButton("Save two", event: "Recipe Saved", target: "save_two") {}
                    .autographScreen("Two")
                    .tag("Two")
            }
            .tabViewStyle(.page)
            .navigationDestination(for: String.self) { name in
                Button("Turn to Two") { page = "Two" }.autographScreen(name)
            }
        }
    }
}

/// Tabs Feed and Me. Feed can be renamed while something is presented over it.
@available(iOS 16.0, *)
struct SwiftUITabs: View {
    let captures: SwiftUIScreensCaptures

    @State private var feedName = "Feed"
    @State private var isSheet = false
    @State private var isCover = false
    @State private var isAlert = false

    var body: some View {
        TabView {
            VStack(spacing: 16) {
                Button("Open sheet") { isSheet = true }
                Button("Open cover") { isCover = true }
                Button("Open alert") { isAlert = true }
                AutographButton("Save feed", event: "Recipe Saved", target: "save_feed") {}
            }
            .autographScreen(feedName)
            .tabItem { Text("Feed tab") }
            Text("Me").autographScreen("Me").tabItem { Text("Me tab") }
        }
        .sheet(isPresented: $isSheet) { modal }
        .fullScreenCover(isPresented: $isCover) { modal }
        .alert("Alert", isPresented: $isAlert) { Button("Rename in alert") { feedName = "Renamed" } }
    }

    /// A screen with another inside it, which is the one that names the taps.
    private var modal: some View {
        VStack(spacing: 16) {
            VStack(spacing: 16) {
                Button("Rename feed") { feedName = "Renamed" }
                AutographButton("Save part", event: "Recipe Saved", target: "save_part") {}
                Button("Close") { isSheet = false; isCover = false }
            }
            .autographScreen("Part")
        }
        .autographScreen("Modal")
        .autographScreenCapture(captures.screenCapture)
        .autographElementCapture(captures.elementCapture)
    }
}

@available(iOS 16.0, *)
struct SwiftUIFirstScreen: View {
    var body: some View {
        VStack(spacing: 16) {
            Text("First").accessibilityIdentifier("swiftui_first_marker")
            NavigationLink("Go to Second") { SwiftUISecondScreen() }
                .accessibilityIdentifier("swiftui_go_second")
            NavigationLink("Go to Untracked") { SwiftUIUntrackedScreen() }
                .accessibilityIdentifier("swiftui_go_untracked")
            AutographButton("Save", event: "Recipe Saved", target: "swiftui_save_button") {}
                .accessibilityIdentifier("swiftui_save_button")
        }
        .autographScreen("SwiftUIFirst")
    }
}

@available(iOS 16.0, *)
struct SwiftUISecondScreen: View {
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(spacing: 16) {
            Text("Second").accessibilityIdentifier("swiftui_second_marker")
            Button("Back") { dismiss() }.accessibilityIdentifier("swiftui_back_second")
            AutographButton("Save second", event: "Recipe Saved", target: "save_second") {}
                .accessibilityIdentifier("save_second")
        }
        .autographScreen("SwiftUISecond")
    }
}

/// Deliberately carries **no** `.autographScreen` — an untracked intermediate screen, so that
/// returning to First from it records nothing in between and First must not become its own
/// `previous_screen`.
@available(iOS 16.0, *)
struct SwiftUIUntrackedScreen: View {
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(spacing: 16) {
            Text("Untracked").accessibilityIdentifier("swiftui_untracked_marker")
            Button("Back") { dismiss() }.accessibilityIdentifier("swiftui_back_untracked")
        }
    }
}

/// To a file, because the console of `simctl launch` can lose the last lines.
func probeLog(_ line: String) {
    let url = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("probe.txt")
    let old = (try? String(contentsOf: url, encoding: .utf8)) ?? ""
    try? (old + line + "\n").write(to: url, atomically: true, encoding: .utf8)
}

/// Drives itself, because Xcode's UI test runner does not install below iOS 17.
struct ProbeAuto: View {
    let scenario: String
    @StateObject private var events = SwiftUIScreensEvents()
    @State private var step = 0

    var body: some View {
        let _ = (probeCapture = events.captures.screenCapture)
        let _ = (AutographTrial.log = probeLog)
        content
            .autographScreenCapture(scenario.hasPrefix("swapcap") && step >= 2 ? events.captures.otherScreenCapture : events.captures.screenCapture)
            .task {
                for i in 1...3 {
                    try? await Task.sleep(nanoseconds: 2_500_000_000)
                    events.captures.elementCapture.clicked(name: "T", properties: [:], scope: [:], target: "tap")
                    probeLog("before step \(i): \(events.screenLog) TAP \(events.lastClick)")
                    step = i
                }
                try? await Task.sleep(nanoseconds: 2_500_000_000)
                events.captures.elementCapture.clicked(name: "T", properties: [:], scope: [:], target: "tap")
                probeLog("AUTO \(scenario) \(events.screenLog) TAP \(events.lastClick)")
                exit(0)
            }
    }

    @ViewBuilder private var content: some View {
        switch scenario {
        case "navview":
            NavigationView {
                VStack { NavigationLink("go", isActive: .constant(step == 1 || step == 3)) { Text("d").modifier(ProbeRaw(name: "Detail")) } }
                    .modifier(ProbeRaw(name: "Home"))
            }.navigationViewStyle(.stack)
        case "tabs":
            TabView(selection: .constant(step % 2)) {
                Text("a").modifier(ProbeRaw(name: "A")).tag(0).tabItem { Text("A") }
                Text("b").modifier(ProbeRaw(name: "B")).tag(1).tabItem { Text("B") }
            }
        case "tabstack":
            TabView(selection: .constant(step == 2 ? 1 : 0)) {
                NavigationView { VStack { NavigationLink("go", isActive: .constant(step == 1 || step == 2)) { Text("d").modifier(ProbeRaw(name: "Detail")) } }.modifier(ProbeRaw(name: "A")) }
                    .navigationViewStyle(.stack).tag(0).tabItem { Text("A") }
                Text("b").modifier(ProbeRaw(name: "B")).tag(1).tabItem { Text("B") }
            }
        case "sheet":
            Text("home").modifier(ProbeRaw(name: "Home"))
                .sheet(isPresented: .constant(step == 1)) { Text("s").modifier(ProbeRaw(name: "Sheet")).autographScreenCapture(events.captures.screenCapture) }
                .fullScreenCover(isPresented: .constant(step == 3)) { Text("c").modifier(ProbeRaw(name: "Cover")).autographScreenCapture(events.captures.screenCapture) }
        case "swapcapinherit":
            Text("home").modifier(ProbeRaw(name: "Home"))
                .sheet(isPresented: .constant(step == 1 || step == 2)) { Text("s").modifier(ProbeRaw(name: "Sheet")) }
        case "swapcapown":
            Text("home").modifier(ProbeRaw(name: "Home"))
                .sheet(isPresented: .constant(step == 1 || step == 2)) { Text("s").modifier(ProbeRaw(name: "Sheet")).autographScreenCapture(events.captures.screenCapture) }
        case "renamesheet":
            Text("home").modifier(ProbeRaw(name: step >= 2 ? "Renamed" : "Home"))
                .sheet(isPresented: .constant(step == 1 || step == 2)) { Text("s").modifier(ProbeRaw(name: "Sheet")).autographScreenCapture(events.captures.screenCapture) }
        case "renamecover":
            Text("home").modifier(ProbeRaw(name: step >= 2 ? "Renamed" : "Home"))
                .fullScreenCover(isPresented: .constant(step == 1 || step == 2)) { Text("c").modifier(ProbeRaw(name: "Cover")).autographScreenCapture(events.captures.screenCapture) }
        case "nonfwd": ProbeNonForwarding(capture: events.captures.screenCapture)
        case "swap":
            VStack { Group { if step == 0 { ProgressView() } else { Text("x") } }.modifier(ProbeRaw(name: "Home")) }
        default:
            if #available(iOS 16.0, *) { ProbeStack(scenario: scenario, step: step) } else { Text("n/a") }
        }
    }
}

@available(iOS 16.0, *)
struct ProbeStack: View {
    let scenario: String
    let step: Int
    @State private var path: [String]
    @State private var page = 1
    @State private var didOpen = false

    init(scenario: String, step: Int) {
        self.scenario = scenario
        self.step = step
        _path = State(initialValue: scenario.hasPrefix("restored") ? ["List", "Detail"] : scenario == "pagesdeep" ? ["Detail"] : [])
    }

    var body: some View {
        NavigationStack(path: $path) {
            if scenario.hasPrefix("lazy") {
                ScrollViewReader { r in
                    ScrollView { LazyVStack { ForEach(0..<20, id: \.self) { i in Text("\(i)").frame(height: 600).modifier(ProbeRaw(name: "r\(i)")).id(i) } } }
                        .onChange(of: page) { _ in r.scrollTo(12, anchor: .top) }
                }.navigationDestination(for: String.self) { Text($0).modifier(ProbeRaw(name: $0)) }
            } else if scenario.hasPrefix("pages") {
                TabView(selection: $page) { Text("1").modifier(ProbeRaw(name: "One")).tag(1); Text("2").modifier(ProbeRaw(name: "Two")).tag(2) }
                    .tabViewStyle(.page).navigationDestination(for: String.self) { Text($0).modifier(ProbeRaw(name: $0)) }
            } else if scenario.hasPrefix("one") { // #358: one level, from the root's own onAppear
                Text("h").modifier(ProbeRaw(name: "Home")).onAppear { if !didOpen { didOpen = true; path = ["Detail"] } }
                    .navigationDestination(for: String.self) { Text($0).modifier(ProbeRaw(name: $0)) }
            } else if scenario == "deeplinkplain" {
                Text("h").navigationDestination(for: String.self) { Text($0) } // control: no Autograph modifier
            } else {
                Text("h").modifier(ProbeRaw(name: "Home")).navigationDestination(for: String.self) { Text($0).modifier(ProbeRaw(name: $0)) }
            }
        }
        .onAppear { if scenario.hasPrefix("deeplink") { path = ["List", "Detail"] } }
        .onChange(of: step) { s in
            if scenario.hasSuffix("back") || scenario == "deeplinkplain" { // what the back button does
                let nav = probeNavigationController()
                probeLog("before back \(s): path=\(path) depth=\(nav?.viewControllers.count ?? -1)")
                nav?.popViewController(animated: true)
            } else if scenario == "restoredagain" { path = s == 2 ? ["Detail"] : []
            } else if scenario == "pagesturn" { page = s % 2 == 1 ? 2 : 1
            } else if scenario == "pagesdeep" { if s == 1 { path = [] } else if s == 2 { path = ["Detail"] } else { path = [] }
            } else if scenario.hasPrefix("pages") || scenario.hasPrefix("lazy") { if s == 1 { path = ["Detail"] } else if s == 2 { if !scenario.hasSuffix("plain") { page = 2 } } else { path = [] }
            } else if scenario == "push" { path = s % 2 == 1 ? ["Detail"] : [] } else if !path.isEmpty { path.removeLast() }
            probeLog("path after step \(s): \(path)")
        }
    }
}

let probeUsesMain = ProcessInfo.processInfo.arguments.contains { $0.hasSuffix("@main") }
var probeCapture: sample_shared.AutographScreenCapture?

/// `.autographScreen`, or with "@main" the rule on main: onAppear and onDisappear alone.
struct ProbeRule: ViewModifier {
    let name: String
    func body(content: Content) -> some View { content.autographScreen(name) }
}

struct ProbeRaw: ViewModifier {
    let name: String
    func body(content: Content) -> some View {
        content
            .onAppear { probeLog("+\(name)") }.onDisappear { probeLog("-\(name)") }
            .modifier(ProbeRule(name: name))
    }
    struct Signal: UIViewControllerRepresentable {
        let name: String
        func makeUIViewController(context: Context) -> VC { let c = VC(); c.name = name; return c }
        func updateUIViewController(_ c: VC, context: Context) {}
        final class VC: UIViewController {
            var name = ""
            func at() -> String { view.window == nil ? "no window" : "\(view.convert(CGPoint.zero, to: nil))" }
            override func viewWillAppear(_ a: Bool) { super.viewWillAppear(a); probeLog("  will[\(name) \(at())") }
            override func viewDidAppear(_ a: Bool) { super.viewDidAppear(a); probeLog("  [\(name) \(at())")
                DispatchQueue.main.asyncAfter(deadline: .now() + 1) { probeLog("  later \(self.name) \(self.at())") } }
            override func viewDidDisappear(_ a: Bool) { super.viewDidDisappear(a); probeLog("  \(name)]") }
        }
    }
}

struct ProbeNonForwarding: UIViewControllerRepresentable {
    let capture: sample_shared.AutographScreenCapture
    final class Container: UIViewController {
        override var shouldAutomaticallyForwardAppearanceMethods: Bool { false }
        override func viewWillAppear(_ a: Bool) { super.viewWillAppear(a); children.forEach { $0.beginAppearanceTransition(true, animated: a) } }
        override func viewDidAppear(_ a: Bool) { super.viewDidAppear(a); children.forEach { $0.endAppearanceTransition() } }
    }
    func makeUIViewController(context: Context) -> Container {
        let c = Container(), child = UIHostingController(rootView: Text("c").autographScreen("Child").autographScreenCapture(capture))
        c.addChild(child); c.view.addSubview(child.view); child.view.frame = UIScreen.main.bounds; child.didMove(toParent: c)
        return c
    }
    func updateUIViewController(_ c: Container, context: Context) {}
}

func probeNavigationController() -> UINavigationController? {
    func find(_ vc: UIViewController?) -> UINavigationController? {
        guard let vc else { return nil }
        if let nav = vc as? UINavigationController { return nav }
        for child in vc.children { if let nav = find(child) { return nav } }
        return nil
    }
    return UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap(\.windows)
        .compactMap { find($0.rootViewController) }.first
}
