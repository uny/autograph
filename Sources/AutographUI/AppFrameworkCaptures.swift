import Autograph

// An app that builds its own Kotlin framework has its own copy of each Kotlin class: `Shared`'s
// `AutographScreenCapture` and `Autograph`'s are different types with the same members. These protocols
// repeat those members, so the app's copy conforms with an empty extension, written once:
//
//     import AutographUI
//     import Shared
//
//     extension Shared.AutographScreenView: AutographUI.AutographScreenViewing {}
//     extension Shared.AutographScreenCapture: AutographUI.AutographScreenCapturing {}
//     extension Shared.AutographElementCapture: AutographUI.AutographElementCapturing {}
//
// Apps conform to them, so a new requirement breaks every one of those apps (ADR 0001 §2c).

/// A screen reported by an ``AutographScreenCapturing``, until ``disappeared()``.
///
/// The members of the Kotlin class `AutographScreenView`.
public protocol AutographScreenViewing: AnyObject {
    /// Reports whether the screen is on display. Each change to `true` records one `Screen Viewed`.
    func setViewed(viewed: Bool)

    /// Gives the screen a new name without it leaving; records it if the screen is on display.
    func renamed(name: String)

    /// Ends the screen. Safe to call more than once.
    func disappeared()
}

/// What `.autographScreenCapture(_:)` needs from a screen capture: the members of the Kotlin class
/// `AutographScreenCapture`, so that the copy in an app's own Kotlin framework can be passed too.
public protocol AutographScreenCapturing: AnyObject {
    associatedtype ScreenView: AutographScreenViewing

    /// Makes the screen named `name` the current one. It is recorded by its first
    /// ``AutographScreenViewing/setViewed(viewed:)``, not by this call.
    func entering(name: String) -> ScreenView
}

/// What `.autographElementCapture(_:)` needs from an element capture: the members of the Kotlin class
/// `AutographElementCapture`, so that the copy in an app's own Kotlin framework can be passed too.
public protocol AutographElementCapturing: AnyObject {
    /// Records an explicit event; `autograph.track(_:properties:target:)` calls it.
    func clicked(name: String, properties: [String: String], scope: [String: String], target: String?)

    /// Records an explicit event with JSON properties; `autograph.track(_:propertiesJson:target:)` calls it.
    func clickedJson(name: String, propertiesJson: String, scope: [String: String], target: String?)

    /// Records the tap of an ``AutographButton``.
    func buttonClicked(name: String, properties: [String: String], scope: [String: String], target: String?)
}

extension AutographScreenView: AutographScreenViewing {}
extension AutographScreenCapture: AutographScreenCapturing {}
extension AutographElementCapture: AutographElementCapturing {}
