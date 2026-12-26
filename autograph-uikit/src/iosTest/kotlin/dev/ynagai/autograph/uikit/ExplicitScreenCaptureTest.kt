package dev.ynagai.autograph.uikit

import dev.ynagai.autograph.RESERVED_METADATA_KEY
import dev.ynagai.autograph.Tracker
import dev.ynagai.autograph.context.ScopeStack
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/**
 * Covers [AutographScreenCapture.entering] and what [AutographScreenView] does after it: which screens are
 * recorded, in which visit, and which one names the events in between (#358).
 */
class ExplicitScreenCaptureTest {

    private class RecordingScreenTracker(private val fails: Boolean = false) : Tracker {
        val screens = mutableListOf<Pair<String, String?>>()
        val metadata = mutableListOf<String?>()
        override fun track(name: String, properties: Map<String, JsonElement>, target: String?) = Unit
        override fun screen(name: String, properties: Map<String, JsonElement>) {
            screens += name to properties["previous_screen"]?.jsonPrimitive?.content
            metadata += (properties[RESERVED_METADATA_KEY] as? JsonPrimitive)?.content
            if (fails) error("tracker")
        }
        override fun identify(userId: String, traits: Map<String, JsonElement>) = Unit
    }

    private val tracker = RecordingScreenTracker()
    private val stack = ScopeStack()
    private val capture = AutographScreenCapture(tracker, stack)

    @Test
    fun aScreenIsRecordedWhenItIsViewedInTheVisitItEnteredWith() {
        val home = capture.entering("Home")
        assertEquals("Home", stack.current().screen)
        val visit = assertNotNull(stack.current().screenViewId)
        assertTrue(tracker.screens.isEmpty())

        home.setViewed(true)
        home.setViewed(true)

        assertEquals(listOf<Pair<String, String?>>("Home" to null), tracker.screens)
        assertEquals("""{"screen_view_id":"$visit"}""", tracker.metadata.single())
        assertEquals(visit, stack.current().screenViewId)
    }

    @Test
    fun aScreenThatLeavesUnseenIsNeverRecordedNorNamedAsPrevious() {
        capture.entering("Home").setViewed(true)
        capture.entering("Peek").disappeared()
        capture.entering("Detail").setViewed(true)

        assertEquals(listOf("Home" to null, "Detail" to "Home"), tracker.screens)
    }

    @Test
    fun aMountedButUnseenScreenDoesNotNameTheOneOnDisplay() {
        // SwiftUI can push the covered screens' frames after the one on display.
        val detail = capture.entering("Detail")
        val home = capture.entering("Home")
        detail.setViewed(true)
        assertEquals("Detail", stack.current().screen)

        // Renaming it changes neither what is recorded nor what names the taps.
        home.renamed("Renamed")
        assertEquals("Detail", stack.current().screen)

        detail.setViewed(false)
        detail.disappeared()
        home.setViewed(true)
        assertEquals("Renamed", stack.current().screen)
        assertEquals(listOf("Detail" to null, "Renamed" to "Detail"), tracker.screens)
    }

    @Test
    fun comingBackIntoViewIsANewVisit() {
        val home = capture.entering("Home")
        home.setViewed(true)
        val first = stack.current().screenViewId
        home.setViewed(false)
        assertNull(stack.current().screenViewId)
        home.setViewed(true)

        assertNotEquals(first, assertNotNull(stack.current().screenViewId))
        assertEquals(2, tracker.screens.size)
    }

    @Test
    fun aScreenNoLongerOnDisplayDoesNotNameTheTapsWhicheverSignalComesFirst() {
        val home = capture.entering("Home")
        home.setViewed(true)
        val detail = capture.entering("Detail")
        detail.setViewed(true)
        home.setViewed(false)

        home.setViewed(true)
        detail.setViewed(false)

        assertEquals("Home", stack.current().screen)
        assertNotNull(stack.current().screenViewId)
    }

    @Test
    fun aRenamedScreenIsRecordedInPlaceBeneathTheSheetOverIt() {
        val home = capture.entering("Home")
        home.setViewed(true)
        capture.entering("Sheet").setViewed(true)

        home.renamed("Renamed")
        home.renamed("Renamed")

        assertEquals(listOf("Home" to null, "Sheet" to "Home", "Renamed" to "Sheet"), tracker.screens)
        assertEquals("Sheet", stack.current().screen)
    }

    @Test
    fun aScreenThatNamesItselfInsideTheOneOnDisplayKeepsNamingTheTaps() {
        val host = capture.entering("Host")
        stack.push(screen = "ComposeDetail")
        host.setViewed(true)

        assertEquals("ComposeDetail", stack.current().screen)
    }

    @Test
    fun appearedIsAlreadyViewed() {
        val home = capture.appeared("Home")
        home.setViewed(true)
        val detail = capture.entering("Detail")
        detail.setViewed(true)
        assertEquals(listOf("Home" to null, "Detail" to "Home"), tracker.screens)

        // Not switched off as an unseen screen would be.
        detail.disappeared()
        assertEquals("Home", stack.current().screen)
    }

    @Test
    fun afterDisappearedNothingIsReported() {
        val home = capture.entering("Home")
        home.disappeared()
        home.setViewed(true)
        home.renamed("Renamed")
        home.disappeared()

        assertTrue(tracker.screens.isEmpty())
        assertNull(stack.current().screen)
    }

    @Test
    fun aFailingTrackerReachesNoCaller() {
        val stack = ScopeStack()
        val home = AutographScreenCapture(RecordingScreenTracker(fails = true), stack).entering("Home")
        home.setViewed(true)
        home.renamed("Renamed")
        assertEquals("Renamed", stack.current().screen)
        home.disappeared()
        assertNull(stack.current().screen)
    }
}
