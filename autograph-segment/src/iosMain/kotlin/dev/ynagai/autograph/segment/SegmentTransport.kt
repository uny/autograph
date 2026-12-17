package dev.ynagai.autograph.segment

import dev.ynagai.autograph.Envelope
import dev.ynagai.autograph.EnvelopeSource
import dev.ynagai.autograph.EventMetadata
import dev.ynagai.autograph.MetadataAwareTransport
import dev.ynagai.autograph.Transport
import dev.ynagai.autograph.asJsonObject
import kotlinx.serialization.json.JsonElement
import platform.Foundation.NSLock
import kotlin.concurrent.Volatile

/**
 * Bridge to Segment's `analytics-swift` SDK, implemented in Swift by the app.
 *
 * `analytics-swift` exposes a pure-Swift API that is not visible to Kotlin/Native
 * interop, so the app adds the SDK via SwiftPM and injects an adapter implementing
 * this interface. A ready-made adapter is published as the `AutographSegmentSwift`
 * Swift package product (`AutographSegmentBridge`), making the wiring a single line.
 *
 * **Stamping happens inside the bridge's pipeline, as on Android.** [connect] hands the bridge a
 * [SegmentStamper] once, before any event. The bridge calls [SegmentStamper.stamp] exactly once for
 * every event that passes through its SDK's pipeline — the events this interface delivers *and* the
 * ones the SDK generates itself, such as `Application Opened` — sets the event's `messageId` to
 * [SegmentStamp.eventId], and writes [SegmentStamp.instrumentationJson] to `context.instrumentation`.
 * `AutographSegmentBridge` does this with an analytics-swift `.before` plugin. An event that already
 * carries an `instrumentation` block with an `event_id` is left as it is, so a replayed event is not
 * stamped twice.
 *
 * JSON payloads cross the bridge as strings. [track] and [screen] also carry `metadataJson`: the
 * event's metadata fields (its kind, an impression's thresholds, its screen view id) as a JSON
 * object, or an empty string when there are none. The bridge adds them to the `instrumentation`
 * block it stamped for that event, and never creates the block from them.
 *
 * [reset] resets the SDK's own identity. The session is not the bridge's to rotate: [SegmentTransport]
 * has already started a new one, durably, by the time it calls [reset].
 *
 * Changed in 0.14.0 (#347): before, the core stamped each event and passed `messageId` and
 * `instrumentationJson` to [track]/[screen]/[identify], so events the SDK generated itself carried no
 * envelope on iOS.
 */
public interface SegmentBridge {
    public fun connect(stamper: SegmentStamper)
    public fun track(name: String, propertiesJson: String, metadataJson: String)
    public fun screen(name: String, propertiesJson: String, metadataJson: String)
    public fun identify(userId: String, traitsJson: String)
    public fun flush()
    public fun reset()
}

/**
 * Stamps the Autograph envelope for a [SegmentBridge], from inside its SDK's pipeline.
 *
 * The library creates it and passes it to [SegmentBridge.connect]; it wraps the tracker's single
 * envelope source, so `seq` stays one sequence whether an event came from the tracker or from the
 * SDK. Thread-safe. Every method returns its result as strings, because a Kotlin JSON object cannot
 * cross into Swift safely (#298/#299).
 *
 * No method throws: a failure (for example the sequence store failing to persist) returns null, and
 * the bridge passes the event on unstamped. An exception escaping into a Swift caller would end the
 * process instead.
 */
