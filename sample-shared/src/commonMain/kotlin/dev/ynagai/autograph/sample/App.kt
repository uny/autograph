package dev.ynagai.autograph.sample

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.ynagai.autograph.compose.Autocapture
import dev.ynagai.autograph.compose.AutographProvider
import dev.ynagai.autograph.compose.AutographScope
import dev.ynagai.autograph.compose.TrackedScreen
import dev.ynagai.autograph.compose.autographAutocaptureRoot
import dev.ynagai.autograph.compose.autographIgnore
import dev.ynagai.autograph.compose.trackClick
import dev.ynagai.autograph.compose.trackImpression

/**
 * Runs every README Quick Start / Autocapture snippet for real, against a [LoggingTracker] that
 * prints each event (`Log.d` on Android — see [sampleLog]). Check the platform log to see events
 * as you tap.
 */
@Composable
public fun App() {
    var lastTarget by remember { mutableStateOf(noEventYet) }
    var lastProps by remember { mutableStateOf(noEventYet) }
    var screenLog by remember { mutableStateOf(noEventYet) }
    var trackLog by remember { mutableStateOf(noEventYet) }
    val tracker = remember {
        LoggingTracker(
            onTrack = { name, props, target ->
                lastTarget = targetOrNoTarget(target)
                // The whole properties object, so a UI test can observe the screen/section/scope an
                // autocaptured tap was attributed with — not just its target.
                lastProps = props.toString()
                trackLog = appendTrackLog(trackLog, name, target)
            },
            onScreen = { name, props ->
                screenLog = appendScreenLog(screenLog, name, props.reservedOrNone("previous_screen"))
            },
        )
    }
    MaterialTheme {
        Surface(modifier = Modifier.fillMaxSize()) {
            // autocapture = Autocapture() reports every tap without instrumenting each
            // element — see the README's "Autocapture" section.
            AutographProvider(tracker = tracker, autocapture = Autocapture()) {
                // AutographScope attaches a property to every event fired inside — see the README's
                // "Scoped context" section. Everything below carries article_id: the explicitly
                // tracked events lexically, and autocaptured taps via the ambient scope stack this
                // mirrors into. One scope is mounted at a time here, which is the shape that
                // attributes exactly (see the README on why per-list-row scopes do not).
                AutographScope("article_id" to "42") {
                    // TrackedScreen fires a `Screen Viewed` and mirrors screen+section into that same
                    // ambient stack, so every autocaptured tap below also carries screen=Sample and
                    // section=Main. The section is screen-wide (a tab/variant label), not a region.
                    TrackedScreen("Sample", section = "Main") {
                        DemoScreen(lastTarget, lastProps, screenLog, trackLog)
                    }
                }
            }
        }
    }
}

/**
 * A Dialog composes into a root of its own, outside the observer `AutographProvider` installs, so its
 * taps are reported only under `Modifier.autographAutocaptureRoot()` (#210). One button inside the
 * modifier, one outside it (the control: tapped, and reported by nobody), and a close button inside
 * it, so the ordered track log shows both what was and what was not reported.
 */
@Composable
private fun DialogOpener() {
    var open by remember { mutableStateOf(false) }
    Button(onClick = { open = true }, modifier = Modifier.testTag("open_dialog").height(56.dp)) { Text("Dialog") }
    if (open) {
        Dialog(onDismissRequest = { open = false }) {
            Column(
                Modifier.background(MaterialTheme.colorScheme.surface).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(onClick = {}, modifier = Modifier.testTag("dialog_unobserved")) { Text("Outside the modifier") }
                Column(Modifier.autographAutocaptureRoot(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = {}, modifier = Modifier.testTag("dialog_observed")) { Text("Inside the modifier") }
                    Button(onClick = { open = false }, modifier = Modifier.testTag("dialog_close")) { Text("Close") }
                }
            }
        }
    }
}

