import Autograph

public protocol AutographScreenDisplayViewing: AutographScreenViewing {
    func setViewed(viewed: Bool)
}
public protocol AutographScreenDisplayCapturing: AutographScreenCapturing {
    associatedtype DisplayView: AutographScreenDisplayViewing
    func entering(name: String) -> DisplayView
}
extension AutographScreenView: AutographScreenDisplayViewing {}
extension AutographScreenCapture: AutographScreenDisplayCapturing {}

public enum AutographTrial {
    public static var log: (String) -> Void = { _ in }
    static func enter(_ capture: any AutographScreenCapturing, _ name: String) -> any AutographScreenViewing {
        guard let new = capture as? any AutographScreenDisplayCapturing else {
            log("ROUTE 1.0 \(name)")
            return capture.appeared(name: name)
        }
        let view = new.entering(name: name)
        view.setViewed(viewed: true)
        log("ROUTE new \(name)")
        return view
    }
}
