import Segment
import XCTest

@testable import AutographSegmentSwift

final class EnvelopeStampTests: XCTestCase {

    func testDecodeParsesAFlatJsonObject() {
        let decoded = EnvelopeStamp.decode(#"{"target":"share_button","count":3}"#)

        XCTAssertEqual(decoded?["target"] as? String, "share_button")
        XCTAssertEqual(decoded?["count"] as? Int, 3)
    }

    func testDecodeReturnsNilForEmptyString() {
        XCTAssertNil(EnvelopeStamp.decode(""))
    }

    func testNoMetadataMeansNoEnrichment() {
        XCTAssertNil(EnvelopeStamp.metadataEnrichments(""))
        XCTAssertNil(EnvelopeStamp.metadataEnrichments("{}"))
    }

    func testMetadataIsMergedIntoAStampedBlockWithoutTouchingTheEnvelope() {
        var event = TrackEvent(event: "Seen", properties: nil)
        event.messageId = "evt-1"
        event.context = try? JSON(["existing": "value", "instrumentation": ["event_id": "evt-1", "seq": 7]])

        let enrichment = EnvelopeStamp.metadataEnrichments(#"{"kind":"impression","seq":99}"#)!.first!
        let result = enrichment(event) as? TrackEvent

        XCTAssertEqual(result?.messageId, "evt-1")
        let context = result?.context?.dictionaryValue
        XCTAssertEqual(context?["existing"] as? String, "value", "must not clobber existing context entries")
        let instrumentation = context?["instrumentation"] as? [String: Any]
        XCTAssertEqual(instrumentation?["kind"] as? String, "impression")
        XCTAssertEqual(instrumentation?["seq"] as? Int, 7, "an envelope key is never overwritten")
    }

    func testMetadataNeverCreatesTheBlock() {
        var event = TrackEvent(event: "Unstamped", properties: nil)
        event.context = try? JSON(["existing": "value"])

        let result = EnvelopeStamp.metadataEnrichments(#"{"kind":"impression"}"#)!.first!(event) as? TrackEvent

        XCTAssertNil(result?.context?.dictionaryValue?["instrumentation"])
    }

    func testEpochMillisReadsSegmentTimestamps() {
        XCTAssertEqual(EnvelopeStamp.epochMillis("2026-12-17T01:02:03.456Z"), 1_797_469_323_456)
        XCTAssertEqual(EnvelopeStamp.epochMillis("2026-12-17T01:02:03Z"), 1_797_469_323_000)
        XCTAssertNil(EnvelopeStamp.epochMillis("not a date"))
        XCTAssertNil(EnvelopeStamp.epochMillis(nil))
        let now = Date()
        let roundTrip = EnvelopeStamp.epochMillis(EnvelopeStamp.iso8601(now))!
        XCTAssertEqual(Double(roundTrip), now.timeIntervalSince1970 * 1000, accuracy: 1)
    }
}
