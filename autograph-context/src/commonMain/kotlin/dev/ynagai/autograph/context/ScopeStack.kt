package dev.ynagai.autograph.context

import dev.ynagai.autograph.AutographInternalApi
import dev.ynagai.autograph.EmptyJsonObject
import dev.ynagai.autograph.EventId
import dev.ynagai.autograph.EventIdGenerator
import dev.ynagai.autograph.RESERVED_METADATA_KEY
import dev.ynagai.autograph.asJsonObject
import kotlin.concurrent.Volatile
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The ambient scope + screen context of the currently visible UI, as a stack of [push]ed frames.
 *
 * This is the non-Compose home for what `AutographScope` and screen context express inside Compose
 * via `CompositionLocal`: a place that autocapture pipelines can read at the moment a tap or screen
 * view is observed, regardless of which UI framework produced it (Compose, UIKit/SwiftUI, or the
 * Android View system). Each surface pushes a frame when a screen or scope comes into view and
 * removes it when it leaves; the capture pipeline calls [current] and [AmbientContext.enrich] to
 * attribute the event.
 *
 * **Read this only from auto-capture code, not from explicit `track` calls.** The stack answers
 * "what was on screen when the user acted", which is the right question for an autocaptured tap but
 * the *wrong* one for an arbitrary `track(...)` — a background event (e.g. a network response that
 * completes after navigation) must not silently inherit whatever screen happens to be visible.
 * Explicit instrumentation keeps its own lexical scope; see the `autograph-compose` decorator.
 *
 * **Own an instance; don't share one globally.** Scope a [ScopeStack] to the tracker it feeds so
 * context can't leak across trackers or outlive a tracker swap on logout — [screenHistory] rides
 * along and inherits that scoping, which is what resets `previous_screen` when the tracker is
 * replaced. Sharing one instance across the *surfaces* of a single hybrid app is the exception, and
 * the point: pass it to `AutographProvider` so the Compose and native pipelines attribute against the
 * same context and share one `previous_screen` chain. That stack is then yours to replace when the
 * tracker is — the provider will not swap a caller-supplied stack out from under the native side.
 *
 * **Threading.** [push], [update], [remove] and the origin-taking [current] must be called from the
 * main thread, and so must the members marked `@AutographInternalApi`: they mutate the frame list or
 * a frame and republish the snapshot, or read the list as it stands. The no-argument
 * [current] is lock-free and safe from any thread: it returns an immutable snapshot that is
 * republished atomically on every mutation, so a background reader always sees a whole,
 * consistent context — never a half-applied one. The unit is the call: a change that takes two
 * calls publishes the snapshot in between.
 *
 * **Boundaries, masks, the active switch and re-parenting belong to Autograph's own capture
 * pipelines.** [pushSurface], [setScreenMasked], [setActive] and [reparent] are
 * `@AutographInternalApi`: public only because `autograph-compose` and `autograph-android` drive them
 * from other modules, and not a supported API for library users. An app declares its context with
 * [push], [update] and [remove].
 */
public class ScopeStack {

    /**
     * The screen history that travels with this stack.
     *
     * Carried here rather than handed over separately so that sharing one stack across a hybrid app's
     * surfaces — the sharing this class already exists to enable — is *all* it takes to keep
     * `previous_screen` continuous across a Compose↔native transition. A second object to thread
     * through would be one more thing to forget, and forgetting it would produce a silently
     * discontinuous `previous_screen` rather than an error.
     */
    public val screenHistory: ScreenHistory = ScreenHistory()

    /**
     * Produces the [AmbientContext.screenViewId] of each `Screen Viewed` that Autograph's screen
     * tracking emits through this stack (#242): the native screen captures and `autograph-compose`'s
     * screen trackers alike. Called on the main thread, once per screen
     * view; an id it fails to produce (it throws, or returns an empty string) leaves that visit
     * without one rather than failing the screen view.
     *
     * The tracker's [dev.ynagai.autograph.AutographConfig.eventId] is **not** applied here
     * automatically: `Autograph { }` builds a tracker and never sees the stack, which the app creates
     * and hands to the captures itself. The default is the same as the tracker's default,
     * [EventId.UuidV7]; an app that configures a different `eventId` and wants visit ids in the same
     * format sets the same generator here. Set it before the captures start; main thread only.
     */
    public var screenViewIdGenerator: EventIdGenerator = EventId.UuidV7

    // Insertion-ordered; "innermost wins" for screen/section means later frames override earlier.
    // For scope, precedence follows the frame LINEAGE (parent links) rather than insertion order —
    // see [resolveScope]. Mutated only from the main thread (see class kdoc), so a plain list needs
    // no guard of its own.
    private val frames = ArrayList<ScopeFrame>()

    @Volatile
    private var snapshot: AmbientContext = AmbientContext.Empty

