package dev.ynagai.autograph.sample.android

import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.ynagai.autograph.Tracker
import dev.ynagai.autograph.compose.Autocapture
import dev.ynagai.autograph.compose.AutographProvider
import dev.ynagai.autograph.context.ScopeStack
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/** What the one element below carries; written by each test before the Activity is built. */
object IdentifierFixture {
    lateinit var tracker: Tracker
    var element: Modifier = Modifier
    var clicks = 0
}

/** One full-screen button that has both a role and an accessibility label, plus whatever the test adds. */
class OneButtonActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AutographProvider(IdentifierFixture.tracker, Autocapture(), ScopeStack()) {
                Box(
                    IdentifierFixture.element
                        .fillMaxSize()
                        .semantics { contentDescription = "Remove milk" }
                        .clickable(role = Role.Button) { IdentifierFixture.clicks++ },
                )
            }
        }
    }
}

/**
 * `testTag` is the only thing Compose autocapture names a tap by (#301), through the real
 * `AutographProvider` and Android's own touch dispatch. `autograph-compose`'s `AutocaptureIdentifierUiTest`
 * covers the same rule on the shared hit test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class ComposeTapIdentifierTest {

    @Test
    fun aTapOnATaggedElementIsReportedUnderItsTag() = assertEquals(listOf("remove"), targetsOfATapOn(Modifier.testTag("remove")))

    @Test
    fun aTapOnAnUntaggedElementIsNotReported() = assertEquals(emptyList<String?>(), targetsOfATapOn(Modifier))

    @Test
    fun aTapOnAnElementWithABlankTagIsNotReported() {
        assertEquals(emptyList<String?>(), targetsOfATapOn(Modifier.testTag("")))
        assertEquals(emptyList<String?>(), targetsOfATapOn(Modifier.testTag("  ")))
    }

    private fun targetsOfATapOn(element: Modifier): List<String?> {
        val targets = mutableListOf<String?>()
        IdentifierFixture.tracker = object : Tracker {
            override fun track(name: String, properties: Map<String, JsonElement>, target: String?) {
                targets += target
            }
            override fun screen(name: String, properties: Map<String, JsonElement>) = Unit
            override fun identify(userId: String, traits: Map<String, JsonElement>) = Unit
        }
        IdentifierFixture.element = element
        IdentifierFixture.clicks = 0
        val activity = Robolectric.buildActivity(OneButtonActivity::class.java).setup().get()
        idle()

        val view = checkNotNull(findComposeView(activity.window.decorView))
        val downTime = SystemClock.uptimeMillis()
        view.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 5f, 5f, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime + 10, MotionEvent.ACTION_UP, 5f, 5f, 0))
        idle()
        assertEquals("precondition: the tap runs the element's onClick", 1, IdentifierFixture.clicks)
        return targets
    }

    private fun findComposeView(view: View): View? {
        if (view is AbstractComposeView) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) findComposeView(view.getChildAt(i))?.let { return it }
        return null
    }

    private fun idle() = Shadows.shadowOf(RuntimeEnvironment.getApplication().mainLooper).idle()
}
