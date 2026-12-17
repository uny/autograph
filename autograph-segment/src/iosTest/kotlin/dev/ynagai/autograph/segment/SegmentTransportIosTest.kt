package dev.ynagai.autograph.segment

import dev.ynagai.autograph.Autograph
import dev.ynagai.autograph.InMemorySeqStore
import dev.ynagai.autograph.RESERVED_METADATA_KEY
import dev.ynagai.autograph.SeqStore
import dev.ynagai.autograph.SequenceMode
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.time.Clock
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A bridge whose "pipeline" stamps every event it delivers, the way `AutographSegmentBridge`'s
 * `.before` plugin does, and records what it emitted in order. [sdkEvent] stands in for an event the
 * Segment SDK generates itself.
 */
private class FakePipelineBridge : SegmentBridge {
    data class Emitted(val name: String, val payloadJson: String, val metadataJson: String, val stamp: SegmentStamp?)

    lateinit var stamper: SegmentStamper
    var connects = 0
    var resets = 0
    var stampAtReset: SegmentStamp? = null
    val emitted = mutableListOf<Emitted>()

    override fun connect(stamper: SegmentStamper) {
        this.stamper = stamper
        connects++
    }

    override fun track(name: String, propertiesJson: String, metadataJson: String) {
        emitted += Emitted(name, propertiesJson, metadataJson, stamper.stamp(Clock.System.now().toEpochMilliseconds()))
    }

    override fun screen(name: String, propertiesJson: String, metadataJson: String) {
        emitted += Emitted(name, propertiesJson, metadataJson, stamper.stamp(Clock.System.now().toEpochMilliseconds()))
    }

    override fun identify(userId: String, traitsJson: String) {
        emitted += Emitted(userId, traitsJson, "", stamper.stamp(Clock.System.now().toEpochMilliseconds()))
    }

    fun sdkEvent(name: String) {
        emitted += Emitted(name, "{}", "", stamper.stampNow())
    }

    override fun flush() {}

    override fun reset() {
        resets++
        stampAtReset = stamper.stampNow()
    }
}

private class FailingStore(private val delegate: InMemorySeqStore = InMemorySeqStore()) : SeqStore by delegate {
    var fail = false
    override fun flush() {
        if (fail) error("disk full")
    }
}

private fun SegmentStamp?.field(key: String): JsonElement? =
    this?.let { Json.parseToJsonElement(it.instrumentationJson).jsonObject[key] }

class SegmentTransportIosTest {

    private fun tracker(bridge: SegmentBridge, store: SeqStore = InMemorySeqStore()) = Autograph {
        transport(SegmentTransport(bridge))
        this.store = store
        sequence = SequenceMode.PerSession
        dispatcher = Dispatchers.Unconfined
    }

    /** #347: the SDK's own events take their `seq` from the same source as the tracker's — no collision, no gap. */
    @Test
    fun sdkGeneratedEventsShareTheTrackersSequence() {
        val bridge = FakePipelineBridge()
        tracker(bridge).apply {
            track("A")
            bridge.sdkEvent("Application Opened")
            identify("user-1")
            screen("Home")
        }

        assertEquals(1, bridge.connects)
        assertEquals(listOf(1L, 2L, 3L, 4L), bridge.emitted.map { it.stamp.field("seq")!!.jsonPrimitive.long })
        val ids = bridge.emitted.map { it.stamp!!.eventId }
        assertEquals(ids.size, ids.toSet().size, "every event gets its own event_id")
        bridge.emitted.forEach {
            assertEquals(it.stamp!!.eventId, it.stamp.field("event_id")!!.jsonPrimitive.content)
        }
    }

