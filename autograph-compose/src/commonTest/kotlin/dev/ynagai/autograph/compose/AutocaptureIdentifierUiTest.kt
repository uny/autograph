package dev.ynagai.autograph.compose

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * What a tap is named after (#301), through [resolveTapAt] on a live composition: the tapped element's
 * own `testTag`, and nothing else. An element without one is not reported, as on iOS.
 */
@OptIn(ExperimentalTestApi::class)
class AutocaptureIdentifierUiTest {

    /**
     * Taps the middle of a clickable built from [element], inside a parent the test can find whatever
     * the clickable carries, and returns the target autocapture resolves for that tap.
     */
    private fun ComposeUiTest.targetOfTapOn(element: Modifier, parent: Modifier = Modifier, role: Role? = Role.Button): String? {
        var fired = false
        setContent {
            Box(Modifier.testTag("bounds").size(100.dp)) {
                Box(parent) {
                    Box(element.size(100.dp).clickable(role = role) { fired = true })
                }
            }
        }
        waitForIdle()
        val centre = onNodeWithTag("bounds", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.center
        onRoot().performTouchInput { down(centre); up() }
        waitForIdle()
        assertEquals(true, fired, "precondition: Compose fires this element's onClick")
        return onRoot(useUnmergedTree = true).fetchSemanticsNode().resolveTapAt(centre)?.identifier
    }

    @Test
    fun aTaggedElementIsNamedByItsTestTag() = runComposeUiTest {
        assertEquals(
            "share_button",
            targetOfTapOn(Modifier.testTag("share_button").semantics { contentDescription = "Share" }),
        )
    }

    @Test
    fun anUntaggedElementIsNotNamedByItsRole() = runComposeUiTest {
        assertNull(targetOfTapOn(Modifier))
    }

    @Test
    fun anUntaggedElementIsNotNamedByItsContentDescription() = runComposeUiTest {
        // No role, so the label is the only thing left to name it by.
        assertNull(targetOfTapOn(Modifier.semantics { contentDescription = "Remove milk" }, role = null))
    }

    @Test
    fun anEmptyTestTagCountsAsNone() = runComposeUiTest {
        assertNull(targetOfTapOn(Modifier.testTag("").semantics { contentDescription = "Share" }))
    }

    @Test
    fun aWhitespaceTestTagCountsAsNone() = runComposeUiTest {
        assertNull(targetOfTapOn(Modifier.testTag("   ").semantics { contentDescription = "Share" }))
    }

    /** The tap reached the untagged child, so naming the row would report an element that did not fire. */
    @Test
    fun anUntaggedElementInsideATaggedClickableIsNotReportedAsThatClickable() = runComposeUiTest {
        assertNull(targetOfTapOn(Modifier, parent = Modifier.testTag("row").clickable {}))
    }
}
