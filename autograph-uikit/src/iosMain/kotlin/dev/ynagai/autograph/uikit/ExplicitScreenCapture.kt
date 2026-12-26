@file:OptIn(AutographInternalApi::class)

package dev.ynagai.autograph.uikit

import dev.ynagai.autograph.Tracker
import dev.ynagai.autograph.AutographInternalApi
import dev.ynagai.autograph.context.ScopeHandle
import dev.ynagai.autograph.context.ScopeStack
import dev.ynagai.autograph.context.emitScreenView
import dev.ynagai.autograph.context.emitStartedScreenView
import dev.ynagai.autograph.context.endScreenVisit
import dev.ynagai.autograph.context.startScreenVisit

/**
 * Reports **SwiftUI** screen views that the UIKit `viewDidAppear:` swizzle
 * ([installAutographNativeScreenCapture]) cannot see.
 *
 * The controllers SwiftUI hosts its content in belong to *system* bundles, which the swizzle's filter
 * excludes, and none of them names a screen. So SwiftUI screens name themselves explicitly, with the
 * `.autographScreen` modifier shipped by the `AutographUI` Swift product.
 *
 * ## Arriving and being viewed are two signals
 *
 * SwiftUI's `onAppear` says that a screen is arriving, not that the user sees it: it also fires for a
 * screen a deep link covers in the same update, for every screen of a multi-level push, and for the
 * screen beneath a back swipe that is then cancelled. And a covered screen that is uncovered later gets
 * no second `onAppear` (#358). So the modifier calls [entering] on `onAppear` and
 * [AutographScreenView.setViewed] when UIKit reports the screen on display, which is what records it.
 *
 * Code that knows a screen is on display when it calls can use [appeared], which does both at once.
 *
 * ## Sharing with the rest of the pipeline
 *
 * Hand this the **same** [ScopeStack] given to `AutographProvider` and to
 * [installAutographNativeScreenCapture]/[installAutographNativeTapCapture] in a hybrid app: one stack
 * is what lets a SwiftUI screen become the `previous_screen` of the next UIKit/Compose screen, and lets
 * autocaptured taps on the SwiftUI screen carry it. There is no global sink here — sharing is exactly
 * "pass the same stack", nothing more, so a pure-SwiftUI app pays for no UIKit swizzle.
 *
 * ## Threading
 *
 * Main thread only — it is driven from SwiftUI and UIKit appearance callbacks and touches [ScopeStack].
 */
public class AutographScreenCapture(
    private val tracker: Tracker,
    private val scopeStack: ScopeStack,
) {

    // The screens reported by [entering] that have not left, for [AutographScreenView.setViewed].
    private val entered = mutableListOf<AutographScreenView>()

    /**
     * Reports that a screen named [name] appeared: pushes a screen frame onto the stack and emits a
     * `Screen Viewed` carrying the screen it replaced as `previous_screen` and the scope resolved from
     * the new frame — the same read a native tap on this screen uses, so a hand-pushed root and a
     * scope under the shared Compose provider reach it, and sibling scopes the stack cannot choose
     * between drop. Keep the returned [AutographScreenView] and call
     * [AutographScreenView.disappeared] when the screen leaves.
     *
     * A tracker failure is **never** allowed to escape into the SwiftUI `onAppear` caller — a Kotlin
     * exception unwinding into Swift with no `@Throws` crashes the app. The pushed frame stays
     * regardless of whether the emit succeeded (a screen's taps carry it even if its `Screen Viewed`
     * emit threw), exactly as the UIKit swizzle keeps its frame independent of emit success; it is
     * removed by [AutographScreenView.disappeared]. Screen history is not rolled back on failure —
     * `record` already ran, and whether the tracker actually delivered the event is unobservable, so
     * "un-recording" would only trade one inconsistency for another. This mirrors the swizzle.
     */
    public fun appeared(name: String): AutographScreenView {
        val handle = scopeStack.push(screen = name)
        try {
            scopeStack.emitScreenView(tracker, name, origin = handle)
        } catch (_: Throwable) {
        }
        return AutographScreenView(tracker, scopeStack, handle, name, entered, isViewed = true)
    }

    /**
     * Reports that a screen named [name] is arriving: pushes a screen frame onto the stack, so events
     * captured from here on carry the screen, but records no `Screen Viewed`. The first
     * [AutographScreenView.setViewed] does that, in the same visit; a screen that leaves before it is
     * never recorded.
     *
     * Call [AutographScreenView.disappeared] when the screen leaves. Never throws into the SwiftUI caller.
     */
    public fun entering(name: String): AutographScreenView {
        val handle = scopeStack.push(screen = name)
        try {
            scopeStack.startScreenVisit(handle)
        } catch (_: Throwable) {
        }
        return AutographScreenView(tracker, scopeStack, handle, name, entered, isViewed = false).also { entered.add(it) }
    }
}

