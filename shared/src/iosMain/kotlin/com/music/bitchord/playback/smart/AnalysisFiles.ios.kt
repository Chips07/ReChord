@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.music.bitchord.playback.smart

import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.writeToFile

internal actual object AnalysisFiles {
    private val files get() = NSFileManager.defaultManager

    actual fun read(path: String): String? = NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null)

    /** NSString's atomic write is itself a temporary file renamed over the old one. */
    actual fun writeAtomically(directory: String, name: String, text: String) {
        files.createDirectoryAtPath(directory, withIntermediateDirectories = true, attributes = null, error = null)
        @Suppress("CAST_NEVER_SUCCEEDS")
        val ok = (text as NSString).writeToFile("$directory/$name", atomically = true, encoding = NSUTF8StringEncoding, error = null)
        check(ok) { "could not write $name" }
    }

    actual fun delete(path: String) {
        files.removeItemAtPath(path, error = null)
    }

    actual fun list(directory: String): List<Pair<String, Long>> =
        (files.contentsOfDirectoryAtPath(directory, error = null) ?: emptyList<Any>()).map { name ->
            val path = "$directory/$name"
            val modified = (files.attributesOfItemAtPath(path, error = null)?.get(NSFileModificationDate) as? NSDate)
                ?.timeIntervalSince1970 ?: 0.0
            path to (modified * 1000).toLong()
        }
}
