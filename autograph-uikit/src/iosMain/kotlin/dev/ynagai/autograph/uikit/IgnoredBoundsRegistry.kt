@file:OptIn(AutographInternalApi::class, ExperimentalForeignApi::class)

package dev.ynagai.autograph.uikit

import dev.ynagai.autograph.AutographInternalApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSMapTable
import platform.Foundation.NSMapTableObjectPointerPersonality
import platform.Foundation.NSMapTableStrongMemory
import platform.Foundation.NSValue
import platform.UIKit.CGRectValue
import platform.UIKit.valueWithCGRect
import platform.darwin.NSObject

/**
 * Window-space regions a developer has excluded from native tap autocapture by POSITION rather than by
 * view. [resolveNativeTapTargetByHitTest] already holds the tap's window-pixel position, so it vetoes a tap that
 * falls in any registered region — no dependency on the view hierarchy, hit-testing, or the accessibility
 * walk.
 *
 * This is the SwiftUI counterpart of [AutographIgnoredViews] (which excludes by UIView, right for UIKit
 * where the excluded thing IS a view). A SwiftUI view is not UIView-backed, and a background marker view
 * would either intercept touches (breaking the content) or perturb tap resolution without actually being
 * the registry's doing; a `GeometryReader` reports the content's window frame with no extra hittable
 * view, so exclusion here is purely positional. Rects are in **window pixels** (points × screen scale),
 * the same space as [resolveNativeTapTargetByHitTest]'s `positionInWindowPx`.
 *
 * Process-wide, so a region registered through one Kotlin framework holds for a tap capture installed
 * through another (see [processWideTable]).
 *
 * **Main thread only**, like the tap pipeline it feeds.
 */
internal object AutographIgnoredBounds {

    // Maps a registration's token (strong, by pointer) to its rectangle, an `NSValue` holding a `CGRect` in
    // window pixels. A registration that excludes nothing for now has no entry.
    private val regions = processWideTable("dev.ynagai.autograph.ignoredBounds") {
        NSMapTable.mapTableWithKeyOptions(
            keyOptions = NSMapTableStrongMemory or NSMapTableObjectPointerPersonality,
            valueOptions = NSMapTableStrongMemory,
        )
    }

    fun set(token: NSObject, rect: AxRect) {
        val value = NSValue.valueWithCGRect(
            CGRectMake(
                rect.left.toDouble(),
                rect.top.toDouble(),
                rect.right.toDouble() - rect.left,
                rect.bottom.toDouble() - rect.top,
            ),
        )
        regions.setObject(value, forKey = token)
    }

    fun remove(token: NSObject) {
        regions.removeObjectForKey(token)
    }

    /** Whether [point] (window pixels) falls in any currently-registered excluded region. */
    fun contains(point: AxPoint): Boolean {
        val rects = regions.objectEnumerator() ?: return false
        while (true) {
            val value = rects.nextObject() as? NSValue ?: return false
            val rect = value.CGRectValue.useContents {
                AxRect(
                    left = origin.x.toFloat(),
                    top = origin.y.toFloat(),
                    right = (origin.x + size.width).toFloat(),
                    bottom = (origin.y + size.height).toFloat(),
                )
            }
            if (rect.contains(point)) return true
        }
    }
}

/**
 * Excludes a rectangular region of the window from native tap autocapture — the mechanism behind
 * SwiftUI's `.autographIgnore()`. Keep it and [update] its rect as the content moves (scroll, layout),
 * then [unregister] when the content leaves. A **privacy** control; only ambient autocapture is
 * suppressed. **Main thread only.**
 */
public class AutographIgnoredBoundsRegistration internal constructor() {

    // Identifies this registration in the shared table. Null once unregistered.
    private var token: NSObject? = NSObject()

    /** Updates the excluded region to [left]/[top]/[right]/[bottom] in window pixels. */
    public fun update(left: Float, top: Float, right: Float, bottom: Float) {
        token?.let { AutographIgnoredBounds.set(it, AxRect(left, top, right, bottom)) }
    }

    /**
     * Excludes nothing for now, while STAYING registered — for content that is momentarily off-layout
     * (collapsed to zero size, hidden) but still on-window, so a later [update] revives it. Distinct from
     * [unregister], which removes the entry entirely (used only when the content leaves the window). Not
     * the same as [update]-ing an empty rect: a zero-size `AxRect` still sits at a point and would deafen
     * a tap there, whereas no rect matches nothing. Idempotent.
     */
    public fun clear() {
        token?.let(AutographIgnoredBounds::remove)
    }

    /** Stops excluding this region. Idempotent. */
    public fun unregister() {
        clear()
        token = null
    }
}

/** Starts a window-region exclusion; call [AutographIgnoredBoundsRegistration.update] to set its rect. */
public fun registerAutographIgnoredBounds(): AutographIgnoredBoundsRegistration =
    AutographIgnoredBoundsRegistration()
