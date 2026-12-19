package com.music.bitchord.desktop

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * One desktop process at a time. Every process reads the shared preference node once and then
 * rewrites whole keys (downloads, likes, playlists, queue) from its own memory, so a second one
 * running beside it — the installed app hidden in the tray and a dev run, say — silently erases
 * what the other saved.
 */
internal object DesktopSingleInstance {

    /** Held for the life of the process; the OS lets go of it on exit or crash. */
    private val held = mutableListOf<FileLock>()

    /**
     * True when this process now owns [dir]; [onFocus] then runs each time a later launch asks for
     * the window. False when another process owns it: that one has been asked to come forward.
     */
    fun claim(dir: Path, onFocus: () -> Unit): Boolean {
        val lock = try {
            Files.createDirectories(dir)
            val channel = FileChannel.open(dir.resolve("instance.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
            val lock = try {
                channel.tryLock()
            } catch (_: OverlappingFileLockException) {
                null
            }
            if (lock == null) channel.close()
            lock
        } catch (e: Exception) {
            // ponytail: no lock file means no guard; starting unguarded beats not starting at all.
            DesktopTrackLog.log("single-instance lock unavailable, starting anyway: ${e.message}")
            return true
        }
        if (lock == null) {
            knock(dir)
            return false
        }
        held += lock
        // Only the window coming forward depends on this; the lock above already keeps a second
        // launch out.
        runCatching {
            val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
            // Its own file: a Windows lock is mandatory, so the locked file itself could not be read.
            Files.writeString(dir.resolve("instance.port"), server.localPort.toString())
            Thread({
                runCatching {
                    while (true) {
                        server.accept().close()
                        runCatching(onFocus)
                    }
                }
            }, "rechord-single-instance").apply { isDaemon = true }.start()
        }.onFailure { DesktopTrackLog.log("a second launch will not bring this window forward: ${it.message}") }
        return true
    }

    private fun knock(dir: Path) {
        runCatching {
            val port = Files.readString(dir.resolve("instance.port")).trim().toInt()
            Socket().use { it.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 1_000) }
        }.onFailure { DesktopTrackLog.log("could not reach the running ReChord: ${it.message}") }
    }
}