    /**
     * Pushes a frame contributing [scope] properties (low precedence — an explicit call-site
     * property always wins over them) and/or a [screen]/[section] (reserved keys, high precedence).
     * Returns a [ScopeHandle] to [update] or [remove] it with. A frame may carry scope only (an
     * `AutographScope` analogue), screen only (a `TrackedScreen` analogue), or both.
     *
     * A frame that names a [screen] owns its [section]: pushing `screen = "X"` with no section means
     * "screen X, no section", and an inner screen that declares none does not inherit the section of
     * an outer one still on the stack. A frame with a [section] but no [screen] is a section-only
     * marker that refines the surrounding screen instead.
     *
     * [parent] declares this frame's enclosing frame, forming a lineage the *scope* merge follows:
     * an enclosing scope contributes to a nested one, but two frames that are neither's ancestor
     * (siblings mounted at once — a list's rows, split-pane, a sheet over content) are ambiguous, and
     * [current] then drops *those* rather than guessing between them, keeping whatever encloses them
     * all — a route scope above ambiguous rows still attributes (see [resolveScope]). Pass the
     * [ScopeHandle] of the enclosing frame; `null` (the default)
     * marks a root — its own tree, an ambiguous *sibling* of anything nested under another root, not
     * an ancestor of it; app-wide context belongs on the tracker, as
     * [dev.ynagai.autograph.DefaultProperties], not on this stack. Lineage is
     * framework-independent — a native surface declares it the same way — so this does not tie
     * the stack to Compose. It affects only scope; [screen]/[section] still resolve by insertion
     * order ambiently (the origin-taking [current] additionally ranks a container with its content).
     */
    public fun push(
        scope: Map<String, JsonElement> = EmptyJsonObject,
        screen: String? = null,
        section: String? = null,
        parent: ScopeHandle? = null,
    ): ScopeHandle = pushFrame(FrameKind.Declaration, scope, screen, section, parent)

    /**
     * [push] for a frame that is also an **attribution boundary**: the pipeline pushing it can tell,
     * for every event it captures, whether the event happened inside this frame, and resolves such
     * events through [current] with the frame — or one beneath it — as the event's origin.
     *
     * A boundary changes what an origin-based resolution sees, in both directions. What is declared
     * *beneath* a boundary is visible only to events whose origin is at or beneath it, never to an
     * event resolved from outside: a native surface's frame is a boundary, so the screen a fragment
     * names, or the mask an unnamed one raises, reaches the taps that land in that fragment and not
     * the taps on the surface hosting it beside it. And a boundary is where the descent of
     * [current] stops: an event whose origin is a surface does not pick up the declarations of the
     * surfaces nested inside it, because its pipeline has already established the event is not in
     * them. See [current] for the exact rule.
     *
     * Which frames should be boundaries follows from that: those a pipeline can *localize* an event
     * to **and** that stand for a surface of their own. Every surface a native capture reserves a
     * frame for is one (an Activity, a fragment). The root frame a Compose provider pushes for its
     * composition is deliberately *not*, although the observer can localize a tap to it: a
     * composition is how the surface hosting it declares its screen, not a surface of its own, so a
     * native tap on a toolbar *beside* the `ComposeView` must still see the `TrackedScreen` inside
     * it. A plain [push] is the right call for any declaration that is not a surface — and a frame
     * under no boundary at all applies to every event, whatever its origin (see [current])
     * ([#216](https://github.com/uny/autograph/issues/216);
     * [design notes](https://github.com/uny/autograph/blob/main/docs/design/216-origin-resolution.md)).
     *
     * Being a boundary is static for the life of the frame; [update] revises the contents and
     * [reparent] the parent link, never the kind.
     *
     * `@AutographInternalApi`: public only so `autograph-android` can push the frames of the surfaces it
     * captures. Not a supported API for library users.
     */
    @AutographInternalApi
    public fun pushSurface(
        scope: Map<String, JsonElement> = EmptyJsonObject,
        screen: String? = null,
        section: String? = null,
        parent: ScopeHandle? = null,
    ): ScopeHandle = pushFrame(FrameKind.Surface, scope, screen, section, parent)

    private fun pushFrame(
        kind: FrameKind,
        scope: Map<String, JsonElement>,
        screen: String?,
        section: String?,
        parent: ScopeHandle?,
    ): ScopeHandle {
        val frame = ScopeFrame(scope.asJsonObject(), screen, section, parent?.frame, kind = kind)
        frames.add(frame)
        snapshot = recompute()
        return ScopeHandle(frame)
    }

    /**
     * Replaces the contents of the frame [handle] refers to, in place — keeping its position, and
     * thus its precedence, in the stack. Use this instead of [remove] + [push] when a still-mounted
     * frame's [scope]/[screen]/[section] changes: re-pushing would move the frame to the top and let
     * it wrongly override inner frames that are still on the stack. A no-op (and no snapshot churn)
     * if the contents are unchanged, the handle was already removed, or it belongs to another stack.
     *
     * The arguments are replaced, not merged: omitting one clears it. Changing [screen] also ends the
     * frame's visit ([AmbientContext.screenViewId]); an unchanged one, or a new [section], keeps it.
     *
     * This revises scope/screen/section only. It never changes the frame's parent, nor the switches
     * Autograph's own pipelines set on their frames ([setScreenMasked], [setActive]).
     */
    public fun update(
        handle: ScopeHandle,
        scope: Map<String, JsonElement> = EmptyJsonObject,
        screen: String? = null,
        section: String? = null,
    ) {
        val frame = handle.frame
        if (frames.none { it === frame }) return
        val newScope = scope.asJsonObject()
        if (frame.scope == newScope && frame.screen == screen && frame.section == section) return
        frame.scope = newScope
        // A visit is a visit of the screen its `Screen Viewed` named; a frame that now names another
        // screen is no longer in it, whether or not anything will report the new name. Only an actual
        // rename ends it, and only to a name other than the one the visit was started for: a visit
        // started just before the frame is revised to its name (a Compose effect, see [startVisit])
        // survives that revision, and survives a revision of anything else in the meantime.
        if (frame.screenViewId != null && screen != frame.screen && screen != frame.visitScreen) {
            frame.screenViewId = null
            frame.visitScreen = null
        }
        frame.screen = screen
        frame.section = section
        snapshot = recompute()
    }

