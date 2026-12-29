package dev.ynagai.autograph.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.ynagai.autograph.Tracker
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The generation half of [AutocaptureClaims] — the execution evidence iOS resolves against.
 *
 * These are the tests the design's safety argument rests on. "Every failure falls toward a duplicate,
 * never toward a dropped event" is only true while a mark cannot outlive the dispatch that produced
 * it, so each way it could — an activation outside a dispatch, a stale token closing a live
 * generation, evidence surviving a close — is pinned here rather than argued in prose.
 */
class AutocaptureClaimsGenerationTest {

    @Test
    fun marksMadeWhileAGenerationIsOpenAreVisible() {
        val claims = AutocaptureClaims()
        claims.openTapGeneration()

        claims.markInstrumentedClickExecuted()

        assertTrue(claims.instrumentedClickExecutedThisGeneration())
    }

    /**
     * The property that makes VoiceOver double-taps, `Enter` activations, and dialog/popup routes
     * harmless: each invokes [trackClick]'s handler without any pointer dispatch reaching the
     * observer, so the mark has nowhere to land and cannot suppress the next real tap.
     */
    @Test
    fun aMarkOutsideAnyGenerationIsANoOp() {
        val claims = AutocaptureClaims()

        claims.markInstrumentedClickExecuted()

        assertFalse(claims.instrumentedClickExecutedThisGeneration())
        claims.openTapGeneration()
        assertFalse(claims.instrumentedClickExecutedThisGeneration(), "a mark from before the generation must not leak into it")
    }

    @Test
    fun openingAGenerationDiscardsThePreviousOnesEvidence() {
        val claims = AutocaptureClaims()
        val first = claims.openTapGeneration()
        claims.markInstrumentedClickExecuted()

        claims.openTapGeneration()

        assertFalse(claims.instrumentedClickExecutedThisGeneration())
        claims.closeTapGeneration(first)
    }

    @Test
    fun closingAGenerationDiscardsItsEvidence() {
        val claims = AutocaptureClaims()
        val token = claims.openTapGeneration()
        claims.markInstrumentedClickExecuted()

        claims.closeTapGeneration(token)

        assertFalse(claims.instrumentedClickExecutedThisGeneration())
        claims.markInstrumentedClickExecuted()
        assertFalse(claims.instrumentedClickExecutedThisGeneration(), "the generation must be closed, not merely emptied")
    }

    /**
     * The reason [AutocaptureClaims.closeTapGeneration] takes a token at all.
     *
     * The observer's `pointerInput` coroutine restarts whenever its keys change. If the cancelled
     * coroutine's `finally` could close the generation its replacement had just opened, the mark that
     * followed would land nowhere and the tap would be reported twice — or worse, a later mark would
     * be attributed to the wrong dispatch. A stale token has to be inert.
     */
    @Test
    fun aStaleTokenCannotCloseTheCurrentGeneration() {
        val claims = AutocaptureClaims()
        val stale = claims.openTapGeneration()
        claims.openTapGeneration()

        claims.closeTapGeneration(stale)

        claims.markInstrumentedClickExecuted()
        assertTrue(claims.instrumentedClickExecutedThisGeneration(), "the live generation must survive a stale close")
    }

    /**
     * [AutocaptureClaims.clearTapExecution] drops the evidence without closing the generation — what
     * the observer does when it cannot attribute a mark to the pointer it is about to report.
     */
    @Test
    fun clearingExecutionLeavesTheGenerationOpen() {
        val claims = AutocaptureClaims()
        claims.openTapGeneration()
        claims.markInstrumentedClickExecuted()

        claims.clearTapExecution()

        assertFalse(claims.instrumentedClickExecutedThisGeneration())
        claims.markInstrumentedClickExecuted()
        assertTrue(claims.instrumentedClickExecutedThisGeneration(), "the generation must still be open")
    }

