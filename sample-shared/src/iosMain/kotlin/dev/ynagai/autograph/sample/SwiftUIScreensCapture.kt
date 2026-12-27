package dev.ynagai.autograph.sample

import dev.ynagai.autograph.context.ScopeStack
import dev.ynagai.autograph.uikit.AutographElementCapture
import dev.ynagai.autograph.uikit.AutographScreenCapture

/**
 * The captures the SwiftUI-screens sample hands to the shipped `AutographUI` product, as an app with its
 * own Kotlin framework does: they are `sample_shared` types, while `AutographUI` is built against
 * `Autograph.xcframework` (#345). One tracker and one [ScopeStack] back both, so a click carries the
 * screen that `.autographScreen` reported.
 *
 * [onScreenLog] receives the cumulative `name:previous_screen` log and [onClick] the last click's target
 * and screen, for the XCUITest to read. SwiftUI screens name themselves because the UIKit `viewDidAppear:`
 * swizzle can't see them: each is one system-bundle `UIHostingController`, and `NavigationStack` swaps
 * destinations inside it.
 */
public class SwiftUIScreensCaptures(
    onScreenLog: (log: String) -> Unit,
    onClick: (target: String, screen: String) -> Unit,
) {
    private var log = noEventYet
    private val scopeStack = ScopeStack()
    private val tracker = LoggingTracker(
        onScreen = { name, properties ->
            log = appendScreenLog(log, name, properties.reservedOrNone("previous_screen"))
            onScreenLog(log)
        },
        onTrack = { _, properties, target -> onClick(targetOrNoTarget(target), properties.reservedOrNone("screen")) },
    )

    public val screenCapture: AutographScreenCapture = AutographScreenCapture(tracker, scopeStack)
    /** Another capture on the same stack, for a swap. */
    public val otherScreenCapture: AutographScreenCapture = AutographScreenCapture(tracker, scopeStack)
    public val elementCapture: AutographElementCapture = AutographElementCapture(tracker, scopeStack)
}