    /**
     * Moves the frame [handle] refers to under [parent] — or makes it a root, for `null` — in place,
     * keeping its position, its contents and its switches. For a caller whose frame has moved but
     * whose declaration has not: a composition relinked under the surface now hosting it, a surface
     * adopted after its content was pushed, a `movableContentOf` subtree relocated under a different
     * parent. Re-pushing instead would change the frame's identity and orphan any frames still
     * pointing to it as *their* parent. See [resolveScope] for how the link is used.
     *
     * A [parent] that is this frame itself, or one of its descendants, cannot describe a real nesting
     * and is refused: the frame becomes a root instead (see the note in [acceptableParent]).
     *
     * Moving a frame and changing what it says takes two calls, [reparent] and [update], each
     * publishing a snapshot. Unlike [setScreenMasked]'s pair, no order makes the one in between true
     * of the frame: a lock-free reader of [current] can see, for an instant, the new lineage with the
     * old contents or the reverse.
     *
     * A no-op (and no snapshot churn) if the link is unchanged, the handle was already removed, or it
     * belongs to another stack.
     *
     * `@AutographInternalApi`: public only so `autograph-compose` and `autograph-android` can relink
     * their frames. Not a supported API for library users.
     */
    @AutographInternalApi
    public fun reparent(handle: ScopeHandle, parent: ScopeHandle?) {
        val frame = handle.frame
        if (frames.none { it === frame }) return
        val parentFrame = frame.acceptableParent(parent)
        if (frame.parent === parentFrame) return
        frame.parent = parentFrame
        snapshot = recompute()
    }

    /**
     * The link [ScopeStack.reparent] actually stores for a requested [parent].
     *
     * A parent that this frame already encloses would close the lineage into a cycle, and the
     * ancestry walks in [resolveScope] — which run on the main thread inside every mutation — would
     * spin forever on it. Only reparenting can produce one (at [push] the frame does not exist yet, so
     * nothing can point at it), and no real nesting looks like this, so the link is refused rather
     * than trusted: the frame becomes a root. Dropping to a root is the fail-closed reading — a root
     * that branches off its siblings resolves to no scope — whereas keeping the previous parent would
     * leave a lineage the caller has just contradicted, which can still merge and report a scope this
     * stack exists to avoid guessing (#66). Refusing here also keeps "parent links form a forest" true
     * for every reader of [frames].
     */
    private fun ScopeFrame.acceptableParent(parent: ScopeHandle?): ScopeFrame? {
        val requested = parent?.frame
        return if (requested != null && encloses(requested)) null else requested
    }

    /**
     * Raises ([masked] `true`) or lifts the **mask** on the frame [handle] refers to. A mask is a frame
     * that declares *there is no screen here*, clearing both screen and section rather than naming
     * one. Frames after it still win, so a mask hides what is *underneath* it, not everything.
     *
     * It exists for a surface that comes to the foreground and names no screen of its own — a native
     * container hosting content that reports its own screens. Without a mask, the frame of the screen
     * *underneath* stays the innermost one and every event captured on the unnamed surface is
     * attributed to the screen the user just left: a wrong value, not a missing one, and one that
     * survives every schema check.
     *
     * Lifting it puts the frame's contents back in charge: a mask sits over
     * them without erasing them, and [update] keeps revising them while it is up. So a frame that
     * names nothing — the usual mask — lets the screen beneath it show through again, and one that
     * names a [screen][push] of its own resolves to that.
     *
     * **A mask is not whether the surface is on display.** It answers "does this surface name a
     * screen?", which does not stop being true while the surface is off-screen; whether the frame
     * participates at all is [setActive]'s question. Two switches for two different questions —
     * folding them into one is what makes a mask outlive the moment it was right for. What *can*
     * change the answer is the surface itself: a container that stops hosting the content that named
     * its screens, and names its own again.
     *
     * While a frame is masked, a [screen][push] written by [update] is stored but does not resolve
     * until the mask is lifted, because the mask wins in [recompute].
     *
     * **[remove] + [push] is not a way to un-mask.** The replacement lands at the end of the list, so a
     * container that un-masked this way would out-rank the inner frames its own content is still
     * holding — measured, `screen` went to the container while its `Detail` content was on display.
     * It also strands anything pushed with `parent =` the removed frame on a dangling link, which
     * drops that subtree's scope entirely (`{container, child}` became `{}`).
     *
     * Changing both what a frame names and whether it masks takes two calls, each publishing a
     * snapshot. Order them so that the one in between is still true of the frame: to go from masking
     * to naming, [update] the screen first and lift the mask second (the intermediate snapshot still
     * masks); to go the other way, raise the mask first and [update] second. The opposite order
     * republishes, for an instant, a context in which the screen underneath this surface shows
     * through — which a lock-free reader of [current] can observe.
     *
     * A no-op (and no snapshot churn) if the frame already has that value, was already removed, or
     * belongs to another stack. Never changes whether the frame is active.
     *
     * `@AutographInternalApi`: public only so `autograph-android` can mask the surfaces it captures. Not
     * a supported API for library users.
     */
    @AutographInternalApi
    public fun setScreenMasked(handle: ScopeHandle, masked: Boolean) {
        val frame = handle.frame
        if (frames.none { it === frame } || frame.maskScreen == masked) return
        frame.maskScreen = masked
        snapshot = recompute()
    }