    @Test
    fun ignoredBoundsAreIndependentOfTheGeneration() {
        val claims = AutocaptureClaims()
        val key = IgnoredBoundsKey(window = null)
        val region = IgnoredRegion(Rect(0f, 0f, 10f, 10f), Rect(0f, 0f, 10f, 10f), Size(48f, 48f))
        claims.ignored[key] = region

        val token = claims.openTapGeneration()
        claims.markInstrumentedClickExecuted()
        claims.closeTapGeneration(token)

        assertEquals(region, claims.ignored[key], "autographIgnore has no execution to observe and must not ride on the generation")
    }

    /**
     * The once-per-release guard (#210), on every platform: nested roots in one window share a release,
     * and every other match of id and time is a different tap. Each window numbers its pointers on its
     * own, so the first taps in a dialog and in the screen behind it carry the same id; with a frozen
     * clock they share a time too (sample-android's AutocaptureRootTest drives that through real views).
     */
    @Test
    fun aReleaseIsSightedOncePerWindow() {
        val claims = AutocaptureClaims()
        val screen = Any()
        val dialog = Any()

        assertTrue(claims.firstSightingOf(release(id = 0, at = 100), dialog))
        assertFalse(claims.firstSightingOf(release(id = 0, at = 100), dialog), "a nested root in the same window")
        assertTrue(claims.firstSightingOf(release(id = 0, at = 100), screen), "the same id and time in another window")
        assertTrue(claims.firstSightingOf(release(id = 0, at = 200), screen), "the next gesture reuses the id")
        assertTrue(claims.firstSightingOf(release(id = 1, at = 200), screen), "a second finger released at once")
    }

    /** The claims outlive a dismissed dialog; its view must not stay referenced as the last window. */
    @Test
    fun anObserverLeavingForgetsOnlyItsOwnWindow() {
        val claims = AutocaptureClaims()
        val screen = Any()
        val dialog = Any()
        claims.firstSightingOf(release(id = 0, at = 100), dialog)

        claims.forgetSightingsIn(screen)
        assertFalse(claims.firstSightingOf(release(id = 0, at = 100), dialog), "another window leaving keeps the record")

        claims.forgetSightingsIn(dialog)
        assertTrue(claims.firstSightingOf(release(id = 0, at = 100), dialog), "the record named the dialog")
    }
}

private class NoopTracker : Tracker {
    override fun track(name: String, properties: Map<String, JsonElement>, target: String?) {}
    override fun screen(name: String, properties: Map<String, JsonElement>) {}
    override fun identify(userId: String, traits: Map<String, JsonElement>) {}
}

/** Runs [onTrack] from inside `track`, so a test can observe state as the tracker sees it. */
private class ProbingTracker(private val onTrack: () -> Unit) : Tracker {
    override fun track(name: String, properties: Map<String, JsonElement>, target: String?) = onTrack()
    override fun screen(name: String, properties: Map<String, JsonElement>) {}
    override fun identify(userId: String, traits: Map<String, JsonElement>) {}
}

/**
 * The composition-lifecycle wiring [AutocaptureClaimsGenerationTest] can't reach: that
 * [autographIgnore] really registers and removes its bounds through
 * [androidx.compose.runtime.DisposableEffect], and that [trackClick] really marks its execution and
 * really still sets its semantics key.
 *
 * The [trackClick] cases matter more than they look. Its two markers now live in different worlds —
 * a semantics key that Android reads off the ancestry, and an execution mark that iOS reads off the
 * dispatch — and neither platform's tests exercise the other's. A regression that silently dropped
 * one would leave one platform's suppression working and the other's gone.
 */
@OptIn(ExperimentalTestApi::class)
class AutocaptureClaimDisposalTest {

