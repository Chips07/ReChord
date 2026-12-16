package com.music.bitchord.playback.smart

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal actual object AnalysisFiles {
    actual fun read(path: String): String? = File(path).takeIf { it.exists() }?.readText()

    actual fun writeAtomically(directory: String, name: String, text: String) {
        val dir = File(directory).apply { mkdirs() }
        val file = File(dir, name)
        val temporary = File(dir, "$name.tmp")
        try {
            temporary.writeText(text)
            moveInto(temporary, file)
        } finally {
            // A no-op once the move has taken it.
            temporary.delete()
        }
    }

    /**
     * Not `File.renameTo`: on Windows that fails outright when the destination exists, so
     * re-analysing a track would quietly leave the old entry in place.
     */
    private fun moveInto(temporary: File, file: File) {
        try {
            Files.move(
                temporary.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    actual fun delete(path: String) {
        File(path).delete()
    }

    actual fun list(directory: String): List<Pair<String, Long>> =
        File(directory).listFiles()?.map { it.path to it.lastModified() }.orEmpty()
}