    @Test
    fun theCoreHandsTheEventOverUnstampedAndForwardsMetadataSeparately() {
        val bridge = FakePipelineBridge()
        val metadata = JsonPrimitive("""{"kind":"impression","screen_view_id":"sv-1"}""")
        tracker(bridge).apply {
            track("Plain")
            track("Seen", mapOf(RESERVED_METADATA_KEY to metadata, "item" to JsonPrimitive("a")))
            screen("Home", mapOf(RESERVED_METADATA_KEY to metadata))
        }

        val (plain, seen, home) = bridge.emitted
        assertEquals("", plain.metadataJson)
        assertEquals("""{"item":"a"}""", seen.payloadJson, "the reserved key never reaches the properties")
        val seenMetadata = Json.parseToJsonElement(seen.metadataJson).jsonObject
        assertEquals("impression", seenMetadata["kind"]!!.jsonPrimitive.content)
        assertEquals("sv-1", seenMetadata["screen_view_id"]!!.jsonPrimitive.content)
        assertTrue(home.metadataJson.contains("sv-1"))
        assertNull(plain.stamp.field("kind"), "metadata is the bridge's to merge, not part of the stamp")
    }

    /** The transport rotates the session itself, before the bridge resets the SDK's identity (#347). */
    @Test
    fun resetRotatesTheSessionBeforeTheBridgesReset() {
        val bridge = FakePipelineBridge()
        val tracker = tracker(bridge)
        tracker.track("Before")
        tracker.reset()

        assertEquals(1, bridge.resets)
        val before = bridge.emitted[0].stamp
        assertTrue(before.field("session_id") != bridge.stampAtReset.field("session_id"), "the new session already exists when the bridge resets")
        assertEquals(1L, bridge.stampAtReset.field("seq")!!.jsonPrimitive.long)
    }

    /**
     * A rotation that fails (the store throws) is retried before the next stamp, and until it succeeds
     * nothing is stamped: no event may be attributed to the session the reset was meant to end. The
     * bridge's identity reset runs regardless, and nothing throws into the caller.
     */
    @Test
    fun aFailedRotationIsRetriedBeforeTheNextStamp() {
        val bridge = FakePipelineBridge()
        val failing = FailingStore()
        val tracker = tracker(bridge, failing)
        tracker.track("Before")
        val before = bridge.emitted[0].stamp
        failing.fail = true
        tracker.reset()

        assertEquals(1, bridge.resets)
        assertNull(bridge.stampAtReset, "nothing is stamped while the rotation is pending")
        assertNull(bridge.stamper.stamp(Clock.System.now().toEpochMilliseconds()))
        failing.fail = false
        val after = bridge.stamper.stampNow()
        assertNotNull(after)
        assertTrue(before.field("session_id") != after.field("session_id"))
        assertEquals(1L, after.field("seq")!!.jsonPrimitive.long)
    }

    /** An exception must not cross into the Swift plugin that called the stamper: it would end the process. */
    @Test
    fun aFailingStoreYieldsNoStampInsteadOfThrowing() {
        val bridge = FakePipelineBridge()
        val failing = FailingStore()
        tracker(bridge, failing)
        failing.fail = true

        assertNull(bridge.stamper.stamp(Clock.System.now().toEpochMilliseconds()))
        assertNull(bridge.stamper.stampNow())
        failing.fail = false
        assertNotNull(bridge.stamper.stampNow())
    }

    /**
     * The transport is called directly, with a plain map — the shape its `Map<String, JsonElement>`
     * parameter admits and a Swift caller of this public class produces. Going through [Autograph]
     * instead would narrow the map before the transport ever saw it: `Map.toString()` emits `{k="v"}`,
     * not JSON, and the Swift adapter's `JSONSerialization` decode of that returns nil, dropping every
     * property silently (#193 follow-up).
     */
    @Test
    fun payloadsAreJsonEvenWhenTheCallerPassesAPlainMap() {
        val bridge = FakePipelineBridge()
        val transport = SegmentTransport(bridge)
        tracker(bridge) // connects the bridge's stamper
        val properties = mapOf<String, JsonElement>("plan" to JsonPrimitive("pro"))

        transport.track("Upgraded", properties, null)
        transport.screen("Checkout", properties, null)
        transport.identify("user-1", properties, null)

        val expected = """{"plan":"pro"}"""
        assertEquals(listOf(expected, expected, expected), bridge.emitted.map { it.payloadJson })
    }
}