    @Test
    fun leavingCompositionRemovesTheElementsIgnoredBounds() = runComposeUiTest {
        var visible by mutableStateOf(true)
        var claims: AutocaptureClaims? = null
        setContent {
            PlatformAutocaptureTestHost {
                AutographProvider(NoopTracker(), autocapture = Autocapture()) {
                    claims = LocalAutocaptureClaims.current
                    if (visible) {
                        Box(Modifier.testTag("ignored").size(10.dp).autographIgnore())
                    }
                }
            }
        }
        waitForIdle()
        assertTrue(claims?.ignored?.isNotEmpty() == true, "expected the bounds to be registered while composed")

        visible = false
        waitForIdle()

        assertTrue(claims?.ignored?.isEmpty() == true, "expected the bounds to be removed once its composable left the composition")
    }

    /**
     * [autographIgnore] is `composed { semantics{...}.registerIgnoredBounds() }` — the test above only
     * checks the [AutocaptureClaims] map (iOS's path), never that [AutographIgnoredKey] still reaches
     * the [androidx.compose.ui.semantics.SemanticsConfiguration] through the real modifier (Android's
     * path, via `config.isAutocaptureIgnored()`) after that wrapping.
     */
    @Test
    fun autographIgnoreStillSetsTheSemanticsKey() = runComposeUiTest {
        setContent {
            PlatformAutocaptureTestHost {
                AutographProvider(NoopTracker(), autocapture = Autocapture()) {
                    Box(Modifier.testTag("ignored").size(10.dp).autographIgnore())
                }
            }
        }
        waitForIdle()

        val config = onNodeWithTag("ignored").fetchSemanticsNode().config
        assertTrue(config.isAutocaptureIgnored(), "expected AutographIgnoredKey to still reach the SemanticsConfiguration")
    }

