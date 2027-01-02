@file:OptIn(AutographInternalApi::class)

package dev.ynagai.autograph.android

import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.widget.Button
import androidx.fragment.app.FragmentActivity
import dev.ynagai.autograph.AutographInternalApi
import dev.ynagai.autograph.RESERVED_METADATA_KEY
import dev.ynagai.autograph.Tracker
import dev.ynagai.autograph.context.ScopeStack
import dev.ynagai.autograph.context.autographScopeOwner
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/** The Activity already on display when the screen capture is installed. */
class FirstActivity : OwnHostActivity()

/** The one resumed beside it, which declares a scope of its own. */
class SecondActivity : OwnHostActivity()

/**
 * A tap in an Activity the screen capture has not seen yet, because it was installed after that
 * Activity resumed, while a second Activity is resumed beside it (#332). Asserted on tap payloads, as
 * in [AndroidTapOriginTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LateScreenCaptureTapTest {

    private val taps = mutableListOf<Map<String, JsonElement>>()
    private val tracker = object : Tracker {
        override fun track(name: String, properties: Map<String, JsonElement>, target: String?) {
            taps += properties
        }
        override fun screen(name: String, properties: Map<String, JsonElement>) = Unit
        override fun identify(userId: String, traits: Map<String, JsonElement>) = Unit
    }
    private val scopeStack = ScopeStack()
    private val screenCaptures = mutableListOf<AutographNativeScreenCapture>()
    private val tapCapture = installAutographNativeTapCapture(RuntimeEnvironment.getApplication(), tracker, scopeStack)

    @After
    fun tearDown() {
        screenCaptures.forEach { it.uninstall() }
        tapCapture.uninstall()
        warnedATapResolvedToNothing = false
    }

    @Test
    fun aTapInAnActivityTheCaptureHasNotSeenDoesNotCarryTheOneResumedBesideIt() {
        val first = start(FirstActivity::class.java)
        installScreenCapture()
        assertCarries(tapIn(first), screen = null, variant = null)

        val second = startSecond()
        assertCarries(tapIn(first), screen = null, variant = null)
        assertCarries(tapIn(second), screen = "SecondActivity", variant = "b")

        second.pause()
        assertCarries(tapIn(first), screen = null, variant = null)

        // Its next resume is where the capture picks it up, beside the other one or not.
        second.resume()
        first.pause().resume()
        drainMainLooper()
        assertCarries(tapIn(first), screen = "FirstActivity", variant = null)
    }

    @Test
    fun aTapInAnActivityTheCaptureSawFromTheStartCarriesItsOwnScreen() {
        installScreenCapture()
        val first = start(FirstActivity::class.java)
        val second = startSecond()

        assertCarries(tapIn(first), screen = "FirstActivity", variant = null)
        assertCarries(tapIn(second), screen = "SecondActivity", variant = "b")
    }

    @Test
    fun whatTheAppPushedByHandStillReachesATapInAnActivityTheCaptureHasNotSeen() {
        // Under no surface, so it is nobody's to withhold; only another surface's context is.
        val first = start(FirstActivity::class.java)
        scopeStack.push(screen = "Manual", section = "top")
        val scope = scopeStack.push(scope = mapOf("experiment" to JsonPrimitive("x")))
        installScreenCapture()
        val second = start(SecondActivity::class.java)

        val tap = tapIn(first)
        assertEquals("Manual", tap.string("screen"))
        assertEquals("top", tap.string("section"))
        assertEquals("x", tap.string("experiment"))

        scopeStack.remove(scope)
        second.get().autographScope(scopeStack, mapOf("variant" to "b"))
        assertNull(tapIn(first)["variant"])
    }

    @Test
    fun oneOfTwoCapturesOnTheStackHavingSeenTheActivityIsEnough() {
        installScreenCapture()
        val first = start(FirstActivity::class.java)
        installScreenCapture()
        // Without the claim, so the tap asks the captures (see the test below).
        first.get().window.decorView.autographScopeOwner = null

        assertCarries(tapIn(first), screen = "FirstActivity", variant = null)
    }

    @Test
    fun anActivityTheCaptureHasSeenButNotClaimedStillCarriesItsOwnScreen() {
        // An Activity that sets its content after its first resume can have no decor to claim at that
        // resume. Robolectric creates the decor earlier than a device does, so the claim is taken off
        // by hand. The capture knows the Activity, so what its taps carry must not change.
        installScreenCapture()
        val second = startSecond()
        second.get().window.decorView.autographScopeOwner = null

        assertCarries(tapIn(second), screen = "SecondActivity", variant = "b")
    }

    @Test
    fun aCaptureOnAnotherStackLeavesTheAmbientAnswer() {
        val first = start(FirstActivity::class.java)
        installScreenCapture(ScopeStack())
        // A surface's frame, which only the ambient answer includes.
        scopeStack.pushSurface(screen = "Ambient")

        assertEquals("Ambient", tapIn(first).string("screen"))
    }

    @Test
    fun anUninstalledCaptureLeavesTheAmbientAnswer() {
        val first = start(FirstActivity::class.java)
        installScreenCapture().uninstall()
        scopeStack.pushSurface(screen = "Ambient")

        assertEquals("Ambient", tapIn(first).string("screen"))
    }

    // --- helpers ----------------------------------------------------------------------------------

    private fun installScreenCapture(stack: ScopeStack = scopeStack): AutographNativeScreenCapture =
        installAutographNativeScreenCapture(
            application = RuntimeEnvironment.getApplication(),
            tracker = tracker,
            scopeStack = stack,
            activityScreenName = { it.javaClass.simpleName },
        ).also { screenCaptures += it }

    private fun <A : FragmentActivity> start(activityClass: Class<A>): ActivityController<A> =
        Robolectric.buildActivity(activityClass).setup().also { drainMainLooper() }

    private fun startSecond(): ActivityController<SecondActivity> = start(SecondActivity::class.java).also {
        it.get().autographScope(scopeStack, mapOf("variant" to "b"))
    }

    private fun drainMainLooper() = shadowOf(Looper.getMainLooper()).idle()

    /** The visit id goes with the screen: both are the surface's own, or neither is there. */
    private fun assertCarries(tap: Map<String, JsonElement>, screen: String?, variant: String?) {
        assertEquals(screen, tap.string("screen"))
        assertEquals(variant, tap.string("variant"))
        if (screen == null) assertNull(tap.visitId()) else assertNotNull(tap.visitId())
    }

    private fun tapIn(controller: ActivityController<out OwnHostActivity>): Map<String, JsonElement> =
        tap(controller.get(), controller.get().ownButton)

    private var gestures = 0

    private fun tap(activity: FragmentActivity, button: Button): Map<String, JsonElement> {
        taps.clear()
        button.isPressed = true
        val downTime = SystemClock.uptimeMillis() + 1000L * ++gestures
        activity.window.callback!!.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_UP, 1f, 1f, 0))
        button.isPressed = false
        return taps.single()
    }
}

private fun Map<String, JsonElement>.string(key: String): String? = this[key]?.jsonPrimitive?.content

/** The visit id (#242) these properties carry under the reserved key, if any. */
private fun Map<String, JsonElement>.visitId(): String? =
    this[RESERVED_METADATA_KEY]?.let { raw -> Json.parseToJsonElement(raw.jsonPrimitive.content).jsonObject["screen_view_id"]?.jsonPrimitive?.content }