/**
 * A live SwiftUI screen, returned by [AutographScreenCapture.entering] and
 * [AutographScreenCapture.appeared]: its frame on the stack, until [disappeared].
 *
 * Main thread only. No member throws into its caller, and each is a no-op after [disappeared].
 */
public class AutographScreenView internal constructor(
    private val tracker: Tracker,
    scopeStack: ScopeStack,
    handle: ScopeHandle,
    private var name: String,
    private val entered: MutableList<AutographScreenView>,
    private var isViewed: Boolean,
) {

    // The nullable pair IS the active/inactive state: cleared on the first [disappeared] so a second
    // call — or one after a reconcile already retired this view — is a no-op rather than a
    // remove-of-an-already-removed handle.
    private var scopeStack: ScopeStack? = scopeStack
    private var handle: ScopeHandle? = handle

    /**
     * Reports whether the screen is on display. Each change to `true` is one view of the screen and
     * records one `Screen Viewed`. `false` ends that view: the screen no longer names events, and keeps
     * its place on the stack for the next `true`, until [disappeared]. Passing the value it already has
     * does nothing.
     */
    public fun setViewed(viewed: Boolean) {
        val stack = scopeStack ?: return
        val frame = handle ?: return
        if (viewed == isViewed) return
        isViewed = viewed
        try {
            if (viewed) {
                stack.setActive(frame, true)
                // A deep link leaves the screens beneath mounted without the user having seen them, and
                // SwiftUI can push their frames after this one. Switched off, not reordered: moving this
                // frame to the top would put it over a Compose screen declared inside this one.
                stack.setActive(entered.filter { !it.isViewed }.mapNotNull { it.handle }, false)
                stack.emitStartedScreenView(tracker, name, origin = frame)
            } else {
                stack.endScreenVisit(frame)
                // The screen that replaces it may already have been viewed, and so not switch this one off.
                stack.setActive(frame, false)
            }
        } catch (_: Throwable) {
        }
    }

    /**
     * Gives the screen a new [name] without it leaving: a new visit, recorded right away if the screen is
     * on display and by the next [setViewed] otherwise. The frame keeps its place, so a sheet over this
     * screen still names the taps on it.
     */
    public fun renamed(name: String) {
        val stack = scopeStack ?: return
        val frame = handle ?: return
        if (name == this.name) return
        this.name = name
        try {
            stack.update(frame, screen = name)
            stack.startScreenVisit(frame)
            if (isViewed) stack.emitStartedScreenView(tracker, name, origin = frame)
        } catch (_: Throwable) {
        }
    }

    /**
     * Removes this screen's frame from the stack. Idempotent — safe to call more than once, and a
     * no-op once already removed. Never throws into the SwiftUI `onDisappear` caller.
     */
    public fun disappeared() {
        val stack = scopeStack ?: return
        val frame = handle ?: return
        scopeStack = null
        handle = null
        entered.remove(this)
        try {
            stack.remove(frame)
        } catch (_: Throwable) {
            // ScopeStack.remove makes no exception-safety promise (its recompute could throw); swallow
            // so cleanup never crashes the onDisappear caller. A rare, documented limitation.
        }
    }
}
