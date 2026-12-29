package dev.ynagai.autograph.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.LayoutDirection

/**
 * What iOS autocapture consults instead of the semantics tree: the bounds of [autographIgnore]
 * subtrees, and whether a [trackClick] handler ran during the pointer dispatch being resolved.
 *
 * Android's [ElementResolver] needs neither — it hit-tests the semantics tree directly and reads
 * [AutographIgnoredKey]/[AutographInstrumentedKey] straight off the tapped node's ancestry. iOS has no
 * way to read a custom semantics key back off a tapped element (see ElementResolver.ios.kt: the UIKit
 * accessibility bridge only carries the fixed UIAccessibility properties — label, traits, identifier,
 * frame — not arbitrary Compose semantics keys), so its resolver consults this.
 *
 * The two halves answer their question by different means, deliberately:
 *
 * - **[ignored] is positional.** [autographIgnore] marks a subtree; nothing about it *runs*, so there
 *   is no execution to observe and geometry is the only signal available. Bounds are captured in
 *   WINDOW space ([boundsInWindow], not `boundsInRoot`) to match `ElementResolver.ios.kt`, which
 *   converts the tap via `root.localToWindow(position)` before comparing — the two must share a
 *   coordinate space regardless of where [autocaptureTaps] sits relative to the window (safe-area
 *   insets, nested embedding, etc.).
 * - **The instrumented half is executional.** It used to be positional too, and that was wrong: it
 *   compared a [trackClick] element's registered rect against the accessibility frame Compose
 *   publishes for it, and Compose clamps a small element's touch-target expansion against
 *   *neighbouring layout*, so the published frame is not a function of the claim at all. Measured on
 *   device, a sub-48dp `trackClick` in an unspaced `Column` registered a 72px-tall rect and published
 *   a 108px one, grown 36px upward and not at all downward — its bottom edge exactly the next
 *   element's top. No rect derived from the claim alone can equal that in general, and every
 *   tightening of the rule traded the duplicate for a silently dropped event
 *   ([#179](https://github.com/uny/autograph/issues/179), and #151/#153/#158/#159 before it — all
 *   five were bugs in that one geometric apparatus). So the geometry is gone, and the question
 *   "is the tapped element already instrumented" is answered by the only thing that actually knows:
 *   whether [trackClick]'s handler ran.
 */
internal class AutocaptureClaims {
    /**
     * Where live [autographIgnore] subtrees are, keyed per call-site instance by an [IgnoredBoundsKey]
     * naming the window each subtree draws in; read them through [ignoredBoundsApply].
     */
    val ignored = mutableStateMapOf<IgnoredBoundsKey, IgnoredRegion>()

    /**
     * The pointer release an observer last reported from, so that nested
     * [autographAutocaptureRoot]s, which all see the same release, report it once (#210). Its window,
     * id and time together: an id alone is reused by the next gesture, and each window numbers its
     * pointers on its own, so the first taps in a dialog and in the screen behind it share an id.
     */
    private var lastReportedWindow: Any? = null
    private var lastReportedPointer: PointerId? = null
    private var lastReportedUptime = 0L

    /**
     * Whether [change], released in [window] ([currentAutocaptureWindow]), is the first sighting of its
     * release by any observer sharing these claims, and records it. One observer sees each release
     * once, so only observers nested in one window ever get `false`.
     */
    fun firstSightingOf(change: PointerInputChange, window: Any?): Boolean {
        val seen = window == lastReportedWindow && change.id == lastReportedPointer &&
            change.uptimeMillis == lastReportedUptime
        if (seen) return false
        lastReportedWindow = window
        lastReportedPointer = change.id
        lastReportedUptime = change.uptimeMillis
        return true
    }

    /**
     * Drops the record of [window]'s last release, so that these claims, which live as long as the
     * provider, do not hold a dismissed dialog's view. Called as an observer leaves; a nested root
     * leaving clears its outer's record too, which costs nothing, since that release was reported.
     */
    fun forgetSightingsIn(window: Any?) {
        if (window != lastReportedWindow) return
        lastReportedWindow = null
        lastReportedPointer = null
        lastReportedUptime = 0L
    }

    // --- Execution-based deduplication (read only by ElementResolver.ios.kt) ---
    //
    // Deliberately NOT snapshot state: nothing recomposes on it, and routing it through the snapshot
    // system would add invalidation for no reader. Plain fields are sound here because every access is
    // confined to the UI thread within one pointer dispatch — `awaitPointerEventScope` is documented
    // as un-dispatched and synchronously resumed, so the observer's Initial/Final code runs inline in
    // the pointer pipeline, and `markInstrumentedClickExecuted` is called straight from `clickable`'s
    // callback on the Main pass of that same dispatch.