    /**
     * Marks the frame [handle] refers to as taking part in resolution, or not. An inactive frame keeps
     * its position and its contents but contributes nothing — no screen, no section, no scope — as if
     * it were not on the stack at all. The frames nested under it drop out with it — ambiently
     * always, from an origin unless the frame belongs to the origin's own surface; see [recompute]
     * and the origin-taking [current] for the split.
     *
     * **This is the "is this surface the one on display?" bit, and position cannot answer it.**
     * Position stands in for *recency of becoming foreground*, which only holds while a frame leaves
     * when its surface does. A host that keeps several surfaces mounted at once and merely demotes the
     * ones off-screen — a pager caching neighbouring pages, a container that pauses rather than
     * destroys — breaks that: the demoted surface's frame stays where it was, and, being later in the
     * list than the one the user came back to, wins. Removing the frame instead would be wrong for the
     * opposite reason: it must come back, at the same position, without the surface being rebuilt.
     *
     * A frame is active when pushed. Toggling it does not move it, so a caller may reserve a position
     * once, early, and switch the frame on and off for the life of the surface.
     *
     * Handles that were already removed, or belong to another stack, are skipped. Passing a value the
     * frame already has is a no-op and republishes nothing.
     *
     * `@AutographInternalApi`: public only so `autograph-compose` and `autograph-android` can switch
     * their frames. Not a supported API for library users.
     */
    @AutographInternalApi
    public fun setActive(handle: ScopeHandle, active: Boolean) {
        val frame = handle.frame
        if (frames.none { it === frame } || frame.active == active) return
        frame.active = active
        snapshot = recompute()
    }

    /**
     * [setActive] for several frames at once, publishing **one** snapshot for the whole batch.
     *
     * A surface owns more than one frame — its screen, its mask, the scopes under it — and they have
     * to change together. Toggling them one at a time republishes an intermediate context in which
     * some of a surface's frames answer and others do not; a tap captured against that snapshot reads
     * a state the app was never in. Callers that own a surface should switch its frames through this,
     * not in a loop.
     *
     * No-ops (unknown handles, values already set) drop out; nothing is republished if none remain.
     *
     * Takes a [List] rather than the wider `Collection` it only needs, because this class is exported
     * into the Swift-facing `Autograph.xcframework` and Kotlin/Native maps only [List]/[Set]/[Map] to
     * an Objective-C collection. A `Collection` parameter degrades to an untyped `id`, i.e. `Any` in
     * Swift — so `setActive(handles: "oops", active: false)` would compile. Measured in the generated
     * header, both before and after. `@AutographInternalApi` does not change that: Swift still sees this.
     *
     * `@AutographInternalApi` for the same reason as the single-frame overload. Not a supported API for
     * library users.
     */
    @AutographInternalApi
    public fun setActive(handles: List<ScopeHandle>, active: Boolean) {
        var changed = false
        for (handle in handles) {
            val frame = handle.frame
            if (frames.none { it === frame } || frame.active == active) continue
            frame.active = active
            changed = true
        }
        if (changed) snapshot = recompute()
    }

    /**
     * Starts a new visit of [screen] on the frame [handle] refers to: stores a fresh id from
     * [screenViewIdGenerator] on the frame, republishes, and returns it — or null, storing null, when
     * the generator fails or the frame is not on this stack. Main thread only. See [emitScreenView].
     *
     * [screen] is the name the visit is of, the frame's own by default. An emit site that can run
     * before the frame is revised to that name — a Compose effect, whose order against the frame's
     * `SideEffect` is the dispatcher's — passes it, so the revision is not taken for a rename. Until
     * the frame names [screen], the visit is not reported (see [resolve]): the stack never answers
     * one screen's name with another's visit.
     */
    internal fun startVisit(handle: ScopeHandle, screen: String? = null): String? {
        val frame = handle.frame
        if (frames.none { it === frame }) return null
        val id = try {
            screenViewIdGenerator.next().takeIf { it.isNotEmpty() }
        } catch (_: Throwable) {
            null
        }
        frame.screenViewId = id
        frame.visitScreen = if (id != null) screen ?: frame.screen else null
        snapshot = recompute()
        return id
    }

    /**
     * Ends the visit the frame [handle] refers to holds, if any, keeping everything else about the
     * frame. A no-op, republishing nothing, when there is none. See [endScreenVisit].
     */
    internal fun endVisit(handle: ScopeHandle) {
        val frame = handle.frame
        if (frame.screenViewId == null || frames.none { it === frame }) return
        frame.screenViewId = null
        frame.visitScreen = null
        snapshot = recompute()
    }

    /**
     * The id of the visit the frame [handle] refers to holds, whether or not [current] reports it
     * right now (an inactive frame, or one not yet renamed to the visit's screen), or null when it
     * holds none or is not on this stack. See [screenViewIdOf].
     */
    internal fun visitIdOf(handle: ScopeHandle): String? {
        val frame = handle.frame
        return if (frames.any { it === frame }) frame.screenViewId else null
    }

    /**
     * Puts the frame [handle] refers to in the visit [screenViewId] of [screen] instead of starting a
     * new one, and republishes. A no-op when the frame already holds it or is not on this stack. See
     * [continueScreenVisit].
     */
    internal fun continueVisit(handle: ScopeHandle, screenViewId: String, screen: String) {
        val frame = handle.frame
        if (frames.none { it === frame }) return
        if (frame.screenViewId == screenViewId && frame.visitScreen == screen) return
        frame.screenViewId = screenViewId
        frame.visitScreen = screen
        snapshot = recompute()
    }

    /**
     * Removes the frame [handle] refers to, by identity and independent of position — screen
     * transitions (a Compose `Crossfade`, an iOS interactive-pop that the user cancels) do not
     * guarantee frames leave in push order, so a positional pop would remove the wrong one.
     * Removing a handle that was already removed, or one from another stack, is a no-op.
     *
     * Frames pushed with this one as their `parent` stay on the stack and keep pointing at it. Pushing
     * the same contents again makes a *new* frame, which they are not nested in, so both sides become
     * ambiguous and [current] drops their scope. Remove the nested frames too, and push them again
     * under the new handle.
     */
    public fun remove(handle: ScopeHandle) {
        if (frames.remove(handle.frame)) {
            snapshot = recompute()
        }
    }

