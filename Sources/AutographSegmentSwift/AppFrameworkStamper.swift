import Autograph

// The Segment half of AutographUI's `AppFrameworkCaptures.swift`: the members of the Kotlin classes
// `SegmentStamp` and `SegmentStamper`, so that the copies in an app's own Kotlin framework conform with an
// empty extension. Apps conform to them, so a new requirement breaks every one of those apps
// (ADR 0001 §2c).

/// One stamped envelope: the members of the Kotlin class `SegmentStamp`.
public protocol AutographSegmentStamped: AnyObject {
    /// The id to use as the event's `messageId`.
    var eventId: String { get }

    /// The `context.instrumentation` block, as JSON.
    var instrumentationJson: String { get }
}

/// What ``AutographSegmentBridge/connect(stamping:)`` needs: the members of the Kotlin class
/// `SegmentStamper`.
public protocol AutographSegmentStamping: AnyObject {
    associatedtype Stamp: AutographSegmentStamped

    /// Stamps an event created at `eventTimestampMillis` (epoch millis). Nil if stamping failed.
    func stamp(eventTimestampMillis: Int64) -> Stamp?

    /// Stamps an event whose own time is unknown, with the current time. Nil if stamping failed.
    func stampNow() -> Stamp?
}

extension SegmentStamp: AutographSegmentStamped {}
extension SegmentStamper: AutographSegmentStamping {}
