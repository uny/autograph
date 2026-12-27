package dev.ynagai.autograph

import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

class StamperTest {

    private var now = 1_000_000L
    private val store = InMemorySeqStore()

    private fun stamper(
        mode: SequenceMode = SequenceMode.Both,
        persistence: SeqPersistence = SeqPersistence.EveryEvent,
        timeout: kotlin.time.Duration = 30.minutes,
        schemaVersion: String? = null,
    ) = Stamper(
        idGen = EventId.UuidV7,
        mode = mode,
        persistence = persistence,
        sessionConfig = SessionConfig(backgroundTimeout = timeout),
        store = store,
        clock = { now },
        schemaVersion = schemaVersion,
    )

    @Test
    fun sequenceIsMonotonicFromOne() {
        val s = stamper()
        val envelopes = (1..5).map { s.stamp() }
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), envelopes.map { it.seq })
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), envelopes.map { it.globalSeq })
    }

    @Test
    fun sequenceModeNoneOmitsCounters() {
        val s = stamper(mode = SequenceMode.None)
        val envelope = s.stamp()
        assertNull(envelope.seq)
        assertNull(envelope.globalSeq)
    }

    @Test
    fun perSessionModeStampsSessionSeqOnly() {
        val envelope = stamper(mode = SequenceMode.PerSession).stamp()
        assertEquals(1L, envelope.seq)
        assertNull(envelope.globalSeq, "PerSession must not stamp a device-lifetime counter")
    }

    @Test
    fun perDeviceModeStampsGlobalSeqOnly() {
        val envelope = stamper(mode = SequenceMode.PerDevice).stamp()
        assertNull(envelope.seq, "PerDevice must not stamp a per-session counter")
        assertEquals(1L, envelope.globalSeq)
    }

    @Test
    fun sessionRotatesAfterTimeoutAndResetsSessionSeq() {
        val s = stamper()
        val first = s.stamp()
        assertEquals(1L, first.seq)

        now += 31.minutes.inWholeMilliseconds
        val second = s.stamp()

        assertNotEquals(first.session.id, second.session.id)
        assertEquals(1L, second.seq, "per-session seq must restart in a new session")
        assertEquals(2L, second.globalSeq, "global seq must keep counting across sessions")
    }

    @Test
    fun sessionIdsAreTimeOrderedUuidV7() {
        // Every other assertion about session.id here is equality or inequality, which `Uuid.random()`
        // would satisfy too — so nothing else pins the *shape*. Two properties matter: the id is a v7
        // (so it sorts), and a later session's id sorts after an earlier one. The stdlib's
        // `Uuid.generateV7()` stamps wall time, not the injected clock, so the rotation below is
        // forced through the test clock while the ordering is what the generator's process-wide
        // monotonicity guarantees — even when both rotations land in the same wall millisecond.
        val s = stamper()
        val first = s.stamp().session.id
        assertEquals('7', first[14], "session id must be a UUIDv7, got $first")

        now += 31.minutes.inWholeMilliseconds
        val second = s.stamp().session.id
        assertTrue(second > first, "a later session's id must sort after an earlier one: $first then $second")
    }

    @Test
    fun sessionSurvivesWithinTimeout() {
        val s = stamper()
        val first = s.stamp()
        now += 5.minutes.inWholeMilliseconds
        val second = s.stamp()
        assertEquals(first.session.id, second.session.id)
        assertEquals(2L, second.seq)
    }

    @Test
    fun everyEventPersistenceResumesExactlyAcrossRestart() {
        stamper().apply { repeat(3) { stamp() } }

        // Simulate a process restart within the session timeout: same store, new Stamper.
        val resumed = stamper().stamp()
        assertEquals(4L, resumed.seq)
        assertEquals(4L, resumed.globalSeq)
    }

    @Test
    fun restartAfterTimeoutStartsNewSessionButKeepsGlobalSeq() {
        val first = stamper().stamp()

        now += 31.minutes.inWholeMilliseconds
        val resumed = stamper().stamp()

        assertNotEquals(first.session.id, resumed.session.id)
        assertEquals(1L, resumed.seq)
        assertEquals(2L, resumed.globalSeq)
    }

    @Test
    fun chunkedPersistenceNeverReusesNumbersAfterCrash() {
        val chunked = SeqPersistence.Chunked(10)
        val s = stamper(persistence = chunked)
        repeat(3) { s.stamp() } // persisted high-water mark is still at the last boundary

        // Simulate a crash + restart: counters skip to the next chunk boundary.
        val resumed = stamper(persistence = chunked).stamp()
        assertTrue(resumed.globalSeq!! > 3L, "resumed global seq must not collide with pre-crash values")
        assertEquals(11L, resumed.globalSeq)
    }

    @Test
    fun resetStartsNewSessionButKeepsGlobalSeq() {
        val s = stamper()
        val first = s.stamp()
        s.reset()
        val second = s.stamp()
        assertNotEquals(first.session.id, second.session.id)
        assertEquals(1L, second.seq)
        assertEquals(2L, second.globalSeq)
    }

    @Test
    fun envelopeJsonContainsExpectedFields() {
        val envelope = stamper().stamp()
        val json = envelope.toJson()
        assertEquals(envelope.eventId, json["event_id"]?.toString()?.trim('"'))
        assertEquals("1", json["seq"]?.toString())
        assertTrue(json.containsKey("session_id"))
        assertTrue(json.containsKey("session_start"))
        assertTrue(json.containsKey("sdk"))
        assertTrue(json.containsKey("event_timestamp"))
    }

    /**
     * The README's stability note lists these names as the stable envelope, and its JSON example shows
     * them. A field added to or renamed in [Envelope.toJson] fails here: update both places with it.
     */
    @OptIn(AutographInternalApi::class)
    @Test
    fun envelopeJsonHasExactlyTheFieldsTheReadmeListsAsStable() {
        val full = createEnvelope(
            eventId = "e",
            sessionId = "s",
            sessionStartEpochMillis = 1,
            seq = 1,
            globalSeq = 1,
            sdk = "autograph/test",
            eventTimestamp = "1970-01-01T00:00:00Z",
            schemaVersion = "1",
            metadata = createEventMetadata(
                kind = EventKinds.IMPRESSION,
                impressionMinDurationMs = 500,
                impressionMinFractionVisible = 0.5,
                screenViewId = "v",
            ),
        ).toJson()
        assertEquals(
            setOf(
                "event_id", "seq", "global_seq", "session_id", "session_start", "sdk", "event_timestamp",
                "schema_version", "kind", "screen_view_id", "impression",
            ),
            full.keys,
        )
        assertEquals(setOf("min_duration_ms", "min_fraction_visible"), full.getValue("impression").jsonObject.keys)
    }

    @Test
    fun eventTimestampReflectsTheClockAtStampTime() {
        val s = stamper()
        val first = s.stamp()
        assertEquals("1970-01-01T00:16:40Z", first.eventTimestamp, "must render the clock's epoch millis as an ISO-8601 UTC instant")

        now += 5.minutes.inWholeMilliseconds
        val second = s.stamp()
        assertNotEquals(first.eventTimestamp, second.eventTimestamp, "each stamp captures the clock at its own call time")
    }

    @Test
    fun stampRecordsThePassedEventTimestampNotTheClock() {
        val s = stamper() // clock is fixed at now = 1_000_000
        val envelope = s.stamp(eventTimestampMillis = 2_000_000L)
        assertEquals(
            "1970-01-01T00:33:20Z",
            envelope.eventTimestamp,
            "must render the caller-supplied event timestamp (2_000_000ms), not the clock (1_000_000ms)",
        )
    }

    @Test
    fun sdkIsDerivedFromTheBuildVersionNotAHardcodedLiteral() {
        assertTrue(AUTOGRAPH_VERSION.isNotBlank(), "the generated build version must be present")
        assertEquals(
            "autograph/$AUTOGRAPH_VERSION",
            SDK_ID,
            "SDK_ID must be built from the project version, not a re-hardcoded literal (see #50)",
        )
        assertEquals(SDK_ID, stamper().stamp().sdk)
    }

    @Test
    fun schemaVersionIsOmittedWhenUnset() {
        val envelope = stamper().stamp()
        assertNull(envelope.schemaVersion)
        assertTrue(!envelope.toJson().containsKey("schema_version"))
    }

    @Test
    fun schemaVersionIsStampedAndSerializedWhenSet() {
        val envelope = stamper(schemaVersion = "2024-01").stamp()
        assertEquals("2024-01", envelope.schemaVersion)
        assertEquals("2024-01", envelope.toJson()["schema_version"]?.toString()?.trim('"'))
    }

    @Test
    fun notifyBackgroundPersistsSessionForRestartWithinTimeout() {
        val s = stamper()
        val first = s.stamp()

        now += 5.minutes.inWholeMilliseconds
        s.notifyBackground()

        // Restart 10 minutes later — still within the 30-minute timeout of the
        // last activity persisted by notifyBackground: the session must resume.
        now += 10.minutes.inWholeMilliseconds
        val resumed = stamper().stamp()

        assertEquals(first.session.id, resumed.session.id, "backgrounded session must resume after restart within timeout")
        assertEquals(2L, resumed.seq, "per-session seq continues after a resumed restart")
    }

    @Test
    fun notifyForegroundRotatesExpiredSession() {
        val s = stamper()
        val first = s.stamp()

        now += 31.minutes.inWholeMilliseconds
        s.notifyForeground()
        val after = s.stamp()

        assertNotEquals(first.session.id, after.session.id, "foreground after timeout must start a new session")
        assertEquals(1L, after.seq, "new session restarts the per-session seq")
    }

    @Test
    fun queuedOlderCallTimeDoesNotRegressActivityAndRotatePrematurely() {
        // A non-pipeline event carries its call-site time (see stamp(Long)). If it drains from the
        // dispatcher *after* a synchronous notifyBackground that used the wall clock, its older call
        // time must not move session activity backward — otherwise the next event rotates the
        // session prematurely.
        val s = stamper()
        val first = s.stamp(now) // session S1, activity = now (1_000_000)

        // App backgrounds 20 minutes later (wall clock).
        now += 20.minutes.inWholeMilliseconds
        s.notifyBackground() // real most-recent activity

        // A queued event fired back at t=1_000_000 now drains and stamps with its call time.
        s.stamp(1_000_000L)

        // 20 minutes after the background (well within the 30-minute timeout).
        now += 20.minutes.inWholeMilliseconds
        val after = s.stamp(now)

        assertEquals(
            first.session.id,
            after.session.id,
            "a queued older-call-time event must not regress session activity and force premature rotation",
        )
        assertEquals(3L, after.seq, "the session (and its per-session seq) must be preserved")
    }
}