    /**
     * The current merged ambient context, over every frame on the stack. Lock-free; safe from any
     * thread.
     *
     * This is the *ambient* answer — what is on display, as far as the stack can tell without knowing
     * where an event came from. A pipeline that does know should ask [current] with the event's
     * origin instead, which is what stops a declaration on one surface from attributing an event on
     * another.
     *
     * A surface that goes off display leaves this answer **together with everything nested under it**
     * (Autograph's pipelines switch its frame off, [setActive]): a
     * surface off display takes what is inside it off display too, so a screen declared in a
     * composition inside a demoted pager page or a paused Activity — a `TrackedScreen` — is absent
     * here for as long as its surface is, and so is a frame pushed under that surface while it is
     * demoted. The origin-taking overload does the same, except within the origin's own surface — see
     * [recompute] — and it is what makes this answer track the display rather than the most recent
     * composition ([#228](https://github.com/uny/autograph/issues/228);
     * [design notes](https://github.com/uny/autograph/blob/main/docs/design/228-ambient-propagation.md)).
     * A host app enriching its own events should still prefer the origin-taking overload where it has
     * one: this read cannot tell a sibling surface's declaration from the event's own.
     */
    public fun current(): AmbientContext = snapshot

    /**
     * The ambient context **as seen from [origin]** — the innermost frame the calling pipeline could
     * attribute an event to. **Main thread only**, unlike the no-argument [current]: this reads the
     * frame list rather than a published snapshot, because the answer depends on the origin and is
     * computed per event.
     *
     * Three sets of frames take part, and only those:
     * - the **lineage** of [origin] — itself and every frame it is nested in, following the parent
     *   links declared at [push] — so a screen named by the surface hosting the origin,
     *   or a mask raised by it, applies;
     * - the **subtree** beneath [origin], stopping at (and excluding) any **boundary** — a frame a
     *   native capture pushed for a surface of its own ([pushSurface]) — together with everything
     *   under it. What the origin's own pipeline could not
     *   localize further — the `TrackedScreen`s inside a composition — still applies, and what it
     *   could — a surface nested inside the origin, which the pipeline has established the event is
     *   not in — does not; and
     * - every frame that is **under no boundary at all**: a root the app pushed by hand, a screen a
     *   native pipeline that claims no views pushes (iOS), a Compose declaration outside any claimed
     *   surface. Nothing localizes those, so they apply to every event, exactly as they do ambiently
     *   — as *members*: a hand-pushed root's scope is still subject to [resolveScope]'s ambiguity
     *   rule, so it does not make that scope app-wide ([dev.ynagai.autograph.DefaultProperties] does).
     *   A boundary-free stack therefore resolves with the same *members* with or without an origin
     *   — except what is nested under an inactive frame of another surface, see below — (and
     *   in the same order, unless a frame ended up nested under one pushed after it — see the ranking
     *   below).
     *
     * Everything else is out, and that is the point: a sibling surface's declaration, or its mask,
     * never reaches an event that did not happen in it, whatever the two frames' insertion order
     * ([#216](https://github.com/uny/autograph/issues/216);
     * [design notes](https://github.com/uny/autograph/blob/main/docs/design/216-origin-resolution.md)).
     * The survivors resolve in insertion order — with one correction: **a frame ranks no later than
     * the content nested in it.** A surface adopted late pushes its frame *after* the composition it
     * hosts (an Activity that predates the native capture's install is picked up at its next
     * resume), and insertion order alone would let that late mask blank the `TrackedScreen` inside
     * it; ranking the container where its earliest nested survivor ranks keeps the content winning,
     * as it did before the surface was adopted, while a root the app pushed by hand still ranks
     * where it was pushed. Masks ([setScreenMasked]) and [resolveScope] then apply exactly as in [current]: a mask
     * raised on the lineage clears the screen beneath it, content pushed after it inside the same
     * surface still wins, and a subtree that branches is ambiguous just as it is ambiently. The
     * active bit reaches down the lineage here too — a frame nested under an inactive frame is out —
     * with one exemption: an inactive frame **of the origin's own surface** (on its lineage, or
     * beneath it with no boundary between) drops its contribution and nothing else. The origin is
     * the pipeline asserting the event happened in that surface, so what is declared inside it stays
     * (a tap on a pager page the host reports as demoted still attributes to the page's own
     * `TrackedScreen`, whether it lands on the Compose content or on a native button beside it —
     * the composition's provider frame mirrors the same demotion), while a *sibling* surface's demotion silences
     * that sibling's declarations for this event exactly as it does ambiently — on a shared,
     * boundary-free stack (iOS; Android without the native capture) that is the only thing keeping a
     * demoted neighbour page's screen off a tap on the current one. The ambient read is the
     * lineage-less case of the same rule; see [recompute].
     *
     * A frame in the lineage that is no longer on the stack (its surface was torn down but a stale
     * handle survived) contributes nothing, and the walk continues past it; an [origin] that is not
     * on the stack at all therefore resolves to whatever of its lineage still is. Fail-closed both
     * ways: a stale origin yields less context, never someone else's.
     */
    public fun current(origin: ScopeHandle): AmbientContext {
        val originFrame = origin.frame
        val lineage = generateSequence(originFrame) { it.parent }.toHashSet()
        // A parent link may point off this stack — at a frame since removed, or at another stack's
        // frame, which a hybrid app running two captures on two stacks can hand a composition. Such
        // a frame is transparent here: it contributes nothing and it is not a boundary, so what is
        // linked under it is neither hidden by it nor stranded. Only frames on this stack decide.
        val onStack = frames.toHashSet()
        // A demoted frame gates what is nested under it here too — unless it belongs to the origin's
        // own surface: its lineage, or the frames beneath it that no boundary separates from it. The
        // pipeline has placed the event in that surface, and the surface's own demotion (its host
        // paused, the pager page it is on peeking beside the current one) is not evidence against
        // that. A Compose provider's frame inside the surface mirrors the same demotion and sits
        // beneath the origin, which is why the second half is needed
        // (docs/design/228-ambient-propagation.md).
        val ownSurface = { frame: ScopeFrame -> frame in lineage || frame.isBeneathWithoutBoundary(originFrame, onStack) }
        val survivors = frames.filter { frame ->
            (ownSurface(frame) || !frame.isUnderABoundary(onStack)) && !frame.hasInactiveAncestorOn(onStack, exempt = ownSurface)
        }
        // A container ranks where its earliest nested survivor ranks (see the kdoc). Frames sharing a
        // rank are always one ancestor chain — the rank comes from one frame's index, and only its
        // ancestors can borrow it — so their depths are distinct and (rank, depth) totally orders
        // them, outermost first. That tie-break is load-bearing, not tidiness: a stable sort alone
        // keeps a late container after its content (docs/design/216-origin-resolution.md).
        val index = HashMap<ScopeFrame, Int>(survivors.size * 2)
        survivors.forEachIndexed { i, frame -> index[frame] = i }
        val rank = HashMap<ScopeFrame, Int>(survivors.size * 2)
        for (frame in survivors) {
            var ancestor: ScopeFrame? = frame
            while (ancestor != null) {
                index[ancestor]?.let { own -> rank[ancestor] = minOf(rank[ancestor] ?: own, index.getValue(frame)) }
                ancestor = ancestor.parent
            }
        }
        return resolve(survivors.sortedWith(compareBy({ rank.getValue(it) }, { it.depth() })))
    }