@Composable
private fun DemoScreen(lastTarget: String, lastProps: String, screenLog: String, trackLog: String) {
    Column(
        // systemBarsPadding, not the host relying on `.ignoresSafeArea()`: on iOS this is also
        // what exercises ElementResolver.ios.kt's real-world case, a Compose root that doesn't
        // fill its window — see the resolver's own kdoc for why that used to misattribute taps.
        modifier = Modifier.fillMaxSize().systemBarsPadding().padding(16.dp),
        // 12.dp, not 16: every fixture below has to stay hittable by `XCUIElement.tap()`, and this
        // Column does not scroll, so the screen's height is the budget for adding one. The four
        // observation labels at the bottom are already past it and are only ever read, never tapped.
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Autograph sample", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Every element below is captured automatically by AutocaptureConfig — no " +
                "Modifier.trackClick needed. Watch the platform log as you tap.",
            style = MaterialTheme.typography.bodyMedium,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            // Autocapture, identified by testTag alone.
            Button(onClick = {}, modifier = Modifier.testTag("plain_button")) {
                Text("Autocaptured (testTag = plain_button)")
            }
            // Modifier.autographIgnore (see ignored_button below) on an element below the 48dp minimum touch
            // target, which Compose grows past the element's bounds. A tap in the grown part reaches it and
            // must not be captured either. Up here because the bottom of the screen has no room to grow into.
            Box(
                modifier = Modifier
                    .testTag("ignored_small")
                    .size(20.dp)
                    .background(Color.Gray)
                    .autographIgnore()
                    .clickable {},
            )
        }

        // A clickable nested inside another clickable: autocapture must attribute a tap to
        // whichever one was actually tapped, not always the outer ancestor.
        Box(
            modifier = Modifier
                .testTag("outer_container")
                .fillMaxWidth()
                .height(96.dp)
                .background(MaterialTheme.colorScheme.secondaryContainer)
                .clickable {},
        ) {
            Box(
                modifier = Modifier
                    .testTag("inner_button")
                    .padding(20.dp)
                    .size(56.dp)
                    .background(MaterialTheme.colorScheme.primary)
                    .clickable {},
            )
        }

        // Modifier.trackImpression fires once, the first time this becomes visible.
        Card(modifier = Modifier.trackImpression("Recipe Viewed", target = "recipe_card")) {
            Text("Recipe card (Modifier.trackImpression)", modifier = Modifier.padding(16.dp))
        }

        // Modifier.trackClick is explicit instrumentation — autocapture never double-reports it.
        // A plain clickable Box, not a Button: Button applies its own internal onClick-driven
        // clickable, and stacking a second .trackClick()-owned clickable via `modifier` on top of
        // it means only one of the two ever sees the tap — the outer (trackClick's) one silently
        // never fires. Mirrors the README's own `Text("Save", Modifier.trackClick(...) { save() })`
        // snippet.
        Box(
            modifier = Modifier
                .testTag("explicit_tracked_button")
                .fillMaxWidth()
                .height(56.dp)
                .background(MaterialTheme.colorScheme.primary)
                .trackClick("Recipe Saved", target = "explicit_tracked_button") {},
        ) {
            Text(
                "Explicitly tracked (Modifier.trackClick)",
                color = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.padding(16.dp),
            )
        }

        // The next two fixtures share a Column with NO arrangement spacing, and that is the point of
        // nesting them rather than letting the 12.dp above separate them. Nothing is added to the
        // screen's height budget by it — the gap between them is simply removed.
        Column {
            // The same explicit instrumentation on an element SHORTER than the minimum touch target.
            // Deliberately a plain Text at its natural height: Compose expands such an element's
            // touch target — and the accessibility frame it publishes — to the minimum, so this is
            // the shape that regressed in #151 while the 56.dp box above kept passing. It is also
            // the shape the README's own quick start uses.
            //
            // Butted against the clickable below, it is #179's shape too, and that is why it is here
            // rather than up in the spaced Column. Given room, Compose applies the minimum at
            // *layout* time and the element is already 48dp, publishing a frame identical to its own
            // bounds — which is exactly why nothing on this screen caught #179. Denied the room,
            // Compose clamps the expansion to one side instead (measured: 36px of growth upward,
            // none downward, the bottom edge exactly the neighbour's top). No rectangle derived from
            // the element could equal that, which is what retired the geometric veto entirely.
            Text(
                "Explicitly tracked, small (Modifier.trackClick)",
                modifier = Modifier
                    .testTag("explicit_tracked_small")
                    .trackClick("Recipe Saved", target = "explicit_tracked_small") {},
            )

            // A trackImpression element that is not clickable itself, inside a clickable that IS. The
            // outer is deliberately NOT instrumented: autocapture owns its taps and must keep
            // reporting them. iOS cannot read the marker off the ancestry and used to consult a
            // registered rect instead, which the inner element's own frame was indistinguishable
            // from — so the outer's real tap silently vanished (#153, #158). trackImpression now
            // registers nothing at all.
            //
            // The inner fillMaxSize()es deliberately: coincident bounds are the shape that failed
            // whichever way the old rect match was qualified, so it is the stronger fixture of the
            // two geometries — a centred sub-minimum inner (#153's own) only failed against
            // pre-#155 code.
            //
            // It doubles as the neighbour that clamps the element above. A clickable one, which
            // matters: a neighbour that reserves no touch target of its own leaves the expansion
            // room and the clamp never happens.
            Box(
                modifier = Modifier
                    .testTag("impression_inner_host")
                    .fillMaxWidth()
                    .height(48.dp)
                    .background(MaterialTheme.colorScheme.tertiaryContainer)
                    .clickable {},
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "Impression filling a plain 48dp clickable",
                    modifier = Modifier
                        .fillMaxSize()
                        .trackImpression("Recipe Viewed", target = "impression_inner"),
                )
            }
        }

        // An instrumented element at the TOP of a taller uninstrumented clickable, leaving a strip of
        // the host exposed below it. The host owns that strip's taps and autocapture must report
        // them; the inner owns its own and must not be reported twice.
        //
        // This is the fixture that decides the whole mechanism. Measured on device, the two publish
        // frames of the SAME size that BOTH contain the inner's bounds — host (16, 256, 370x48),
        // inner (16, 244, 370x48) — differing only in where Compose's clamp landed. Every rule over
        // those rectangles picked one of two failures: leave the inner double-reported (#179), or
        // match the host's frame too and drop the host's own tap with no event at all (#180, measured
        // by tapping this strip). Execution separates them with nothing left to judge — a tap on the
        // strip runs no trackClick, a tap on the inner runs one.
        //
        // Both fill their width on purpose: that is what makes the horizontal axis identical and
        // defeats any per-axis refinement. `fillMaxWidth` inside `fillMaxWidth` is the ordinary case
        // on mobile, not a contrived one.
        Box(
            modifier = Modifier
                .testTag("clamped_inner_host")
                .fillMaxWidth()
                .height(48.dp)
                .background(MaterialTheme.colorScheme.secondaryContainer)
                .clickable {},
            contentAlignment = Alignment.TopStart,
        ) {
            Text(
                "trackClick at the top of a plain 48dp clickable",
                modifier = Modifier
                    .testTag("clamped_inner")
                    .fillMaxWidth()
                    .trackClick("Recipe Saved", target = "clamped_inner") {},
            )
        }

        // The same explicit instrumentation as explicit_tracked_small, under a scale transform.
        // Compose qualifies the touch target on the MEASURED size and then draws the result through
        // the transform, so the published accessibility frame is neither the drawn rect nor the
        // drawn rect expanded to the plain minimum. That is what made the element report twice
        // under the geometric veto, until the registered rect carried the draw scale too (#159) —
        // a reconciliation #179 deleted along with the rest of the geometry.
        //
        // Kept because the fixture outlived its explanation: execution-based suppression should be
        // indifferent to any transform, and this is the only fixture that says so. It is now a
        // guard against a future veto quietly reacquiring a geometric dependency, not a test of
        // scale recovery.
        Text(
            "Scaled trackClick",
            modifier = Modifier
                .testTag("scaled_tracked_small")
                .scale(0.5f)
                .trackClick("Recipe Saved", target = "scaled_tracked_small") {},
        )

        // Shares a row with the dialog opener below: the Column does not scroll, so a new fixture
        // costs height only if it takes a row of its own.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Modifier.autographIgnore excludes a subtree from autocapture entirely.
            Box(
                modifier = Modifier
                    .testTag("ignored_button")
                    .weight(1f)
                    .height(56.dp)
                    .background(Color.Gray)
                    .autographIgnore()
                    .clickable {},
            ) {
                Text(
                    "Not captured (autographIgnore)",
                    color = Color.White,
                    modifier = Modifier.padding(16.dp),
                )
            }
            DialogOpener()
        }

        // A disabled clickable swallows the tap and fires nothing, so autocapture reports nothing —
        // not a click that never happened. It still takes the hit rather than falling through to
        // whatever is underneath, which never received the tap either. See #128 (Android) and #134
        // (iOS, where this depends on Compose Multiplatform bridging the element as
        // `UIAccessibilityTraitNotEnabled`, something only an on-device test can establish).
        Box(
            modifier = Modifier
                .testTag("disabled_button")
                .fillMaxWidth()
                .height(56.dp)
                .background(Color.LightGray)
                .clickable(enabled = false) {},
        ) {
            Text(
                "Not captured (clickable(enabled = false))",
                modifier = Modifier.padding(16.dp),
            )
        }

        // Read by sample-iosUITests, which can't inspect Kotlin state directly — see LoggingTracker.
        // target: which element a tap resolved to. props: the full properties (screen/section/scope)
        // it was attributed with. screen views: the ordered log of Screen Viewed events.
        Text("Last event target: $lastTarget", modifier = Modifier.testTag("last_event_label"))
        Text("Last event props: $lastProps", modifier = Modifier.testTag("last_event_props_label"))
        Text("Screen views: $screenLog", modifier = Modifier.testTag("screen_view_log_label"))
        // The ordered `name:target` log — the only channel that distinguishes one explicit
        // event from an explicit event plus an autocaptured duplicate of it (#151).
        Text("Tracks: $trackLog", modifier = Modifier.testTag("track_log_label"))
    }
}
