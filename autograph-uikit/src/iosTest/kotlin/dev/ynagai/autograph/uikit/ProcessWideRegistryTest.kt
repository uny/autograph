package dev.ynagai.autograph.uikit

import dev.ynagai.autograph.AutographInternalApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSMapTable
import platform.Foundation.NSNumber
import platform.Foundation.NSThread
import platform.Foundation.NSValue
import platform.Foundation.numberWithInt
import platform.UIKit.UIEdgeInsetsMake
import platform.UIKit.UIView
import platform.UIKit.valueWithUIEdgeInsets
import platform.darwin.NSObject

/**
 * Pins what another copy of this module relies on (see [processWideTable]): the keys, and the Foundation
 * types in the tables. Each test plays the other copy with Foundation calls only, so changing the key or
 * the layout fails here. That two real frameworks agree is checked by sample-ios's `IgnoreSampleUITests`.
 */
@OptIn(ExperimentalForeignApi::class, AutographInternalApi::class)
class ProcessWideRegistryTest {

    private fun table(key: String): NSMapTable =
        NSThread.mainThread.threadDictionary.objectForKey(key) as NSMapTable

    /** The tables outlive a test, so a failed assertion must not leave an exclusion for the next one. */
    @AfterTest
    fun clearTables() {
        val tables = NSThread.mainThread.threadDictionary
        tables.removeObjectForKey("test.table")
        for (key in listOf("dev.ynagai.autograph.ignoredBounds", "dev.ynagai.autograph.ignoredViews")) {
            (tables.objectForKey(key) as NSMapTable?)?.removeAllObjects()
        }
    }

    @Test
    fun theSameKeyGivesTheSameTable() {
        val created = processWideTable("test.table", WeakViewRegistry::newTable)
        created.setObject(NSNumber.numberWithInt(1), forKey = created)
        assertEquals(1uL, processWideTable("test.table") { error("created twice") }.count)
    }

    @Test
    fun aRegionStoredByAnotherCopyIsExcluded() {
        val point = AxPoint(15f, 15f)
        assertFalse(AutographIgnoredBounds.contains(point), "precondition")
        val token = NSObject()
        val regions = table("dev.ynagai.autograph.ignoredBounds")

        regions.setObject(NSValue.valueWithUIEdgeInsets(UIEdgeInsetsMake(top = 10.0, left = 10.0, bottom = 20.0, right = 20.0)), forKey = token)
        assertTrue(AutographIgnoredBounds.contains(point))
        assertFalse(AutographIgnoredBounds.contains(AxPoint(25f, 15f)), "outside the region")

        regions.removeObjectForKey(token)
        assertFalse(AutographIgnoredBounds.contains(point))
    }

    @Test
    fun aRegionStoredHereIsReadableByAnotherCopy() {
        assertFalse(AutographIgnoredBounds.contains(AxPoint(0f, 0f)), "precondition")
        val registration = registerAutographIgnoredBounds()
        val regions = table("dev.ynagai.autograph.ignoredBounds")
        val before = regions.count

        registration.update(1f, 2f, 4f, 8f)

        assertEquals(before + 1u, regions.count)
        val stored = regions.objectEnumerator()?.let { rects -> generateSequence { rects.nextObject() }.toList() }.orEmpty()
        assertTrue(NSValue.valueWithUIEdgeInsets(UIEdgeInsetsMake(top = 2.0, left = 1.0, bottom = 8.0, right = 4.0)) in stored)
        registration.unregister()
        assertEquals(before, regions.count)

        registration.update(1f, 2f, 4f, 8f)
        assertEquals(before, regions.count, "an update after unregister must not bring the region back")
    }

    @Test
    fun anUnboundedRegionExcludesEveryPoint() {
        val registration = registerAutographIgnoredBounds()
        registration.update(
            left = Float.NEGATIVE_INFINITY,
            top = Float.NEGATIVE_INFINITY,
            right = Float.POSITIVE_INFINITY,
            bottom = Float.POSITIVE_INFINITY,
        )
        assertTrue(AutographIgnoredBounds.contains(AxPoint(15f, 15f)))
    }

    @Test
    fun aViewCountedByAnotherCopyIsExcludedUntilBothReleaseIt() {
        val view = UIView()
        assertFalse(AutographIgnoredViews.contains(view), "precondition")
        val views = table("dev.ynagai.autograph.ignoredViews")

        views.setObject(NSNumber.numberWithInt(1), forKey = view)
        assertTrue(AutographIgnoredViews.contains(view))

        val here = registerAutographIgnoredView(view)
        here.unregister()
        assertTrue(AutographIgnoredViews.contains(view), "the other copy still excludes it")

        views.removeObjectForKey(view)
        assertFalse(AutographIgnoredViews.contains(view))
    }
}