    /**
     * Whether [ancestor] encloses this frame with no `boundary` frame on the path between them (this
     * frame itself may not be one either: a boundary is where a descent stops, so it is excluded
     * along with everything beneath it).
     */
    private fun ScopeFrame.isBeneathWithoutBoundary(ancestor: ScopeFrame, onStack: Set<ScopeFrame>): Boolean {
        var frame: ScopeFrame? = this
        while (frame != null && frame !== ancestor) {
            if (frame.boundary && frame in onStack) return false
            frame = frame.parent
        }
        return frame === ancestor && this !== ancestor
    }

    /** Whether this frame, or any frame it is nested in, is a `boundary` on this stack. */
    private fun ScopeFrame.isUnderABoundary(onStack: Set<ScopeFrame>): Boolean =
        generateSequence(this) { it.parent }.any { it.boundary && it in onStack }

    /**
     * The ambient snapshot. Here the active bit reaches DOWN the lineage without exemption: a frame
     * nested under an inactive frame on this stack is out too, whatever its own bit says. Ambiently,
     * "is this surface on display?" has to govern everything inside the surface — a `TrackedScreen`
     * composed inside a demoted pager page, or a frame pushed under it *while* it is demoted (a page
     * composes at STARTED, before it is ever shown), would otherwise keep naming the ambient screen
     * ([#228](https://github.com/uny/autograph/issues/228);
     * [design notes](https://github.com/uny/autograph/blob/main/docs/design/228-ambient-propagation.md)).
     * The origin-taking [current] applies the same rule but exempts the origin's own surface: an
     * origin is the pipeline asserting the event happened in that surface, which an ambient read
     * cannot claim. Only ancestors on THIS stack count, as in the origin walk — a link off the stack
     * is transparent, never a gate.
     */
    private fun recompute(): AmbientContext {
        val onStack = frames.toHashSet()
        return resolve(frames.filter { frame -> !frame.hasInactiveAncestorOn(onStack, exempt = { false }) })
    }

    /**
     * Whether any frame this one is nested in, still on the stack and not [exempt], is inactive.
     * [exempt] marks an origin's own surface: a demoted frame the event is known to have happened
     * under, or inside, does not gate what is beneath it.
     */
    private fun ScopeFrame.hasInactiveAncestorOn(onStack: Set<ScopeFrame>, exempt: (ScopeFrame) -> Boolean): Boolean =
        generateSequence(parent) { it.parent }.any { !it.active && it in onStack && !exempt(it) }

    private fun resolve(candidates: List<ScopeFrame>): AmbientContext {
        // Inactive frames are skipped ONCE, here, and the survivors are what both screen/section and
        // [resolveScope] see — so "does this frame take part?" is answered in one place rather than
        // being re-derived per field. See [setActive] for why position alone cannot answer it.
        // Here the bit is a frame's OWN: an inactive frame's contribution drops, what is nested
        // inside it keeps its lineage and its voice (pinned on the origin overload by ScopeStackTest's
        // `an_inactive_frame_still_carries_the_lineage_of_its_descendants`).
        // Whether the bit also reaches the frames nested under it is the caller's question — the
        // ambient [recompute] says yes, the origin-taking [current] says yes except within the
        // origin's own surface — and that is decided in the candidate list handed in, not here.
        val live = candidates.filter { it.active }
        if (live.isEmpty()) return AmbientContext.Empty
        var screen: String? = null
        var section: String? = null
        // A mask and an empty stack both leave [screen] null, but they say different things — see
        // [AmbientContext.screenMasked]. Tracked alongside screen because it is set and cleared by
        // exactly the frames that set and clear screen.
        var screenMasked = false
        // The frame whose screen won: a visit id is that frame's, never another's (see screenViewId).
        var decider: ScopeFrame? = null
        for (frame in live) {
            // A frame that names a screen OWNS its section — it replaces both, so a section carried by
            // an outer screen cannot bleed onto an inner one that declared none (`push(screen = "X")`
            // means "screen X, no section", not "keep whatever section was showing"). A frame with no
            // screen is a section-only marker that refines the surrounding screen's context, so it
            // still updates section alone. This keeps screen and section composing independently in the
            // marker case while stopping the cross-screen leak in the replacement case. Screen/section
            // resolve by insertion order (one screen is active at a time, so "last mounted wins" is
            // right for them); only scope is lineage-aware — see [resolveScope].
            // A mask clears both, for the same reason a named frame replaces both: it says "the surface
            // on display names no screen", which cannot leave the outgoing screen's section behind
            // either. Frames after it still win, so content that does name a screen is unaffected.
            if (frame.maskScreen) {
                screen = null
                section = null
                screenMasked = true
                decider = null
            } else if (frame.screen != null) {
                screen = frame.screen
                section = frame.section
                screenMasked = false
                decider = frame
            } else if (frame.section != null) {
                section = frame.section
            }
        }
        // Only once the frame names the screen the visit was started for (see [startVisit]).
        val screenViewId = decider?.takeIf { it.visitScreen == it.screen }?.screenViewId?.takeIf { !surfacesBranch(live) }
        return AmbientContext(resolveScope(live), screen, section, screenMasked, screenViewId)
    }

