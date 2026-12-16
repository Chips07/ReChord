package com.music.bitchord.desktop

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Collections
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

/**
 * A download survives a server that drops connections part-way, the way YouTube's did with one
 * open-ended request ("Connection reset" near the end): every range is bounded, and a range that
 * drops is asked for again from where it stopped.
 */
class DesktopChunkedDownloadTest {

    @Test
    fun droppedRangesAreResumedAndTheFileIsWhole() = runBlocking {
        val payload = Random(7).nextBytes(5 * 1024 * 1024 + 12_345)
        val ranges = Collections.synchronizedList(mutableListOf<String>())
        val dropped = Collections.synchronizedSet(mutableSetOf<Long>())
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/audio") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range").orEmpty()
            ranges += range
            val start = range.substringAfter("bytes=").substringBefore('-').toLong()
            val end = range.substringAfter('-').toLongOrNull()?.coerceAtMost(payload.size - 1L) ?: (payload.size - 1L)
            val length = (end - start + 1).toInt()
            exchange.responseHeaders.add("Content-Range", "bytes $start-$end/${payload.size}")
            exchange.sendResponseHeaders(206, length.toLong())
            exchange.responseBody.use { body ->
                // The first time each range is asked for, half of it arrives and the line drops.
                val cut = if (dropped.add(start)) length / 2 else length
                body.write(payload, start.toInt(), cut)
            }
            exchange.close()
        }
        server.start()
        val file = Files.createTempFile("rechord-chunked", ".part")
        try {
            Files.deleteIfExists(file)
            DesktopDownloadManager.fetchInChunks(
                url = "http://127.0.0.1:${server.address.port}/audio",
                headers = emptyMap(),
                file = file,
                onProgress = { _, _ -> },
            )
            assertContentEquals(payload, Files.readAllBytes(file))
            assertTrue(ranges.isNotEmpty() && ranges.all { Regex("bytes=\\d+-\\d+").matches(it) }, "unbounded range in $ranges")
        } finally {
            server.stop(0)
            Files.deleteIfExists(file)
        }
    }

    /**
     * A source that sends half of every bounded range it promised and closes the line (what one
     * did in the app: 1 MB of each 2 MB, then halves at the tail down to a byte it never sent),
     * but finishes an open-ended request.
     */
    @Test
    fun aServerThatSendsHalfOfEveryRangeStillGivesTheWholeFile() = runBlocking {
        val payload = Random(11).nextBytes(3 * 1024 * 1024 + 777)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/audio") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range").orEmpty()
            val start = range.substringAfter("bytes=").substringBefore('-').toLong()
            val bounded = range.substringAfter('-').isNotEmpty()
            val end = range.substringAfter('-').toLongOrNull()?.coerceAtMost(payload.size - 1L) ?: (payload.size - 1L)
            val length = (end - start + 1).toInt()
            exchange.responseHeaders.add("Content-Range", "bytes $start-$end/${payload.size}")
            exchange.sendResponseHeaders(206, length.toLong())
            exchange.responseBody.use { body ->
                body.write(payload, start.toInt(), if (bounded) length / 2 else length)
            }
            exchange.close()
        }
        server.start()
        val file = Files.createTempFile("rechord-half", ".part")
        try {
            Files.deleteIfExists(file)
            DesktopDownloadManager.fetchInChunks(
                url = "http://127.0.0.1:${server.address.port}/audio",
                headers = emptyMap(),
                file = file,
                onProgress = { _, _ -> },
            )
            assertContentEquals(payload, Files.readAllBytes(file))
        } finally {
            server.stop(0)
            Files.deleteIfExists(file)
        }
    }
}
