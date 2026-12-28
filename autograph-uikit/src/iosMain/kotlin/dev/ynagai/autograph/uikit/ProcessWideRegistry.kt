@file:OptIn(BetaInteropApi::class)

package dev.ynagai.autograph.uikit

import kotlinx.cinterop.BetaInteropApi
import platform.Foundation.NSMapTable
import platform.Foundation.NSString
import platform.Foundation.NSThread
import platform.Foundation.create

/**
 * The one table stored under [key] for the whole process, created by the first caller.
 *
 * A Kotlin `object` is one per *framework*, not one per process: Kotlin/Native embeds a copy of this
 * module in every framework that uses it. An app that builds its own Kotlin framework and also links the
 * `AutographUI` Swift product has two copies, and `.autographIgnore()` registers through one while the
 * app's tap capture reads the other. With a registry per copy the opt-out failed open, with nothing
 * logged (#345). The main thread's dictionary is shared by every copy, so both reach the same table.
 *
 * **The key and the table's contents are a contract between library versions.** The two copies can come
 * from different releases. Store only Foundation and UIKit objects, never a Kotlin one (each copy has its
 * own class for it). If a table ever needs a different layout, give it a new key and keep the old table
 * working beside it for the rest of the major version (ADR 0001 §4).
 *
 * Main thread only, like the tap pipeline that reads these tables.
 */
internal fun processWideTable(key: String, create: () -> NSMapTable): NSMapTable {
    val shared = NSThread.mainThread.threadDictionary
    (shared.objectForKey(key) as? NSMapTable)?.let { return it }
    return create().also { shared.setObject(it, forKey = NSString.create(string = key)) }
}