    /**
     * Whether two surfaces on display each hold a declaration about the screen — a frame that names
     * one or masks it, on the surface itself or inside it — and branch away from each other, neither
     * enclosing the other. That makes the visit ambiguous (#242).
     *
     * Two surfaces side by side that both speak for the screen (two Activities resumed at once in
     * multi-window, two named fragments shown beside each other, a named fragment beside a Compose
     * host that names its own) are each a visit of their own, and a read that cannot tell which one
     * an event happened in must not hand it either one's id: the screen name it reports is already a
     * guess, and a visit id is what a consumer joins on. The origin-taking [current] keeps only the
     * origin's own surfaces, which form one chain, so this only ever bites an ambient read.
     *
     * A surface that declares nothing does not count: a headless worker fragment, or an excluded one
     * that names and masks nothing, beside the content the user is looking at is not a second visit.
     * Nor does a declaration under no surface at all. Those frames cannot be localized by the pipeline
     * pushing them, and a branch among them does not mean the user is looking at two screens: a sheet
     * a native iOS capture pushes is a root beside the screen it covers, exactly as a second window
     * would be, and refusing the id there would drop it from every tap on every sheet. Without a
     * surface the id follows the screen, and is wrong exactly when the screen is.
     *
     * "Names a screen" already covers a surface whose screen is declared inside it, so a Compose host
     * beside a named fragment counts as soon as its `TrackedScreen` is on the stack.
     */
    private fun surfacesBranch(live: List<ScopeFrame>): Boolean {
        val onStack = frames.toHashSet()
        val speaking = live.filter { it.screen != null || it.maskScreen }
            .mapNotNullTo(HashSet()) { frame -> generateSequence(frame) { it.parent }.firstOrNull { it.boundary && it in onStack } }
        return speaking.any { a -> speaking.any { b -> !a.encloses(b) && !b.encloses(a) } }
    }

    /**
     * The merged scope, resolved along the frame lineage rather than by insertion order.
     *
     * A scope-bearing frame may attribute a captured tap only if the tap is under it *whichever*
     * subtree it landed in — that is, only if the frame is comparable (ancestor, descendant, or self)
     * to every other scope-bearing frame. Those survivors are pairwise comparable, so they form a
     * single chain and merge outer→inner, the inner frame winning a key clash, exactly as nested
     * `AutographScope`s compose. Frames that branch away from one another — a list's rows each in
     * their own scope, split-pane content, a sheet or dialog over the screen beneath — are the
     * ambiguous part and drop out; what encloses them all stays, so a route scope above a list of
     * ambiguous rows still attributes every tap under it. Nothing is ever guessed, so no *wrong*
     * scope is reported (#66). Resolving which sibling a tap actually hit needs the tap position,
     * which this framework-independent stack does not have; that is a separate, additive layer —
     * `AutographElementScope` in `autograph-compose`, which reads a marker off the tapped element's
     * own ancestry, on Android and on iOS (#185). For a tap with no such marker on its ancestry, the
     * drop above is all it gets (#68).
     *
     * That includes a root pushed by hand beside a provider's root: the two are roots of different
     * trees, incomparable, and both drop (#237). App-wide context is not a frame on this stack but
     * [dev.ynagai.autograph.DefaultProperties] on the tracker (#253).
     *
     * [live] is the active subset computed by [recompute]: a demoted surface's scope must not
     * attribute a tap on the surface that replaced it, so selection filters scope exactly as it
     * filters screen. Lineage is unaffected — [encloses] walks the real parent chain, inactive links
     * included, because containment is structural and does not stop being true off-screen.
     */
    private fun resolveScope(live: List<ScopeFrame>): JsonObject {
        val scoped = live.filter { it.scope.isNotEmpty() }
        if (scoped.isEmpty()) return EmptyJsonObject
        val unambiguous = if (scoped.size <= 1) scoped else scoped.filter { frame ->
            scoped.all { other -> frame.encloses(other) || other.encloses(frame) }
        }
        // Ascending depth is outer→inner, so the deeper frame wins a shared key. Depths are distinct:
        // the survivors lie on one chain, which strictly increases in depth.
        return unambiguous.sortedBy { it.depth() }.fold(EmptyJsonObject) { acc, frame -> acc.merge(frame.scope) }
    }

    private fun JsonObject.merge(inner: JsonObject): JsonObject = if (isEmpty()) inner else JsonObject(this + inner)

    /**
     * Whether this frame is [other]'s ancestor, or [other] itself. Terminates because the parent graph
     * is always a forest: a pushed frame's parent already exists, so nothing can point back at it yet,
     * and every later revision of a link goes through [acceptableParent], which refuses exactly the
     * links that would close a cycle.
     */
    private fun ScopeFrame.encloses(other: ScopeFrame): Boolean =
        generateSequence(other) { it.parent }.any { it === this }