    /**
     * Identity of the dispatch currently being observed, or null between dispatches.
     *
     * A token rather than a boolean so [closeTapGeneration] can refuse to close a generation it did
     * not open. The observer's `pointerInput` coroutine restarts whenever its keys change; without the
     * token, a cancelled coroutine's `finally` could close the generation its replacement had just
     * opened, and the mark that followed would be silently discarded.
     */
    private var generation: Any? = null

    private var instrumentedClickExecuted = false

    /** Opens a generation for one pointer dispatch and returns the token identifying it. */
    fun openTapGeneration(): Any = Any().also {
        generation = it
        instrumentedClickExecuted = false
    }

    /**
     * Drops the execution evidence while leaving the generation open — for when the observer can see
     * that a mark cannot be attributed to the pointer it is about to report. Forgetting evidence can
     * only cost a duplicate; keeping evidence it cannot attribute could cost the event itself.
     */
    fun clearTapExecution() {
        instrumentedClickExecuted = false
    }

    /** Closes [token]'s generation. A stale token is ignored — see [generation]. */
    fun closeTapGeneration(token: Any) {
        if (generation === token) {
            generation = null
            instrumentedClickExecuted = false
        }
    }

    /**
     * Records that a [trackClick] handler ran, if a dispatch is currently being observed.
     *
     * The no-op outside a generation is what confines this to real taps. A VoiceOver double-tap, an
     * `Enter` activation, and any dialog/popup route that never reaches [autocaptureTaps]'s
     * `pointerInput` all invoke the same handler; each marks nothing, so none of them can suppress a
     * later tap. That is also why the generation is scoped to a single dispatch rather than being a
     * persistent "last activated" flag.
     */
    fun markInstrumentedClickExecuted() {
        if (generation != null) instrumentedClickExecuted = true
    }

    /** Whether a [trackClick] handler ran during the dispatch being resolved. */
    fun instrumentedClickExecutedThisGeneration(): Boolean = instrumentedClickExecuted
}

/**
 * The key of a [registerIgnoredBounds] entry: one per call-site instance, carrying the window its
 * bounds were measured in ([currentAutocaptureWindow]). Bounds from two windows share a coordinate
 * space without sharing a surface, so an [autographIgnore]d element on the screen behind a `Dialog`
 * would otherwise veto the dialog's taps at the same position (#210) — on iOS, whose resolver reads
 * these bounds; Android's reads the semantics tree instead.
 */
internal class IgnoredBoundsKey(val window: Any?)

/**
 * Whether the [AutocaptureClaims.ignored] entry under [key] applies to a tap resolved in [window]:
 * when both name a window, only the same one. A key that names none applies everywhere.
 */
internal fun ignoredBoundsApply(key: IgnoredBoundsKey, window: Any?): Boolean =
    key.window == null || window == null || key.window == window

/**
 * Where one [autographIgnore] subtree is, in window-space pixels.
 *
 * @property bounds the part of the subtree its ancestors leave visible.
 * @property fullBounds the whole subtree, before any ancestor clips it.
 * @property minimumTouchTarget the size Compose grows a smaller clickable's touch target to, as drawn
 *   at this subtree's scale. A tap in the grown part lands outside [bounds]; see [mayHaveGrown].
 * @property isRtl whether the subtree is laid out right to left.
 */
