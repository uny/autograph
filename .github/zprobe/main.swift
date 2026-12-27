import Autograph
import SwiftUI
import UIKit
setvbuf(stdout, nil, _IONBF, 0)
let mode = CommandLine.arguments.dropFirst().first ?? "push"
final class T: Tracker {
    var s: [String] = []
    func track(name: String, properties: [String: Kotlinx_serialization_jsonJsonElement], target: String?) {}
    func screen(name: String, properties: [String: Kotlinx_serialization_jsonJsonElement]) { s.append(name) }
    func identify(userId: String, traits: [String: Kotlinx_serialization_jsonJsonElement]) {}
    func close() {}
    func flush() {}
    func reset() {}
    func notifyForeground() {}
    func notifyBackground() {}
}
nonisolated(unsafe) var n: [String] = []
final class V: AutographScreenViewing {
    let real: AutographScreenView; var name: String
    init(_ r: AutographScreenView, _ n: String) { real = r; name = n }
    func setViewed(viewed: Bool) { n.append("\(name).viewed=\(viewed)"); real.setViewed(viewed: viewed) }
    func renamed(name: String) { n.append("\(self.name)>\(name)"); self.name = name; real.renamed(name: name) }
    func disappeared() { n.append("\(name).left"); real.disappeared() }
}
final class C: AutographScreenCapturing {
    let real = AutographScreenCapture(tracker: t, scopeStack: stack)
    func entering(name: String) -> V { n.append("\(name).enter"); return V(real.entering(name: name), name) }
}
nonisolated(unsafe) let t = T()
nonisolated(unsafe) let stack = ScopeStack()
final class M: ObservableObject {
    @Published var path: [String] = mode.hasPrefix("restored") ? ["List", "Detail"] : []; @Published var page = 0; @Published var loaded = false; @Published var sheet = false; @Published var cap = C(); @Published var cols = NavigationSplitViewVisibility.all }
nonisolated(unsafe) let m = M()
struct Raw: UIViewControllerRepresentable {
    let s: String
    func makeUIViewController(context: Context) -> VC { let c = VC(); c.s = s; return c }
    func updateUIViewController(_ c: VC, context: Context) {}
    final class VC: UIViewController {
        var s = ""
        override func viewDidAppear(_ a: Bool) { super.viewDidAppear(a); n.append("[\(s)") }
        override func viewDidDisappear(_ a: Bool) { super.viewDidDisappear(a); n.append("\(s)]") }
    }
}
struct Named: ViewModifier { let s: String
    func body(content: Content) -> some View { content.background(Raw(s: s).frame(width: 0, height: 0)).onAppear { n.append("+\(s)") }.onDisappear { n.append("-\(s)") }.autographScreen(s) } }
