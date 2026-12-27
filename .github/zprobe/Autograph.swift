// A small Swift model of the Kotlin classes, so that this probe needs no Kotlin build.
public class Kotlinx_serialization_jsonJsonElement {}
public protocol Tracker: AnyObject {
    func track(name: String, properties: [String: Kotlinx_serialization_jsonJsonElement], target: String?)
    func screen(name: String, properties: [String: Kotlinx_serialization_jsonJsonElement])
    func identify(userId: String, traits: [String: Kotlinx_serialization_jsonJsonElement])
    func close(); func flush(); func reset(); func notifyForeground(); func notifyBackground()
}
public struct Ambient { public let screen: String? }
public class ScopeStack {
    var frames: [AutographScreenView] = []
    public init() {}
    public func current() -> Ambient { Ambient(screen: frames.last { $0.active }?.name) }
}
public class AutographScreenView {
    let stack: ScopeStack, tracker: Tracker; var name: String, active = true, viewed = false
    init(_ s: ScopeStack, _ t: Tracker, _ n: String) { stack = s; tracker = t; name = n; s.frames.append(self) }
    public func setViewed(viewed v: Bool) {
        guard v != viewed, stack.frames.contains(where: { $0 === self }) else { return }
        viewed = v; active = v
        if v { stack.frames.filter { !$0.viewed }.forEach { $0.active = false }; tracker.screen(name: name, properties: [:]) }
    }
    public func renamed(name n: String) { name = n; if viewed { tracker.screen(name: n, properties: [:]) } }
    public func disappeared() { stack.frames.removeAll { $0 === self } }
}
public class AutographScreenCapture {
    let s: ScopeStack, t: Tracker
    public init(tracker: Tracker, scopeStack: ScopeStack) { t = tracker; s = scopeStack }
    public func entering(name: String) -> AutographScreenView { AutographScreenView(s, t, name) }
}
public class AutographElementCapture {
    public func clicked(name: String, properties: [String: String], scope: [String: String], target: String?) {}
    public func clickedJson(name: String, propertiesJson: String, scope: [String: String], target: String?) {}
    public func buttonClicked(name: String, properties: [String: String], scope: [String: String], target: String?) {}
}