public class SegmentStamper internal constructor(
    private val envelopes: EnvelopeSource,
) {
    private val lock = NSLock()

    // A reset whose rotation failed (the store threw). Until a retry succeeds nothing is stamped, so no
    // event is attributed to the session the reset was meant to end.
    private var resetPending = false

    /**
     * Stamps one event whose creation time is [eventTimestampMillis] (epoch millis — Segment's own
     * `timestamp` for the event), advancing the sequence counters. Null if stamping failed.
     */
    public fun stamp(eventTimestampMillis: Long): SegmentStamp? =
        guarded { envelopes.stamp(eventTimestampMillis) }

    /** As [stamp], recording the current time; for an event whose own timestamp is missing or unreadable. */
    public fun stampNow(): SegmentStamp? = guarded { envelopes.stamp() }

    /** Starts a new session (see [EnvelopeSource.reset]); false if the rotation failed and is left pending. */
    internal fun rotateSession(): Boolean = locked {
        resetPending = true
        retryPendingReset()
    }

    private fun retryPendingReset(): Boolean {
        if (resetPending) {
            try {
                envelopes.reset()
                resetPending = false
            } catch (_: Throwable) {
                // Left pending: the next stamp retries.
            }
        }
        return !resetPending
    }

    // Throwable, not Exception: an Error crossing into Swift ends the process just the same.
    private inline fun guarded(stamp: () -> Envelope): SegmentStamp? = locked {
        if (!retryPendingReset()) return@locked null
        try {
            val envelope = stamp()
            SegmentStamp(envelope.eventId, envelope.toJson().toString())
        } catch (_: Throwable) {
            null
        }
    }

    private inline fun <T> locked(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}

/** One stamped envelope: the id to use as the event's `messageId`, and the `instrumentation` block as JSON. */
public class SegmentStamp internal constructor(
    public val eventId: String,
    public val instrumentationJson: String,
)

/**
 * Delivers events through Segment's `analytics-swift` SDK via an injected [SegmentBridge].
 *
 * Stamping happens inside Segment's pipeline (see [SegmentBridge]), so events the Segment SDK
 * generates itself, such as its lifecycle events, carry the envelope too, and `seq` counts them.
 * analytics-swift runs that pipeline synchronously on the thread that fires the event, so stamping —
 * and, under the default [dev.ynagai.autograph.SeqPersistence.EveryEvent], writing the sequence
 * high-water mark — runs on the caller's thread, often the main thread.
 */
public class SegmentTransport(
    private val bridge: SegmentBridge,
) : Transport, MetadataAwareTransport {

    override val stampsInPipeline: Boolean get() = true

    @Volatile
    private var stamper: SegmentStamper? = null

    override fun connect(envelopes: EnvelopeSource) {
        val created = SegmentStamper(envelopes)
        stamper = created
        bridge.connect(created)
    }

    // `asJsonObject()` is what makes the payload JSON, and it is load-bearing rather than tidy:
    // the parameter is the `Map` interface (#193), and only `JsonObject.toString()` emits JSON —
    // any other map renders as `{k=v}`, which the Swift adapter's decoder rejects, silently
    // dropping every property. The compiler cannot enforce this one, because `toString()` is
    // legal on `Map` too.
    override fun track(name: String, properties: Map<String, JsonElement>, envelope: Envelope?) {
        bridge.track(name, properties.asJsonObject().toString(), "")
    }

    override fun track(name: String, properties: Map<String, JsonElement>, envelope: Envelope?, metadata: EventMetadata) {
        bridge.track(name, properties.asJsonObject().toString(), metadata.toJson().toString())
    }

    override fun screen(name: String, properties: Map<String, JsonElement>, envelope: Envelope?) {
        bridge.screen(name, properties.asJsonObject().toString(), "")
    }

    override fun screen(name: String, properties: Map<String, JsonElement>, envelope: Envelope?, metadata: EventMetadata) {
        bridge.screen(name, properties.asJsonObject().toString(), metadata.toJson().toString())
    }

    override fun identify(userId: String, traits: Map<String, JsonElement>, envelope: Envelope?) {
        bridge.identify(userId, traits.asJsonObject().toString())
    }

    override fun flush() {
        bridge.flush()
    }

    // The core hands a pipeline transport's reset over whole (it does not rotate the session itself).
    // The rotation runs here, synchronously and durably, before the SDK's identity reset: every event
    // stamped after this returns is in the new session, even if the process dies right after. An event
    // the SDK is still holding (its startup queue, or an app plugin that buffers) is stamped when it is
    // replayed, so it lands in the new session even if it was fired before the reset (#347).
    // A failed rotation stays pending and is retried before the next stamp; the identity reset runs
    // regardless, because keeping the old user's identity is the worse failure.
    override fun reset() {
        stamper?.rotateSession()
        bridge.reset()
    }
}