extension View { func named(_ s: String) -> some View { modifier(Named(s: s)) } }
struct Root: View {
    @ObservedObject var model = m
    func p(_ s: String, _ i: Int) -> some View { Text(s).named(s).tag(i).tabItem { Text(s) } }
    @ViewBuilder var root: some View {
        switch mode {
        case "paged", "pagedUnder", "pagedTogether", "restoredPager": TabView(selection: $model.page) { p("A", 0); p("B", 1); p("C", 2) }.tabViewStyle(.page)
        case "tabs", "tabUnder": TabView(selection: $model.page) { p("A", 0); p("B", 1); p("C", 2) }
        case "lazyUnder", "lazyTogether": ScrollViewReader { r in ScrollView { LazyVStack { ForEach(0..<30, id: \.self) { i in Text("\(i)").frame(height: 500).named("r\(i)").id(i) } } }.onChange(of: model.page) { r.scrollTo($0, anchor: .top) } }
        case "listTogether": List(model.loaded ? [7, 8] : [0, 1], id: \.self) { Text("\($0)").named("r\($0)") }
        case "swapPush": Group { if model.loaded { Text("l") } else { ProgressView() } }.named("A")
        case "sheetSwap": Text("A").named("A").sheet(isPresented: $model.sheet) { Text("M").named("Modal") }
        default: Text("A").named("A")
        }
    }
    var body: some View {
        Group {
            if mode == "split" {
                NavigationSplitView(columnVisibility: $model.cols) { Text("S").named("Side") } detail: { Text("D").named("Detail") }
            } else {
                NavigationStack(path: $model.path) {
                    root.navigationDestination(for: String.self) { s in if s == "Unnamed" { Text(s) } else { Text(s).named(s) } }
                }
            }
        }.autographScreenCapture(model.cap)
    }
}
final class NonForwarding: UIViewController {
    override var shouldAutomaticallyForwardAppearanceMethods: Bool { false }
    func put(_ c: UIViewController) { children.forEach { $0.view.removeFromSuperview(); $0.removeFromParent() }; addChild(c); view.addSubview(c.view); c.view.frame = view.bounds; c.didMove(toParent: self) }
}
func log(_ l: String) { print("ZA \(mode) \(l): \(n.joined(separator: " "))\nZA    screens=\(t.s) current=\(stack.current().screen ?? "nil")"); n = [] }
@MainActor func steps(_ w: UIWindow) -> [(String, () -> Void)] {
    let r = w.rootViewController!
    switch mode {
    case "push", "paged", "tabs": return [("pushed", { m.path = ["Detail"] }), ("popped", { m.path = [] }), ("pushed again", { m.path = ["Detail"] })]
    case "tabUnder": return [("pushed", { m.path = ["Detail"] }), ("C selected under Detail", { m.page = 2 }), ("popped", { m.path = [] })]
    case "pagedUnder", "lazyUnder": let i = mode == "lazyUnder" ? 20 : 2; return [("pushed", { m.path = ["Detail"] }), ("moved under", { m.page = i }), ("popped", { m.path = [] })]
    case "pagedTogether", "lazyTogether", "listTogether": let i = mode == "lazyTogether" ? 20 : 2; return [("pushed", { m.path = ["Detail"] }), ("moved+popped", { m.page = i; m.loaded = true; m.path = [] })]
    case "restored": return [("back to List", { m.path = ["List"] }), ("root", { m.path = [] }), ("pushed", { m.path = ["Detail"] }), ("popped", { m.path = [] })]
    case "restoredPager": return [("C under", { m.page = 2 }), ("root", { m.path = [] })]
    case "popRoot": return [("List+Detail", { m.path = ["List", "Detail"] }), ("root", { m.path = [] })]
    case "swapPush": return [("swapped+pushed", { m.loaded = true; m.path = ["Detail"] }), ("popped", { m.path = [] })]
    case "unnamed": return [("List+Unnamed", { m.path = ["List", "Unnamed"] }), ("back to List", { m.path = ["List"] })]
    case "sheetSwap": return [("sheet", { m.sheet = true }), ("capture swapped", { m.cap = C() }), ("closed", { m.sheet = false })]
    case "full": return [("UIKit fullScreen", { let p = UIViewController(); p.view.backgroundColor = .red; p.modalPresentationStyle = .fullScreen; r.present(p, animated: true) }), ("dismissed", { r.dismiss(animated: true) }),
                        ("UIKit pageSheet", { let p = UIViewController(); p.modalPresentationStyle = .pageSheet; r.present(p, animated: true) }), ("dismissed", { r.dismiss(animated: true) })]
    case "split": return [("side hidden", { m.cols = .detailOnly }), ("side shown", { m.cols = .all })]
    case "nonfwd": let c = r as! NonForwarding; return [("child shown", { c.put(UIHostingController(rootView: Text("x").named("One").autographScreenCapture(m.cap))) }), ("other child", { c.put(UIHostingController(rootView: Text("y").named("Two").autographScreenCapture(m.cap))) })]
    default: return []
    }
}
final class App: UIResponder, UIApplicationDelegate {
    var window: UIWindow?
    func application(_ a: UIApplication, didFinishLaunchingWithOptions o: [UIApplication.LaunchOptionsKey: Any]?) -> Bool {
        let w = UIWindow(frame: UIScreen.main.bounds); window = w
        w.rootViewController = mode == "nonfwd" ? NonForwarding() : UIHostingController(rootView: Root()); w.makeKeyAndVisible()
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 1_500_000_000); log("start")
            for (l, f) in steps(w) { f(); try? await Task.sleep(nanoseconds: 1_300_000_000); log(l) }
            exit(0)
        }
        return true
    }
}
UIApplicationMain(CommandLine.argc, CommandLine.unsafeArgv, nil, NSStringFromClass(App.self))
