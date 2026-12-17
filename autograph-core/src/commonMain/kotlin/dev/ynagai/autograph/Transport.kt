package dev.ynagai.autograph

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Provides instrumentation envelopes. Implemented by the library core; transports that
 * run their own event pipeline (e.g. Segment) call [stamp] from inside that pipeline so
 * that sequence numbers match the actual enqueue order — including events the transport
 * generates itself, such as lifecycle events.
 */
public interface EnvelopeSource {
    /**
     * Returns a new envelope, recording the current time as its `event_timestamp`. Thread-safe;
     * each call advances the sequence counters. A transport that stamps inside its own pipeline
     * should prefer the overload below with the event's own creation time when its pipeline carries
     * one (Segment's does) — `event_timestamp` is defined as when the event was fired, not when the
     * pipeline reached it. This is the fallback for a pipeline that carries no such time.
     */
    public fun stamp(): Envelope

    /**
     * Returns a new envelope recording [eventTimestampMillis] as its `event_timestamp` — captured
     * at the `track`/`screen`/`identify` call site so the timestamp reflects when the app fired the
     * event, not when the serial dispatcher later drained and stamped it (which can lag under
     * backpressure). A transport stamping in its own pipeline passes the event's creation time here
     * for the same reason. Thread-safe; each call advances the sequence counters. The default ignores
     * the timestamp and delegates to [stamp]; the library core overrides it to honor the value.
     */
    public fun stamp(eventTimestampMillis: Long): Envelope = stamp()

    /**
     * Rotates the session (e.g. on logout): starts a fresh session id and per-session sequence.
     * Device-lifetime counters are preserved. Thread-safe.
     *
     * A transport that stamps in its own pipeline ([Transport.stampsInPipeline]) calls this from its
     * own `reset`, and decides how to order it against the events in flight, keeping call order
     * where its pipeline allows: `SegmentTransport` on Android posts the rotation behind the events
     * already on analytics-kotlin's dispatcher, and on iOS rotates synchronously on the caller's
     * thread, where analytics-swift stamps.
     * Neither can reach an event the SDK is still *holding* (its startup queue, or an app plugin that
     * buffers): that event is stamped when it is replayed, into the new session, even if it was fired
     * before the reset. Transports that let the core stamp never call this; the core drives their
     * reset itself.
     */
    public fun reset()
}

/**
 * SPI implemented by transport adapters (e.g. `autograph-segment`).
 *
 * Autograph deliberately owns no queueing, batching, or retry logic — those concerns
 * belong to the transport underneath.
 */
public interface Transport {

    /**
     * True when this transport calls [EnvelopeSource.stamp] inside its own pipeline.
     * In that case the core passes `envelope = null` to the event methods and the
     * transport is responsible for stamping every event exactly once.
     */
    public val stampsInPipeline: Boolean get() = false

    /** Called once during setup, before any events are sent. */
    public fun connect(envelopes: EnvelopeSource) {}

    // Properties are the `Map` interface rather than `JsonObject` deliberately, and implementations
    // must keep it that way: Kotlin/Native passes a Swift dictionary into a Map *subtype* unchecked,
    // and reading it there is a SIGSEGV, not a catchable failure (#193). Narrow with `asJsonObject()`.
    // A transport implemented in Swift receives each nested object or array value as its JSON text,
    // because Kotlin/Native cannot hand one over as a `JsonElement` (#299, see `Tracker`).
    public fun track(name: String, properties: Map<String, JsonElement>, envelope: Envelope?)

    public fun screen(name: String, properties: Map<String, JsonElement>, envelope: Envelope?)

    public fun identify(userId: String, traits: Map<String, JsonElement>, envelope: Envelope?)

    public fun flush() {}

    public fun reset() {}
}
