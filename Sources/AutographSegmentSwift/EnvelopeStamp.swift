import Foundation
import Segment

/// Helpers for the JSON strings Kotlin passes across the bridge, the per-event metadata enrichment,
/// and the timestamp conversion the stamping plugin uses. Pulled out so they are testable without a
/// full `Analytics` pipeline.
enum EnvelopeStamp {

    static func decode(_ json: String) -> [String: Any]? {
        guard let data = json.data(using: .utf8), !json.isEmpty else { return nil }
        return try? JSONSerialization.jsonObject(with: data) as? [String: Any]
    }

    /// The enrichment that adds an event's metadata fields to the `instrumentation` block the stamping
    /// plugin wrote, or nil when there is no metadata. Per-event enrichments run after every `.before`
    /// and `.enrichment` plugin, so the block is there by then. One that is not (the event was stamped
    /// nowhere) is left alone: creating it here would make the plugin treat a replay as stamped.
    static func metadataEnrichments(_ metadataJson: String) -> [EnrichmentClosure]? {
        guard let metadata = decode(metadataJson), !metadata.isEmpty else { return nil }
        return [{ event in
            guard var workingEvent = event,
                  var context = workingEvent.context?.dictionaryValue,
                  let instrumentation = context["instrumentation"] as? [String: Any],
                  instrumentation["event_id"] is String
            else { return event }
            // Metadata never carries an envelope key, so the envelope wins only in theory.
            context["instrumentation"] = instrumentation.merging(metadata) { stamped, _ in stamped }
            if let merged = try? JSON(context) {
                workingEvent.context = merged
            }
            return workingEvent
        }]
    }

    private static let fractional: ISO8601DateFormatter = {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions.update(with: .withFractionalSeconds)
        return formatter
    }()

    private static let whole = ISO8601DateFormatter()

    /// analytics-swift's `timestamp` (ISO 8601, with fractional seconds) as epoch millis, or nil.
    static func epochMillis(_ timestamp: String?) -> Int64? {
        guard let timestamp, let date = fractional.date(from: timestamp) ?? whole.date(from: timestamp) else {
            return nil
        }
        return Int64((date.timeIntervalSince1970 * 1000).rounded())
    }

    static func iso8601(_ date: Date) -> String {
        fractional.string(from: date)
    }
}