    private fun ScopeFrame.depth(): Int {
        var depth = 0
        var ancestor = parent
        while (ancestor != null) {
            depth++
            ancestor = ancestor.parent
        }
        return depth
    }
}

/**
 * One pushed contribution to a [ScopeStack]. Opaque to callers; they hold a [ScopeHandle].
 *
 * Contents are mutable so [ScopeStack.update] can revise a frame without moving it (see there);
 * mutated only from the main thread, and every mutation republishes an immutable [AmbientContext].
 * [parent] records the frame's enclosing frame for the scope-lineage resolution in
 * [ScopeStack.resolveScope]; it is revisable (a frame can be reparented in place — see
 * [ScopeStack.reparent]) rather than fixed, so a relocated subtree does not keep a stale lineage.
 */
internal class ScopeFrame(
    var scope: JsonObject,
    var screen: String?,
    var section: String?,
    var parent: ScopeFrame? = null,
    /** See [ScopeStack.setScreenMasked]: this frame declares "no screen here" over its own [screen]. */
    var maskScreen: Boolean = false,
    /** See [ScopeStack.setActive]: whether this frame takes part in resolution at all. */
    var active: Boolean = true,
    /** Which of [ScopeStack.push] / [ScopeStack.pushSurface] made it. */
    val kind: FrameKind = FrameKind.Declaration,
) {
    /** The visit of [screen] this frame is in, if a `Screen Viewed` started one. See [ScopeStack.startVisit]. */
    var screenViewId: String? = null

    /** The screen [screenViewId]'s visit is of. See [ScopeStack.startVisit]. */
    var visitScreen: String? = null

    /** See [ScopeStack.pushSurface]. */
    val boundary: Boolean get() = kind == FrameKind.Surface
}

/** What a [ScopeFrame] is, named by the push that created it. */
internal enum class FrameKind {
    /** [ScopeStack.push]: a declaration — scope, a screen, a section, or a mask. */
    Declaration,

    /** [ScopeStack.pushSurface]: an attribution boundary. */
    Surface,
}

/**
 * An opaque token identifying a pushed frame: pass it to [ScopeStack.update], [ScopeStack.remove] and
 * the origin-taking [ScopeStack.current], or as the `parent` of a [ScopeStack.push].
 */
public class ScopeHandle internal constructor(internal val frame: ScopeFrame)

/**
 * An immutable snapshot of a [ScopeStack]: the accumulated [scope] defaults plus the effective
 * [screen] / [section]. Use [enrich] to apply it to an event's properties.
 */
public class AmbientContext internal constructor(
    public val scope: JsonObject,
    public val screen: String?,
    public val section: String?,
    /**
     * Whether a masked frame ([ScopeStack.setScreenMasked]) is what left [screen] null — i.e. the
     * surface on display *asserts* it has no screen, rather than simply never having named one.
     *
     * Both cases read as `screen == null`, and Autograph's own pipelines treat them the same way:
     * they report no screen, and never substitute one from elsewhere. The distinction is kept
     * for a pipeline that holds a screen name from another source and has to decide whether the
     * silence is an absence it may fill or an assertion it must respect — a mask is the latter, and
     * filling it reinstates the screen the user just left ([ScopeStack.setScreenMasked]).
     *
     * It is deliberately *not* a signal about history. `autograph-compose`'s tap observer once fell
     * back to [ScreenHistory.lastScreen] here and gated the fallback on this flag; the fallback is
     * gone. History records what has been *seen* and outlives it by design, so it cannot answer what
     * is on display, masked or not — every declaration in `autograph-compose` pushes a frame instead
     * (`TrackedScreen`, a bare `TrackScreenView`, and `NavController.TrackScreenViews` all do).
     *
     * `@AutographInternalApi`: it reports the mask, which only Autograph's own pipelines raise. Not a
     * supported API for library users.
     */
    @property:AutographInternalApi
    public val screenMasked: Boolean,
    /**
     * The visit of [screen] this context belongs to (#242): the id the `Screen Viewed` that started
     * the visit carried, for Autograph's capture pipelines to attach to the events they capture
     * during it. It comes from the frame that names [screen], so it is never another screen's.
     *
     * Null when that frame has no visit (no `Screen Viewed` was emitted through this stack for it —
     * an Android screen re-created by a configuration change, say), when [screen] is
     * null, and when two surfaces on display each name a screen and branch away from each other, so
     * this context cannot tell which visit it is in. A null here never stops [screen] from being
     * reported.
     *
     * Not written by [enrich]: it is event metadata, not a property.
     */
    public val screenViewId: String?,
) {
    /**
     * Returns [properties] enriched with this context: [scope] merged underneath (so an explicit
     * property in [properties] wins over a scope default), then [screen] / [section] written on top
     * under those reserved keys (overwriting any same-named entry) — the same precedence the Compose
     * path applies via its scope decorator and `withScreenContext`.
     */
    public fun enrich(properties: Map<String, JsonElement>): JsonObject {
        // A scope never supplies event metadata: only the emit site's own entry under the reserved key counts.
        var result = if (scope.isEmpty()) properties.asJsonObject() else JsonObject(scope - RESERVED_METADATA_KEY + properties)
        if (screen != null) result = JsonObject(result + ("screen" to JsonPrimitive(screen)))
        if (section != null) result = JsonObject(result + ("section" to JsonPrimitive(section)))
        return result
    }

    internal companion object {
        val Empty: AmbientContext = AmbientContext(EmptyJsonObject, null, null, screenMasked = false, screenViewId = null)
    }
}