    /**
     * [trackClick]'s execution mark, through the real modifier and a real pointer dispatch.
     *
     * The flag is read from *inside* the handlers rather than after the click, because by then the
     * observer has already closed the generation — that is the design working, not a failure. Reading
     * it in flight pins three things at once, and they are exactly the three the iOS suppression rests
     * on:
     *
     * - **A generation is open while the handler runs.** [autocaptureTaps] opens it on the `Initial`
     *   pass, `clickable` invokes the handler on `Main`, and the observer resolves on `Final`. If that
     *   ordering ever stopped holding the mark would land outside any generation and be discarded —
     *   costing a duplicate, never an event, but this is where it would be noticed.
     * - **The mark follows `tracker.track`.** So a throwing tracker leaves no mark and autocapture
     *   still reports the tap: no explicit event was recorded, and suppressing then would lose the
     *   click rather than merely duplicate it.
     * - **The mark precedes the caller's `onClick`.**
     *
     * Raw touch injection, not `performClick`: the latter can invoke the semantics action directly,
     * which never produces the pointer passes this is about.
     */
    @Test
    fun trackClickMarksItsExecutionBetweenTrackAndOnClick() = runComposeUiTest {
        var markedDuringTrack: Boolean? = null
        var markedDuringOnClick: Boolean? = null
        lateinit var claims: AutocaptureClaims
        val tracker = ProbingTracker { markedDuringTrack = claims.instrumentedClickExecutedThisGeneration() }
        setContent {
            PlatformAutocaptureTestHost {
                AutographProvider(tracker, autocapture = Autocapture()) {
                    claims = LocalAutocaptureClaims.current!!
                    Box(
                        Modifier.testTag("tracked").size(40.dp).trackClick("Item Clicked") {
                            markedDuringOnClick = claims.instrumentedClickExecutedThisGeneration()
                        },
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag("tracked").performTouchInput { down(center); up() }
        waitForIdle()

        assertEquals(false, markedDuringTrack, "the mark must follow tracker.track, so a failed track leaves none")
        assertEquals(
            true,
            markedDuringOnClick,
            "expected trackClick to have marked its execution into a generation the observer had open",
        )
    }

    /**
     * The other end of the same dispatch: [autocaptureTaps]'s `finally` really closes the generation
     * it opened.
     *
     * The test above proves a generation is *open* while the handler runs; nothing proved it is shut
     * afterwards, and the whole safety argument for VoiceOver double-taps, `Enter` activations and
     * dialog routes is that a mark made outside a dispatch lands nowhere. Deleting the observer's
     * `try`/`finally` leaves every other test in this repo green — the next dispatch's
     * [AutocaptureClaims.openTapGeneration] re-zeroes the flag before anything reads it — so this is
     * the only place that failure surfaces.
     *
     * Both assertions discriminate, and against different halves: the first fails if evidence
     * outlives the dispatch that produced it, the second if the generation is left open for an
     * unrelated activation to mark into.
     */
    @Test
    fun theObserverClosesItsGenerationWhenTheDispatchEnds() = runComposeUiTest {
        lateinit var claims: AutocaptureClaims
        setContent {
            PlatformAutocaptureTestHost {
                AutographProvider(NoopTracker(), autocapture = Autocapture()) {
                    claims = LocalAutocaptureClaims.current!!
                    Box(Modifier.testTag("tracked").size(40.dp).trackClick("Item Clicked") {})
                }
            }
        }
        waitForIdle()

        onNodeWithTag("tracked").performTouchInput { down(center); up() }
        waitForIdle()

        assertFalse(
            claims.instrumentedClickExecutedThisGeneration(),
            "the mark must not outlive the dispatch that produced it",
        )
        claims.markInstrumentedClickExecuted()
        assertFalse(
            claims.instrumentedClickExecutedThisGeneration(),
            "the generation must be closed once the dispatch ends, not merely emptied",
        )
    }

    /**
     * [trackImpression] neither registers bounds nor marks an execution.
     *
     * It reports a visibility event and never a click, so there is nothing for autocapture to
     * double-report and nothing to suppress. It used to register an instrumented claim, and on iOS
     * geometry could not tell that claim apart from the clickable enclosing it: a coincident
     * impression element silently dropped its host's real tap (#158).
     */
    @Test
    fun trackImpressionRegistersNothing() = runComposeUiTest {
        var claims: AutocaptureClaims? = null
        setContent {
            PlatformAutocaptureTestHost {
                AutographProvider(NoopTracker(), autocapture = Autocapture()) {
                    claims = LocalAutocaptureClaims.current
                    Box(Modifier.testTag("tracked").size(10.dp).trackImpression("Card Viewed"))
                }
            }
        }
        waitForIdle()
        val live = claims
        assertTrue(live != null)
        live.openTapGeneration()
        waitForIdle()

        assertTrue(live.ignored.isEmpty(), "trackImpression must register no ignored bounds (#158)")
        assertFalse(live.instrumentedClickExecutedThisGeneration(), "trackImpression must not mark an execution (#158)")
    }

    /**
     * Asserts [registerIgnoredBounds] stores the element's actual `boundsInWindow()`.
     * **Known harness limitation** (confirmed empirically): `runComposeUiTest`'s root composition IS
     * its own window, so `boundsInRoot()` and `boundsInWindow()` are numerically identical here even
     * with this test's padding offset — this assertion alone can't discriminate the two coordinate
     * spaces, and would pass unchanged if [registerIgnoredBounds] reverted to `boundsInRoot()`.
     * Real regression protection for that would need an on-device/instrumented harness where the
     * composition root is offset from the platform window (safe-area insets, nested embedding) —
     * same class of limitation as this file's other iOS on-device-only findings. Kept as coverage
     * that the stored bounds are real, positioned geometry (not a stale/zero rect), not as a
     * discriminating regression guard.
     */
    @Test
    fun registerIgnoredBoundsStoresTheElementsActualBoundsInWindow() = runComposeUiTest {
        var claims: AutocaptureClaims? = null
        var actualBoundsInWindow: Rect? = null
        setContent {
            PlatformAutocaptureTestHost {
                AutographProvider(NoopTracker(), autocapture = Autocapture()) {
                    claims = LocalAutocaptureClaims.current
                    Box(Modifier.padding(start = 40.dp, top = 60.dp)) {
                        Box(
                            Modifier.testTag("ignored")
                                .size(10.dp)
                                .onGloballyPositioned { actualBoundsInWindow = it.boundsInWindow() }
                                .autographIgnore(),
                        )
                    }
                }
            }
        }
        waitForIdle()

        assertEquals(actualBoundsInWindow, claims?.ignored?.values?.singleOrNull()?.bounds)
    }

    /**
     * A still-composed element that moves/resizes must overwrite its existing entry, not accumulate a
     * second one — [registerIgnoredBounds] keys by a stable per-call-site identity specifically so
     * relayout re-puts under the same key.
     */
    @Test
    fun registerIgnoredBoundsOverwritesOnRepositionRatherThanAccumulating() = runComposeUiTest {
        var offset by mutableStateOf(0.dp)
        var claims: AutocaptureClaims? = null
        setContent {
            PlatformAutocaptureTestHost {
                AutographProvider(NoopTracker(), autocapture = Autocapture()) {
                    claims = LocalAutocaptureClaims.current
                    Box(Modifier.padding(start = offset)) {
                        Box(Modifier.testTag("ignored").size(10.dp).autographIgnore())
                    }
                }
            }
        }
        waitForIdle()
        val boundsBeforeMove = claims?.ignored?.values?.singleOrNull()?.bounds
        assertTrue(boundsBeforeMove != null, "expected exactly one ignored entry before moving")

        offset = 40.dp
        waitForIdle()

        assertEquals(1, claims?.ignored?.size, "expected the entry to be overwritten in place, not accumulated")
        val boundsAfterMove = claims?.ignored?.values?.singleOrNull()?.bounds
        assertTrue(boundsAfterMove != boundsBeforeMove, "expected the stored bounds to reflect the new position")
    }

    @Test
    fun registerIgnoredBoundsStoresTheWholeSubtreeBesideItsVisiblePart() = runComposeUiTest {
        var claims: AutocaptureClaims? = null
        setContent {
            PlatformAutocaptureTestHost {
                AutographProvider(NoopTracker(), autocapture = Autocapture()) {
                    claims = LocalAutocaptureClaims.current
                    Box(Modifier.size(20.dp).clipToBounds()) {
                        Box(Modifier.offset(y = 15.dp).size(20.dp).autographIgnore())
                    }
                }
            }
        }
        waitForIdle()

        val region = claims?.ignored?.values?.singleOrNull() ?: error("expected one ignored entry")
        assertEquals(region.fullBounds.height / 4, region.bounds.height, 1f)
        assertEquals(region.fullBounds.top, region.bounds.top)
    }

    /** The touch target is grown before the scale is drawn, so its size in the window is scaled as well. */
    @Test
    fun registerIgnoredBoundsStoresTheMinimumTouchTargetAtTheScaleItIsDrawnAt() = runComposeUiTest {
        var claims: AutocaptureClaims? = null
        var minimum = 0f
        setContent {
            PlatformAutocaptureTestHost {
                AutographProvider(NoopTracker(), autocapture = Autocapture()) {
                    claims = LocalAutocaptureClaims.current
                    minimum = with(LocalDensity.current) {
                        LocalViewConfiguration.current.minimumTouchTargetSize.height.toPx()
                    }
                    Box(Modifier.scale(scaleX = 0.5f, scaleY = 2f).size(10.dp).autographIgnore())
                }
            }
        }
        waitForIdle()

        val stored = claims?.ignored?.values?.singleOrNull()?.minimumTouchTarget
        assertTrue(minimum > 0f, "expected this platform to have a minimum touch target")
        assertEquals(minimum * 0.5f, stored?.width ?: 0f, 0.01f)
        assertEquals(minimum * 2f, stored?.height ?: 0f, 0.01f)
    }
}

private fun release(id: Long, at: Long) = PointerInputChange(
    id = PointerId(id),
    uptimeMillis = at,
    position = Offset(5f, 5f),
    pressed = false,
    previousUptimeMillis = at - 10,
    previousPosition = Offset(5f, 5f),
    previousPressed = true,
    isInitiallyConsumed = true,
)