internal data class IgnoredRegion(
    val bounds: Rect,
    val fullBounds: Rect,
    val minimumTouchTarget: Size,
    val isRtl: Boolean = false,
) {
    /**
     * Whether [frame], the accessibility frame of a tapped clickable, may be the grown touch target of
     * something in this subtree, so that a tap on it outside [bounds] is still a tap on ignored content.
     *
     * Compose grows a small clickable evenly around its centre. Compose Multiplatform then trims the
     * published frame wherever the grown frame of a clickable drawn later covers it, and that can cut
     * into the element's own bounds: 20dp rows without spacing publish 20dp frames that sit 14dp too
     * high (measured on Compose Multiplatform 1.12.1; no test covers it, so measure again when that changes).
     * So the centre is worked out from the edge that was not trimmed. Later siblings are usually
     * laid out below and after, which leaves the top and the start edge; the opposite edge is believed
     * only when the frame still covers all of [bounds].
     *
     * Geometry cannot prove the answer, because the frame does not say what grew into it. A clickable
     * that is not ignored, is itself no larger than the minimum on an axis where it reaches past an
     * ignored child, and has its centre in that child, has the same frame. It loses its taps beside
     * the child as it already does on it. That way round is deliberate: this is a privacy control, so
     * the doubtful case is left out, not recorded. The other way, a small ignored clickable whose top
     * or start is covered by something drawn later is still missed.
     */
    fun mayHaveGrown(frame: Rect): Boolean {
        if (bounds.isEmpty) return false
        // What is scrolled out of sight sits under other content, and says nothing about it.
        if (isClipped && !frame.overlaps(bounds)) return false
        val horizontal = if (isRtl) {
            axisMayHaveGrown(
                -frame.right, -frame.left, -fullBounds.right, -fullBounds.left, -bounds.right, -bounds.left,
                minimumTouchTarget.width,
            )
        } else {
            axisMayHaveGrown(
                frame.left, frame.right, fullBounds.left, fullBounds.right, bounds.left, bounds.right,
                minimumTouchTarget.width,
            )
        }
        return horizontal && axisMayHaveGrown(
            frame.top, frame.bottom, fullBounds.top, fullBounds.bottom, bounds.top, bounds.bottom,
            minimumTouchTarget.height,
        )
    }

    private val isClipped: Boolean
        get() = fullBounds.width - bounds.width > ROUNDING_PX || fullBounds.height - bounds.height > ROUNDING_PX

    private fun axisMayHaveGrown(
        start: Float,
        end: Float,
        fullStart: Float,
        fullEnd: Float,
        visibleStart: Float,
        visibleEnd: Float,
        minimum: Float,
    ): Boolean {
        // Compose lets a touch target reach half the minimum past a clip and no further, and growth from
        // inside the subtree is no more than that either. What reaches further is not from this subtree.
        val reach = minimum / 2 + ROUNDING_PX
        if (start < visibleStart - reach || end > visibleEnd + reach) return false
        val full = (fullStart - ROUNDING_PX)..(fullEnd + ROUNDING_PX)
        if (start in full && end in full) return true
        // Longer than the minimum: not grown, so it is as large as it looks, and larger than the subtree.
        if (end - start > minimum + ROUNDING_PX) return false
        if (start + minimum / 2 in full) return true
        val coversVisible = start <= visibleStart + ROUNDING_PX && end >= visibleEnd - ROUNDING_PX
        return coversVisible && end - minimum / 2 in full
    }

    private companion object {
        /** Frames cross the UIKit bridge as points, so a pixel edge can come back slightly off. */
        const val ROUNDING_PX = 1f
    }
}

/** The ambient [AutocaptureClaims], or null outside [AutographProvider] / when autocapture is disabled. */
internal val LocalAutocaptureClaims = staticCompositionLocalOf<AutocaptureClaims?> { null }

/**
 * Registers this element's on-screen bounds into the ambient [AutocaptureClaims.ignored], keyed by a
 * per-call-site-instance identity so the entry is removed on disposal without disturbing other
 * elements' entries. No-op when there's no ambient [AutocaptureClaims] (autocapture disabled, or
 * outside [AutographProvider]) — cheap to call unconditionally from [autographIgnore].
 *
 * [trackClick] does not use this. It reports its execution instead — see [AutocaptureClaims].
 */
@Composable
internal fun Modifier.registerIgnoredBounds(): Modifier {
    val claims = LocalAutocaptureClaims.current ?: return this
    val window = currentAutocaptureWindow()
    val key = remember(window) { IgnoredBoundsKey(window) }
    val minimumTouchTarget = with(LocalDensity.current) {
        LocalViewConfiguration.current.minimumTouchTargetSize.toSize()
    }
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    DisposableEffect(claims, key) { onDispose { claims.ignored.remove(key) } }
    return onGloballyPositioned {
        claims.ignored[key] = IgnoredRegion(
            bounds = it.boundsInWindow(),
            fullBounds = it.fullBoundsInWindow(),
            minimumTouchTarget = it.sizeInWindow(minimumTouchTarget),
            isRtl = isRtl,
        )
    }
}

/** [boundsInWindow] without the clipping its ancestors apply. */
private fun LayoutCoordinates.fullBoundsInWindow(): Rect {
    val corners = listOf(
        Offset.Zero,
        Offset(size.width.toFloat(), 0f),
        Offset(0f, size.height.toFloat()),
        Offset(size.width.toFloat(), size.height.toFloat()),
    ).map(::localToWindow)
    return Rect(corners.minOf { it.x }, corners.minOf { it.y }, corners.maxOf { it.x }, corners.maxOf { it.y })
}

/** How large [size], in this node's own pixels, is drawn in the window: a scale above it applies. */
private fun LayoutCoordinates.sizeInWindow(size: Size): Size {
    val origin = localToWindow(Offset.Zero)
    return Size(
        (localToWindow(Offset(size.width, 0f)) - origin).getDistance(),
        (localToWindow(Offset(0f, size.height)) - origin).getDistance(),
    )
}
