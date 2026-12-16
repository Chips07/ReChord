package com.music.bitchord.data

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.util.Locale

/**
 * Pure-Kotlin, zero-IPC binary header tag reader for high-speed indexing of
 * large audiophile libraries (FLAC, MP3/ID3v2, DSF, WAV, AIFF).
 *
 * Reading the first few kilobytes directly avoids spawning Android's
 * `MediaMetadataRetriever` binder IPC per file (~0.2 ms vs 15–40 ms per file).
 * Callers fall back to `MediaMetadataRetriever` when this returns null or
 * misses required fields (e.g. M4A/MP4/WV/APE or video-track verification).
 */
object FastAudioTagReader {

    data class FastTags(
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val albumArtist: String? = null,
        val durationMs: Long? = null,
        val trackNumber: Int? = null,
        val discNumber: Int? = null,
        val sampleRateHz: Int? = null,
        val bitsPerSample: Int? = null,
        val channels: Int? = null,
        val genre: String? = null,
        val year: Int? = null,
        val replayGainTrackDb: Float? = null,
        val replayGainAlbumDb: Float? = null,
        val replayGainTrackPeak: Float? = null,
        val replayGainAlbumPeak: Float? = null,
    )

    private val LOSSLESS_EXTENSIONS = setOf("flac", "wav", "aiff", "aif", "wv", "ape", "alac", "dsf", "dff")
    private val DSD_EXTENSIONS = setOf("dsf", "dff")

    /**
     * Hi-Res rule: lossless format AND (bit depth > 16-bit OR sample rate > 44.1 kHz).
     * DSD (`dsf`/`dff`) is always Hi-Res. Lossy formats never get the badge.
     */
    fun isHiResAudio(extension: String?, sampleRateHz: Int?, bitsPerSample: Int?): Boolean {
        val ext = extension?.lowercase(Locale.ROOT)?.trimStart('.') ?: return false
        if (ext !in LOSSLESS_EXTENSIONS) return false
        if (ext in DSD_EXTENSIONS) return true
        val highBitDepth = bitsPerSample != null && bitsPerSample > 16
        val highSampleRate = sampleRateHz != null && sampleRateHz > 44_100
        return highBitDepth || highSampleRate
    }

    private const val MAX_HEADER_BYTES = 512 * 1024

    fun readFile(file: File): FastTags? {
        val ext = file.extension.lowercase(Locale.ROOT)
        return runCatching {
            when (ext) {
                "flac" -> readFlacFile(file)
                "m4a", "mp4", "alac", "aac" -> readMp4File(file)
                else -> FileInputStream(file).use { fis ->
                    BufferedInputStream(fis, 16 * 1024).use { bis ->
                        readStream(bis, ext, file.length())
                    }
                }
            }
        }.getOrNull()
    }

    fun readStream(stream: InputStream, extension: String, fileSize: Long = -1L): FastTags? {
        val ext = extension.lowercase(Locale.ROOT)
        return when (ext) {
            "flac" -> readFlac(stream)
            "mp3" -> readId3v2(stream)
            "dsf" -> readDsf(stream, fileSize)
            "wav" -> readWav(stream)
            "aiff", "aif" -> readAiff(stream)
            "ogg", "oga", "opus" -> readOgg(stream)
            "m4a", "mp4", "alac", "aac" -> readMp4(stream)
            else -> null
        }
    }

    /**
     * Fast pure-Kotlin embedded cover art extraction for FLAC (`PICTURE` block
     * type 6) and MP3 (`ID3v2 APIC` frame), avoiding heavy `MediaMetadataRetriever`
     * binder IPC during background thumbnail caching and fast list scrolling.
     */
    fun readEmbeddedPictureFile(file: File, maxBytes: Int = 16 * 1024 * 1024): ByteArray? {
        val ext = file.extension.lowercase(Locale.ROOT)
        if (ext != "flac" && ext != "mp3") return null
        return runCatching {
            FileInputStream(file).use { fis ->
                BufferedInputStream(fis, 32 * 1024).use { bis ->
                    readEmbeddedPictureStream(bis, ext, maxBytes)
                }
            }
        }.getOrNull()
    }

    fun readEmbeddedPictureStream(
        stream: InputStream,
        extension: String,
        maxBytes: Int = 16 * 1024 * 1024,
    ): ByteArray? = when (extension.lowercase(Locale.ROOT)) {
        "flac" -> readFlacPicture(stream, maxBytes)
        "mp3" -> readId3v2Picture(stream, maxBytes)
        else -> null
    }

    private fun readFlacPicture(stream: InputStream, maxBytes: Int): ByteArray? {
        val magic = readExact(stream, 4) ?: return null
        if (magic[0] != 'f'.code.toByte() || magic[1] != 'L'.code.toByte() ||
            magic[2] != 'a'.code.toByte() || magic[3] != 'C'.code.toByte()
        ) return null

        var totalWalked = 4L
        val maxWalk = maxBytes.toLong() + 2L * 1024 * 1024
        while (totalWalked < maxWalk) {
            val blockHeader = readExact(stream, 4) ?: return null
            totalWalked += 4
            val isLast = (blockHeader[0].toInt() and 0x80) != 0
            val blockType = blockHeader[0].toInt() and 0x7F
            val length = ((blockHeader[1].toInt() and 0xFF) shl 16) or
                ((blockHeader[2].toInt() and 0xFF) shl 8) or
                (blockHeader[3].toInt() and 0xFF)

            if (blockType == 6 && length in 32..maxBytes) {
                val payload = readExact(stream, length) ?: return null
                var pos = 4 // picture type
                if (pos + 4 > payload.size) return null
                val mimeLen = be32(payload, pos)
                pos += 4 + mimeLen
                if (mimeLen < 0 || pos + 4 > payload.size) return null
                val descLen = be32(payload, pos)
                pos += 4 + descLen + 16 // desc + width/height/depth/colors
                if (descLen < 0 || pos + 4 > payload.size) return null
                val dataLen = be32(payload, pos)
                pos += 4
                if (dataLen in 1..maxBytes && pos + dataLen <= payload.size) {
                    return payload.copyOfRange(pos, pos + dataLen)
                }
                return null
            } else {
                if (!skipExact(stream, length.toLong())) return null
                totalWalked += length
            }
            if (isLast) break
        }
        return null
    }

    private fun readId3v2Picture(stream: InputStream, maxBytes: Int): ByteArray? {
        val header = readExact(stream, 10) ?: return null
        if (header[0] != 'I'.code.toByte() || header[1] != 'D'.code.toByte() || header[2] != '3'.code.toByte()) {
            return null
        }
        val majorVersion = header[3].toInt() and 0xFF
        if (majorVersion !in 3..4) return null
        val flags = header[5].toInt() and 0xFF
        val tagSize = syncSafe32(header, 6)
        if (tagSize <= 0 || tagSize > maxBytes + 512 * 1024) return null

        var remaining = tagSize
        if ((flags and 0x40) != 0 && remaining >= 4) {
            val extHeader = readExact(stream, 4) ?: return null
            val extSize = if (majorVersion == 4) syncSafe32(extHeader, 0) else be32(extHeader, 0)
            val skipBytes = if (majorVersion == 4) extSize - 4 else extSize
            if (skipBytes > 0 && !skipExact(stream, skipBytes.toLong())) return null
            remaining -= (4 + skipBytes.coerceAtLeast(0))
        }

        while (remaining >= 10) {
            val fh = readExact(stream, 10) ?: return null
            remaining -= 10
            if (fh[0] == 0.toByte()) return null
            val frameId = String(fh, 0, 4, Charsets.ISO_8859_1)
            val frameSize = if (majorVersion == 4) syncSafe32(fh, 4) else be32(fh, 4)
            if (frameSize <= 0 || frameSize > remaining) return null
            if (frameId == "APIC" && frameSize in 16..maxBytes) {
                val payload = readExact(stream, frameSize) ?: return null
                val encoding = payload[0].toInt() and 0xFF
                var pos = 1
                // Null-terminated MIME string (ISO-8859-1)
                while (pos < payload.size && payload[pos] != 0.toByte()) pos++
                pos += 1 // null terminator
                if (pos >= payload.size) return null
                pos += 1 // picture type byte
                // Null-terminated description (1-byte null for ISO-8859-1/UTF-8, 2-byte null for UTF-16)
                if (encoding == 1 || encoding == 2) {
                    while (pos + 1 < payload.size && (payload[pos] != 0.toByte() || payload[pos + 1] != 0.toByte())) {
                        pos += 2
                    }
                    pos += 2
                } else {
                    while (pos < payload.size && payload[pos] != 0.toByte()) pos++
                    pos += 1
                }
                if (pos < payload.size) {
                    val imgLen = payload.size - pos
                    if (imgLen in 1..maxBytes) return payload.copyOfRange(pos, payload.size)
                }
                return null
            } else {
                if (!skipExact(stream, frameSize.toLong())) return null
                remaining -= frameSize
            }
        }
        return null
    }

    // ── FLAC (STREAMINFO + VORBIS_COMMENT) ────────────────────────────────

    internal fun readFlac(stream: InputStream): FastTags? {
        val magic = readExact(stream, 4) ?: return null
        if (magic[0] != 'f'.code.toByte() || magic[1] != 'L'.code.toByte() ||
            magic[2] != 'a'.code.toByte() || magic[3] != 'C'.code.toByte()
        ) return null

        var durationMs: Long? = null
        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var albumArtist: String? = null
        var trackNumber: Int? = null
        var discNumber: Int? = null
        var sampleRateHz: Int? = null
        var bitsPerSample: Int? = null
        var channels: Int? = null
        var genre: String? = null
        var year: Int? = null
        var rgTrackDb: Float? = null
        var rgAlbumDb: Float? = null
        var rgTrackPeak: Float? = null
        var rgAlbumPeak: Float? = null

        var bytesRead = 4
        while (bytesRead < MAX_HEADER_BYTES) {
            val blockHeader = readExact(stream, 4) ?: break
            bytesRead += 4
            val isLast = (blockHeader[0].toInt() and 0x80) != 0
            val blockType = blockHeader[0].toInt() and 0x7F
            val length = ((blockHeader[1].toInt() and 0xFF) shl 16) or
                ((blockHeader[2].toInt() and 0xFF) shl 8) or
                (blockHeader[3].toInt() and 0xFF)

            if (blockType == 0 && length >= 34) {
                // STREAMINFO: bytes 10..17 pack 20-bit sampleRate, 3-bit channels, 5-bit bps, 36-bit totalSamples.
                val payload = readExact(stream, length) ?: break
                bytesRead += length
                val sampleRate = ((payload[10].toInt() and 0xFF) shl 12) or
                    ((payload[11].toInt() and 0xFF) shl 4) or
                    ((payload[12].toInt() and 0xF0) ushr 4)
                val ch = ((payload[12].toInt() and 0x0E) ushr 1) + 1
                val bps = (((payload[12].toInt() and 0x01) shl 4) or ((payload[13].toInt() and 0xF0) ushr 4)) + 1
                val totalSamples = ((payload[13].toLong() and 0x0F) shl 32) or
                    ((payload[14].toLong() and 0xFF) shl 24) or
                    ((payload[15].toLong() and 0xFF) shl 16) or
                    ((payload[16].toLong() and 0xFF) shl 8) or
                    (payload[17].toLong() and 0xFF)
                if (sampleRate > 0) sampleRateHz = sampleRate
                if (bps in 1..64) bitsPerSample = bps
                if (ch in 1..16) channels = ch
                if (sampleRate > 0 && totalSamples > 0) {
                    durationMs = (totalSamples * 1_000L) / sampleRate
                }
            } else if (blockType == 4 && length in 8..MAX_HEADER_BYTES) {
                // VORBIS_COMMENT
                val payload = readExact(stream, length) ?: break
                bytesRead += length
                val comments = parseVorbisComment(payload)
                title = comments["TITLE"] ?: title
                artist = comments["ARTIST"] ?: artist
                album = comments["ALBUM"] ?: album
                albumArtist = comments["ALBUMARTIST"] ?: comments["ALBUM ARTIST"] ?: albumArtist
                trackNumber = parseNumber(comments["TRACKNUMBER"]) ?: trackNumber
                discNumber = parseNumber(comments["DISCNUMBER"]) ?: discNumber
                genre = comments["GENRE"] ?: genre
                year = parseYear(comments["DATE"] ?: comments["YEAR"] ?: comments["ORIGINALDATE"]) ?: year
                rgTrackDb = parseReplayGainDb(comments["REPLAYGAIN_TRACK_GAIN"]) ?: rgTrackDb
                rgAlbumDb = parseReplayGainDb(comments["REPLAYGAIN_ALBUM_GAIN"]) ?: rgAlbumDb
                rgTrackPeak = parseReplayGainPeak(comments["REPLAYGAIN_TRACK_PEAK"]) ?: rgTrackPeak
                rgAlbumPeak = parseReplayGainPeak(comments["REPLAYGAIN_ALBUM_PEAK"]) ?: rgAlbumPeak
                if (durationMs != null) break // Got both STREAMINFO and VORBIS_COMMENT.
            } else {
                // Skip PADDING, PICTURE, SEEKTABLE, etc. without allocating huge buffers.
                if (!skipExact(stream, length.toLong())) break
                bytesRead += length
            }
            if (isLast) break
        }

        if (title == null && artist == null && album == null && durationMs == null) return null
        return FastTags(
            title = title,
            artist = artist,
            album = album,
            albumArtist = albumArtist,
            durationMs = durationMs,
            trackNumber = trackNumber,
            discNumber = discNumber,
            sampleRateHz = sampleRateHz,
            bitsPerSample = bitsPerSample,
            channels = channels,
            genre = genre,
            year = year,
            replayGainTrackDb = rgTrackDb,
            replayGainAlbumDb = rgAlbumDb,
            replayGainTrackPeak = rgTrackPeak,
            replayGainAlbumPeak = rgAlbumPeak,
        )
    }

    /**
     * Seek-backed FLAC header reader: jumps directly over multi-megabyte `PICTURE`
     * and `PADDING` blocks via `RandomAccessFile.seek` with zero payload reads.
     */
    internal fun readFlacFile(file: File): FastTags? = RandomAccessFile(file, "r").use { raf ->
        val fileLen = raf.length()
        if (fileLen < 42L) return null
        val magic = ByteArray(4)
        raf.readFully(magic)
        if (magic[0] != 'f'.code.toByte() || magic[1] != 'L'.code.toByte() ||
            magic[2] != 'a'.code.toByte() || magic[3] != 'C'.code.toByte()
        ) return null

        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var albumArtist: String? = null
        var durationMs: Long? = null
        var trackNumber: Int? = null
        var discNumber: Int? = null
        var sampleRateHz: Int? = null
        var bitsPerSample: Int? = null
        var channels: Int? = null
        var genre: String? = null
        var year: Int? = null
        var rgTrackDb: Float? = null
        var rgAlbumDb: Float? = null
        var rgTrackPeak: Float? = null
        var rgAlbumPeak: Float? = null
        var gotVorbis = false

        val blockHeader = ByteArray(4)
        var blocksSeen = 0
        while (blocksSeen < 128 && raf.filePointer + 4L <= fileLen) {
            blocksSeen++
            raf.readFully(blockHeader)
            val isLast = (blockHeader[0].toInt() and 0x80) != 0
            val blockType = blockHeader[0].toInt() and 0x7F
            val length = ((blockHeader[1].toInt() and 0xFF) shl 16) or
                ((blockHeader[2].toInt() and 0xFF) shl 8) or
                (blockHeader[3].toInt() and 0xFF)
            val payloadStart = raf.filePointer
            val nextBlock = payloadStart + length.toLong()
            if (nextBlock > fileLen) break

            if (blockType == 0 && length >= 34) {
                val payload = ByteArray(34)
                raf.readFully(payload)
                val sampleRate = ((payload[10].toInt() and 0xFF) shl 12) or
                    ((payload[11].toInt() and 0xFF) shl 4) or
                    ((payload[12].toInt() and 0xF0) ushr 4)
                val ch = ((payload[12].toInt() and 0x0E) ushr 1) + 1
                val bps = (((payload[12].toInt() and 0x01) shl 4) or ((payload[13].toInt() and 0xF0) ushr 4)) + 1
                val totalSamples = ((payload[13].toLong() and 0x0F) shl 32) or
                    ((payload[14].toLong() and 0xFF) shl 24) or
                    ((payload[15].toLong() and 0xFF) shl 16) or
                    ((payload[16].toLong() and 0xFF) shl 8) or
                    (payload[17].toLong() and 0xFF)
                if (sampleRate > 0) sampleRateHz = sampleRate
                if (bps in 1..64) bitsPerSample = bps
                if (ch in 1..16) channels = ch
                if (sampleRate > 0 && totalSamples > 0) {
                    durationMs = (totalSamples * 1_000L) / sampleRate
                }
                if (length > 34) raf.seek(nextBlock)
            } else if (blockType == 4 && length in 8..MAX_HEADER_BYTES) {
                val payload = ByteArray(length)
                raf.readFully(payload)
                val comments = parseVorbisComment(payload)
                title = comments["TITLE"] ?: title
                artist = comments["ARTIST"] ?: artist
                album = comments["ALBUM"] ?: album
                albumArtist = comments["ALBUMARTIST"] ?: comments["ALBUM ARTIST"] ?: albumArtist
                trackNumber = parseNumber(comments["TRACKNUMBER"]) ?: trackNumber
                discNumber = parseNumber(comments["DISCNUMBER"]) ?: discNumber
                genre = comments["GENRE"] ?: genre
                year = parseYear(comments["DATE"] ?: comments["YEAR"] ?: comments["ORIGINALDATE"]) ?: year
                rgTrackDb = parseReplayGainDb(comments["REPLAYGAIN_TRACK_GAIN"]) ?: rgTrackDb
                rgAlbumDb = parseReplayGainDb(comments["REPLAYGAIN_ALBUM_GAIN"]) ?: rgAlbumDb
                rgTrackPeak = parseReplayGainPeak(comments["REPLAYGAIN_TRACK_PEAK"]) ?: rgTrackPeak
                rgAlbumPeak = parseReplayGainPeak(comments["REPLAYGAIN_ALBUM_PEAK"]) ?: rgAlbumPeak
                gotVorbis = true
                if (durationMs != null) break
            } else {
                // O(1) seek past PICTURE, PADDING, SEEKTABLE, APPLICATION, etc.
                raf.seek(nextBlock)
            }
            if (isLast || (durationMs != null && gotVorbis)) break
        }

        if (title == null && artist == null && album == null && durationMs == null) return null
        FastTags(
            title = title,
            artist = artist,
            album = album,
            albumArtist = albumArtist,
            durationMs = durationMs,
            trackNumber = trackNumber,
            discNumber = discNumber,
            sampleRateHz = sampleRateHz,
            bitsPerSample = bitsPerSample,
            channels = channels,
            genre = genre,
            year = year,
            replayGainTrackDb = rgTrackDb,
            replayGainAlbumDb = rgAlbumDb,
            replayGainTrackPeak = rgTrackPeak,
            replayGainAlbumPeak = rgAlbumPeak,
        )
    }

    private fun parseVorbisComment(data: ByteArray): Map<String, String> {
        val result = HashMap<String, String>()
        var offset = 0
        if (data.size < 8) return result
        val vendorLen = le32(data, offset)
        offset += 4
        if (vendorLen < 0 || offset + vendorLen + 4 > data.size) return result
        offset += vendorLen
        val count = le32(data, offset)
        offset += 4
        if (count <= 0 || count > 2048) return result
        for (i in 0 until count) {
            if (offset + 4 > data.size) break
            val len = le32(data, offset)
            offset += 4
            if (len < 0 || offset + len > data.size) break
            val entry = String(data, offset, len, Charsets.UTF_8)
            offset += len
            val eq = entry.indexOf('=')
            if (eq > 0) {
                val key = entry.substring(0, eq).uppercase(Locale.ROOT)
                val value = entry.substring(eq + 1).trim()
                if (value.isNotEmpty() && key !in result) {
                    result[key] = value
                }
            }
        }
        return result
    }

    // ── DSF (DSD Stream File: DSD chunk + fmt chunk + trailing ID3v2) ─────

    internal fun readDsf(stream: InputStream, fileSize: Long): FastTags? {
        val dsdHeader = readExact(stream, 28) ?: return null
        if (dsdHeader[0] != 'D'.code.toByte() || dsdHeader[1] != 'S'.code.toByte() ||
            dsdHeader[2] != 'D'.code.toByte() || dsdHeader[3] != ' '.code.toByte()
        ) return null

        val metadataOffset = le64(dsdHeader, 20)
        val fmtChunk = readExact(stream, 52) ?: return null
        var durationMs: Long? = null
        if (fmtChunk[0] == 'f'.code.toByte() && fmtChunk[1] == 'm'.code.toByte() &&
            fmtChunk[2] == 't'.code.toByte() && fmtChunk[3] == ' '.code.toByte()
        ) {
            val sampleFreq = le32(fmtChunk, 28)
            val sampleCount = le64(fmtChunk, 36)
            if (sampleFreq > 0 && sampleCount > 0) {
                durationMs = (sampleCount * 1_000L) / sampleFreq
            }
        }

        // If metadataOffset points to a trailing ID3v2 block and fileSize is known,
        // skip to it when small or let caller handle via File seek if huge.
        var id3: FastTags? = null
        if (metadataOffset > 80 && (fileSize <= 0 || metadataOffset < fileSize)) {
            val toSkip = metadataOffset - 80L
            if (toSkip in 0..(128L * 1024 * 1024) && skipExact(stream, toSkip)) {
                id3 = readId3v2(stream)
            }
        }

        if (id3 == null && durationMs == null) return null
        return (id3 ?: FastTags()).copy(durationMs = durationMs ?: id3?.durationMs)
    }

    // ── ID3v2.3 / ID3v2.4 (MP3, DSF trailing tag) ─────────────────────────

    internal fun readId3v2(stream: InputStream): FastTags? {
        val header = readExact(stream, 10) ?: return null
        if (header[0] != 'I'.code.toByte() || header[1] != 'D'.code.toByte() || header[2] != '3'.code.toByte()) {
            return null
        }
        val majorVersion = header[3].toInt() and 0xFF
        if (majorVersion !in 3..4) return null
        val flags = header[5].toInt() and 0xFF
        val tagSize = syncSafe32(header, 6)
        if (tagSize <= 0) return null

        val readLimit = tagSize.coerceAtMost(MAX_HEADER_BYTES)
        val body = readExact(stream, readLimit) ?: return null

        var offset = 0
        // Skip extended header if present.
        if ((flags and 0x40) != 0 && offset + 4 <= body.size) {
            val extSize = if (majorVersion == 4) syncSafe32(body, offset) else be32(body, offset)
            offset += if (majorVersion == 4) extSize else extSize + 4
        }

        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var albumArtist: String? = null
        var trackNumber: Int? = null
        var discNumber: Int? = null
        var genre: String? = null
        var year: Int? = null
        var rgTrackDb: Float? = null
        var rgAlbumDb: Float? = null
        var rgTrackPeak: Float? = null
        var rgAlbumPeak: Float? = null

        while (offset + 10 <= body.size) {
            if (body[offset] == 0.toByte()) break // Padding reached.
            val frameId = String(body, offset, 4, Charsets.ISO_8859_1)
            val frameSize = if (majorVersion == 4) syncSafe32(body, offset + 4) else be32(body, offset + 4)
            offset += 10
            if (frameSize <= 0 || offset + frameSize > body.size) break

            when (frameId) {
                "TIT2" -> decodeId3Text(body, offset, frameSize)?.let { title = it }
                "TPE1" -> decodeId3Text(body, offset, frameSize)?.let { artist = it }
                "TALB" -> decodeId3Text(body, offset, frameSize)?.let { album = it }
                "TPE2" -> decodeId3Text(body, offset, frameSize)?.let { albumArtist = it }
                "TRCK" -> parseNumber(decodeId3Text(body, offset, frameSize))?.let { trackNumber = it }
                "TPOS" -> parseNumber(decodeId3Text(body, offset, frameSize))?.let { discNumber = it }
                "TCON" -> cleanId3Genre(decodeId3Text(body, offset, frameSize))?.let { genre = it }
                "TDRC", "TYER" -> parseYear(decodeId3Text(body, offset, frameSize))?.let { year = it }
                "TXXX" -> decodeId3Txxx(body, offset, frameSize)?.let { (desc, value) ->
                    when (desc.uppercase(Locale.ROOT)) {
                        "REPLAYGAIN_TRACK_GAIN" -> parseReplayGainDb(value)?.let { rgTrackDb = it }
                        "REPLAYGAIN_ALBUM_GAIN" -> parseReplayGainDb(value)?.let { rgAlbumDb = it }
                        "REPLAYGAIN_TRACK_PEAK" -> parseReplayGainPeak(value)?.let { rgTrackPeak = it }
                        "REPLAYGAIN_ALBUM_PEAK" -> parseReplayGainPeak(value)?.let { rgAlbumPeak = it }
                    }
                }
            }
            offset += frameSize
        }

        if (title == null && artist == null && album == null && albumArtist == null &&
            genre == null && year == null && rgTrackDb == null && rgAlbumDb == null
        ) return null
        return FastTags(
            title = title,
            artist = artist,
            album = album,
            albumArtist = albumArtist,
            trackNumber = trackNumber,
            discNumber = discNumber,
            genre = genre,
            year = year,
            replayGainTrackDb = rgTrackDb,
            replayGainAlbumDb = rgAlbumDb,
            replayGainTrackPeak = rgTrackPeak,
            replayGainAlbumPeak = rgAlbumPeak,
        )
    }

    private fun decodeId3Text(data: ByteArray, offset: Int, length: Int): String? {
        if (length <= 1) return null
        val encoding = data[offset].toInt() and 0xFF
        val textOffset = offset + 1
        val textLen = length - 1
        val charset: Charset = when (encoding) {
            0 -> Charsets.ISO_8859_1
            1 -> Charsets.UTF_16
            2 -> Charsets.UTF_16BE
            3 -> Charsets.UTF_8
            else -> Charsets.UTF_8
        }
        return runCatching {
            String(data, textOffset, textLen, charset)
                .trim { it == '\u0000' || it.isWhitespace() }
                .takeIf { it.isNotEmpty() && it != "<unknown>" }
        }.getOrNull()
    }

    // ── WAV (RIFF fmt + data + LIST/INFO) ─────────────────────────────────

    internal fun readWav(stream: InputStream): FastTags? {
        val riff = readExact(stream, 12) ?: return null
        if (String(riff, 0, 4, Charsets.ISO_8859_1) != "RIFF" ||
            String(riff, 8, 4, Charsets.ISO_8859_1) != "WAVE"
        ) return null

        var byteRate = 0
        var dataSize = 0L
        var sampleRateHz: Int? = null
        var bitsPerSample: Int? = null
        var channels: Int? = null
        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var trackNumber: Int? = null
        var genre: String? = null
        var year: Int? = null

        var scanned = 12
        while (scanned < MAX_HEADER_BYTES) {
            val chunkHeader = readExact(stream, 8) ?: break
            scanned += 8
            val chunkId = String(chunkHeader, 0, 4, Charsets.ISO_8859_1)
            val chunkSize = le32(chunkHeader, 4).toLong() and 0xFFFFFFFFL
            val paddedSize = chunkSize + (chunkSize and 1L)

            when (chunkId) {
                "fmt " -> if (chunkSize >= 16 && chunkSize <= 4096) {
                    val fmt = readExact(stream, chunkSize.toInt()) ?: break
                    val ch = (fmt[2].toInt() and 0xFF) or ((fmt[3].toInt() and 0xFF) shl 8)
                    val sr = le32(fmt, 4)
                    byteRate = le32(fmt, 8)
                    val bps = (fmt[14].toInt() and 0xFF) or ((fmt[15].toInt() and 0xFF) shl 8)
                    if (ch in 1..16) channels = ch
                    if (sr > 0) sampleRateHz = sr
                    if (bps in 1..64) bitsPerSample = bps
                    if (paddedSize > chunkSize) skipExact(stream, paddedSize - chunkSize)
                    scanned += paddedSize.toInt()
                } else {
                    if (!skipExact(stream, paddedSize)) break
                    scanned += paddedSize.toInt()
                }
                "data" -> {
                    dataSize = chunkSize
                    break // Audio payload reached; duration can be computed.
                }
                "LIST" -> if (chunkSize in 4..65536) {
                    val listData = readExact(stream, chunkSize.toInt()) ?: break
                    if (paddedSize > chunkSize) skipExact(stream, paddedSize - chunkSize)
                    scanned += paddedSize.toInt()
                    if (String(listData, 0, 4, Charsets.ISO_8859_1) == "INFO") {
                        var pos = 4
                        while (pos + 8 <= listData.size) {
                            val id = String(listData, pos, 4, Charsets.ISO_8859_1)
                            val sz = le32(listData, pos + 4)
                            pos += 8
                            if (sz < 0 || pos + sz > listData.size) break
                            val value = String(listData, pos, sz, Charsets.UTF_8)
                                .trim { it == '\u0000' || it.isWhitespace() }
                                .takeIf { it.isNotEmpty() }
                            when (id) {
                                "INAM" -> title = value ?: title
                                "IART" -> artist = value ?: artist
                                "IPRD" -> album = value ?: album
                                "ITRK" -> trackNumber = parseNumber(value) ?: trackNumber
                                "IGNR" -> genre = value ?: genre
                                "ICRD" -> year = parseYear(value) ?: year
                            }
                            pos += sz + (sz and 1)
                        }
                    }
                } else {
                    if (!skipExact(stream, paddedSize)) break
                    scanned += paddedSize.toInt()
                }
                else -> {
                    if (!skipExact(stream, paddedSize)) break
                    scanned += paddedSize.toInt()
                }
            }
        }

        val durationMs = if (byteRate > 0 && dataSize > 0) (dataSize * 1_000L) / byteRate else null
        if (durationMs == null && title == null && artist == null && album == null) return null
        return FastTags(
            title = title,
            artist = artist,
            album = album,
            durationMs = durationMs,
            trackNumber = trackNumber,
            sampleRateHz = sampleRateHz,
            bitsPerSample = bitsPerSample,
            channels = channels,
            genre = genre,
            year = year,
        )
    }

    // ── AIFF (FORM COMM duration) ─────────────────────────────────────────

    internal fun readAiff(stream: InputStream): FastTags? {
        val form = readExact(stream, 12) ?: return null
        val magic = String(form, 0, 4, Charsets.ISO_8859_1)
        val formType = String(form, 8, 4, Charsets.ISO_8859_1)
        if (magic != "FORM" || (formType != "AIFF" && formType != "AIFC")) return null

        var durationMs: Long? = null
        var sampleRateHz: Int? = null
        var bitsPerSample: Int? = null
        var channels: Int? = null
        var title: String? = null
        var artist: String? = null
        var scanned = 12
        while (scanned < MAX_HEADER_BYTES) {
            val chunkHeader = readExact(stream, 8) ?: break
            scanned += 8
            val chunkId = String(chunkHeader, 0, 4, Charsets.ISO_8859_1)
            val chunkSize = be32(chunkHeader, 4).toLong() and 0xFFFFFFFFL
            val paddedSize = chunkSize + (chunkSize and 1L)
            when (chunkId) {
                "COMM" -> if (chunkSize >= 18 && chunkSize <= 4096) {
                    val comm = readExact(stream, chunkSize.toInt()) ?: break
                    val ch = ((comm[0].toInt() and 0xFF) shl 8) or (comm[1].toInt() and 0xFF)
                    val sampleFrames = be32(comm, 2).toLong() and 0xFFFFFFFFL
                    val bps = ((comm[6].toInt() and 0xFF) shl 8) or (comm[7].toInt() and 0xFF)
                    val sampleRate = parseExtended80(comm, 8)
                    if (ch in 1..16) channels = ch
                    if (bps in 1..64) bitsPerSample = bps
                    if (sampleRate > 0.0) sampleRateHz = sampleRate.toInt()
                    if (sampleFrames > 0 && sampleRate > 0.0) {
                        durationMs = ((sampleFrames.toDouble() / sampleRate) * 1_000.0).toLong()
                    }
                    if (paddedSize > chunkSize) skipExact(stream, paddedSize - chunkSize)
                    scanned += paddedSize.toInt()
                } else {
                    if (!skipExact(stream, paddedSize)) break
                    scanned += paddedSize.toInt()
                }
                "NAME" -> if (chunkSize in 1..4096) {
                    val raw = readExact(stream, chunkSize.toInt()) ?: break
                    title = String(raw, Charsets.UTF_8).trim { it == '\u0000' || it.isWhitespace() }.ifEmpty { null }
                    if (paddedSize > chunkSize) skipExact(stream, paddedSize - chunkSize)
                    scanned += paddedSize.toInt()
                } else {
                    if (!skipExact(stream, paddedSize)) break
                    scanned += paddedSize.toInt()
                }
                "AUTH" -> if (chunkSize in 1..4096) {
                    val raw = readExact(stream, chunkSize.toInt()) ?: break
                    artist = String(raw, Charsets.UTF_8).trim { it == '\u0000' || it.isWhitespace() }.ifEmpty { null }
                    if (paddedSize > chunkSize) skipExact(stream, paddedSize - chunkSize)
                    scanned += paddedSize.toInt()
                } else {
                    if (!skipExact(stream, paddedSize)) break
                    scanned += paddedSize.toInt()
                }
                "SSND" -> break
                else -> {
                    if (!skipExact(stream, paddedSize)) break
                    scanned += paddedSize.toInt()
                }
            }
        }
        if (durationMs == null && title == null && artist == null) return null
        return FastTags(
            title = title,
            artist = artist,
            durationMs = durationMs,
            sampleRateHz = sampleRateHz,
            bitsPerSample = bitsPerSample,
            channels = channels,
        )
    }

    // ── Ogg Vorbis / Opus (OggS pages -> VorbisComment / OpusTags) ───────

    internal fun readOgg(stream: InputStream): FastTags? {
        val buf = readUpTo(stream, 64 * 1024)
        if (buf.size < 32) return null
        if (buf[0] != 'O'.code.toByte() || buf[1] != 'g'.code.toByte() ||
            buf[2] != 'g'.code.toByte() || buf[3] != 'S'.code.toByte()
        ) return null

        val opusIdx = indexOfBytes(buf, byteArrayOf('O'.code.toByte(), 'p'.code.toByte(), 'u'.code.toByte(), 's'.code.toByte(), 'T'.code.toByte(), 'a'.code.toByte(), 'g'.code.toByte(), 's'.code.toByte()))
        val vorbisIdx = if (opusIdx < 0) indexOfBytes(buf, byteArrayOf(0x03, 'v'.code.toByte(), 'o'.code.toByte(), 'r'.code.toByte(), 'b'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte())) else -1
        val commentOffset = when {
            opusIdx >= 0 -> opusIdx + 8
            vorbisIdx >= 0 -> vorbisIdx + 7
            else -> return null
        }
        if (commentOffset + 8 > buf.size) return null
        val comments = parseVorbisComment(buf.copyOfRange(commentOffset, buf.size))
        if (comments.isEmpty()) return null

        val r128Track = comments["R128_TRACK_GAIN"]?.trim()?.toIntOrNull()?.let { it / 256.0f + 5.0f }
        val r128Album = comments["R128_ALBUM_GAIN"]?.trim()?.toIntOrNull()?.let { it / 256.0f + 5.0f }
        return FastTags(
            title = comments["TITLE"],
            artist = comments["ARTIST"],
            album = comments["ALBUM"],
            albumArtist = comments["ALBUMARTIST"] ?: comments["ALBUM ARTIST"],
            trackNumber = parseNumber(comments["TRACKNUMBER"]),
            discNumber = parseNumber(comments["DISCNUMBER"]),
            genre = comments["GENRE"],
            year = parseYear(comments["DATE"] ?: comments["YEAR"]),
            replayGainTrackDb = parseReplayGainDb(comments["REPLAYGAIN_TRACK_GAIN"]) ?: r128Track,
            replayGainAlbumDb = parseReplayGainDb(comments["REPLAYGAIN_ALBUM_GAIN"]) ?: r128Album,
            replayGainTrackPeak = parseReplayGainPeak(comments["REPLAYGAIN_TRACK_PEAK"]),
            replayGainAlbumPeak = parseReplayGainPeak(comments["REPLAYGAIN_ALBUM_PEAK"]),
        )
    }

    // ── MP4 / M4A / ALAC (seek-backed moov + mvhd + stsd + ilst) ─────────

    /**
     * Seek-backed MP4/M4A/ALAC reader: jumps straight past `mdat` in O(1) without
     * allocating a 512 KB header buffer, supports trailing `moov` boxes, and reads
     * `mvhd` duration, `stsd` (`alac`/`mp4a`) sample rate/bit depth/channels, and `ilst` tags.
     */
    internal fun readMp4File(file: File): FastTags? = RandomAccessFile(file, "r").use { raf ->
        val fileLen = raf.length()
        if (fileLen < 16L) return null

        var durationMs: Long? = null
        var sampleRateHz: Int? = null
        var bitsPerSample: Int? = null
        var channels: Int? = null
        var ilstTags: FastTags? = null
        val header = ByteArray(16)

        fun readBoxHeader(offset: Long, limit: Long): Triple<String, Long, Long>? {
            if (offset + 8L > limit) return null
            raf.seek(offset)
            raf.readFully(header, 0, 8)
            val size32 = be32(header, 0).toLong() and 0xFFFFFFFFL
            val type = String(header, 4, 4, Charsets.ISO_8859_1)
            return when (size32) {
                0L -> Triple(type, offset + 8L, limit)
                1L -> {
                    if (offset + 16L > limit) return null
                    raf.readFully(header, 8, 8)
                    val size64 = be64(header, 8)
                    if (size64 < 16L || offset + size64 > limit) return null
                    Triple(type, offset + 16L, offset + size64)
                }
                else -> {
                    if (size32 < 8L || offset + size32 > limit) return null
                    Triple(type, offset + 8L, offset + size32)
                }
            }
        }

        fun parseMvhd(payloadStart: Long, end: Long) {
            val len = (end - payloadStart).toInt()
            if (len < 20) return
            val buf = ByteArray(minOf(len, 36))
            raf.seek(payloadStart)
            raf.readFully(buf)
            val version = buf[0].toInt() and 0xFF
            if (version == 0 && buf.size >= 20) {
                val timescale = be32(buf, 12).toLong() and 0xFFFFFFFFL
                val duration = be32(buf, 16).toLong() and 0xFFFFFFFFL
                if (timescale > 0L && duration > 0L) durationMs = (duration * 1_000L) / timescale
            } else if (version == 1 && buf.size >= 32) {
                val timescale = be32(buf, 20).toLong() and 0xFFFFFFFFL
                val duration = be64(buf, 24)
                if (timescale > 0L && duration > 0L && duration < Long.MAX_VALUE / 1_000L) {
                    durationMs = (duration * 1_000L) / timescale
                }
            }
        }

        fun parseStsd(payloadStart: Long, end: Long) {
            val len = (end - payloadStart).toInt()
            if (len < 16 || len > 64 * 1024) return
            val buf = ByteArray(len)
            raf.seek(payloadStart)
            raf.readFully(buf)
            val entryCount = be32(buf, 4)
            if (entryCount <= 0) return
            var pos = 8
            var parsed = 0
            while (parsed < entryCount && pos + 8 <= buf.size) {
                val entrySize = be32(buf, pos)
                if (entrySize < 36 || pos + entrySize > buf.size) break
                val codec = String(buf, pos + 4, 4, Charsets.ISO_8859_1)
                val entryEnd = pos + entrySize
                if (codec == "alac" || codec == "mp4a" || codec == "fLaC" || codec == "lpcm" || codec == "Opus") {
                    // ISO BMFF AudioSampleEntry: 8-byte header + 8-byte reserved/dataRef +
                    // 8-byte reserved + 2-byte channelCount + 2-byte sampleSize + 4-byte pre/res + 4-byte sampleRate (16.16)
                    val ch = ((buf[pos + 24].toInt() and 0xFF) shl 8) or (buf[pos + 25].toInt() and 0xFF)
                    val ss = ((buf[pos + 26].toInt() and 0xFF) shl 8) or (buf[pos + 27].toInt() and 0xFF)
                    val sr16 = ((buf[pos + 32].toInt() and 0xFF) shl 8) or (buf[pos + 33].toInt() and 0xFF)
                    if (ch in 1..16) channels = ch
                    if (ss in 8..64 && codec == "alac") bitsPerSample = ss
                    if (sr16 in 8_000..768_000) sampleRateHz = sr16

                    // ALAC carries exact bitDepth, channels, and >65535 Hz sampleRate inside its child `alac` cookie atom.
                    if (codec == "alac") {
                        var child = pos + 36
                        while (child + 8 <= entryEnd) {
                            val cSize = be32(buf, child)
                            if (cSize < 8 || child + cSize > entryEnd) break
                            val cType = String(buf, child + 4, 4, Charsets.ISO_8859_1)
                            if (cType == "alac" && cSize >= 36) {
                                // 8 header + 4 version/flags + ALACSpecificConfig (24 bytes):
                                // offset+17 = bitDepth, offset+21 = numChannels, offset+32..35 = sampleRate
                                val alacBitDepth = buf[child + 17].toInt() and 0xFF
                                val alacChannels = buf[child + 21].toInt() and 0xFF
                                val alacSampleRate = be32(buf, child + 32)
                                if (alacBitDepth in 8..64) bitsPerSample = alacBitDepth
                                if (alacChannels in 1..16) channels = alacChannels
                                if (alacSampleRate in 8_000..768_000) sampleRateHz = alacSampleRate
                                break
                            }
                            child += cSize
                        }
                    }
                    break
                }
                pos = entryEnd
                parsed++
            }
        }

        fun parseIlstFromFile(start: Long, end: Long): FastTags? {
            var title: String? = null
            var artist: String? = null
            var album: String? = null
            var albumArtist: String? = null
            var genre: String? = null
            var year: Int? = null
            var trackNumber: Int? = null
            var discNumber: Int? = null
            var rgTrackDb: Float? = null
            var rgAlbumDb: Float? = null
            var rgTrackPeak: Float? = null
            var rgAlbumPeak: Float? = null

            var pos = start
            var atoms = 0
            while (pos + 8L <= end && atoms < 256) {
                atoms++
                val atom = readBoxHeader(pos, end) ?: break
                val (atomType, atomPayload, atomEnd) = atom
                val payloadLen = atomEnd - atomPayload
                // Skip `covr` (embedded artwork, often multi-MB) and oversized binary atoms via O(1) seek
                // so text tags placed after artwork are still read with minimal heap allocation.
                if (atomType != "covr" && payloadLen in 1L..32_768L) {
                    val buf = ByteArray(payloadLen.toInt())
                    raf.seek(atomPayload)
                    raf.readFully(buf)
                    when (atomType) {
                        "\u00A9nam" -> readMp4DataText(buf, 0, buf.size)?.let { title = it }
                        "\u00A9ART" -> readMp4DataText(buf, 0, buf.size)?.let { artist = it }
                        "\u00A9alb" -> readMp4DataText(buf, 0, buf.size)?.let { album = it }
                        "aART" -> readMp4DataText(buf, 0, buf.size)?.let { albumArtist = it }
                        "\u00A9gen" -> readMp4DataText(buf, 0, buf.size)?.let { genre = it }
                        "\u00A9day" -> parseYear(readMp4DataText(buf, 0, buf.size))?.let { year = it }
                        "trkn" -> readMp4PairFirst(buf, 0, buf.size)?.let { trackNumber = it }
                        "disk" -> readMp4PairFirst(buf, 0, buf.size)?.let { discNumber = it }
                        "----" -> readMp4Freeform(buf, 0, buf.size)?.let { (name, value) ->
                            when (name.uppercase(Locale.ROOT)) {
                                "REPLAYGAIN_TRACK_GAIN" -> parseReplayGainDb(value)?.let { rgTrackDb = it }
                                "REPLAYGAIN_ALBUM_GAIN" -> parseReplayGainDb(value)?.let { rgAlbumDb = it }
                                "REPLAYGAIN_TRACK_PEAK" -> parseReplayGainPeak(value)?.let { rgTrackPeak = it }
                                "REPLAYGAIN_ALBUM_PEAK" -> parseReplayGainPeak(value)?.let { rgAlbumPeak = it }
                            }
                        }
                    }
                }
                pos = atomEnd
            }

            if (title == null && artist == null && album == null && genre == null &&
                year == null && trackNumber == null && discNumber == null &&
                rgTrackDb == null && rgAlbumDb == null
            ) return null
            return FastTags(
                title = title,
                artist = artist,
                album = album,
                albumArtist = albumArtist,
                trackNumber = trackNumber,
                discNumber = discNumber,
                genre = genre,
                year = year,
                replayGainTrackDb = rgTrackDb,
                replayGainAlbumDb = rgAlbumDb,
                replayGainTrackPeak = rgTrackPeak,
                replayGainAlbumPeak = rgAlbumPeak,
            )
        }

        fun walkContainer(start: Long, end: Long, depth: Int) {
            if (depth > 8) return
            var pos = start
            var steps = 0
            while (pos + 8L <= end && steps < 256) {
                steps++
                val box = readBoxHeader(pos, end) ?: break
                val (type, payloadStart, boxEnd) = box
                when (type) {
                    "mvhd" -> parseMvhd(payloadStart, boxEnd)
                    "stsd" -> if (sampleRateHz == null) parseStsd(payloadStart, boxEnd)
                    "ilst" -> if (ilstTags == null) {
                        ilstTags = parseIlstFromFile(payloadStart, boxEnd)
                    }
                    "meta" -> {
                        // ISO BMFF FullBox `meta` begins with 4 version/flags bytes; QuickTime-style
                        // `meta` has no version/flags and starts immediately with a child box (`hdlr`).
                        val childStart = if (payloadStart + 8L <= boxEnd) {
                            val peek = ByteArray(8)
                            raf.seek(payloadStart)
                            raf.readFully(peek)
                            val quickTimeChild = String(peek, 4, 4, Charsets.ISO_8859_1)
                            if (quickTimeChild == "hdlr" || quickTimeChild == "ilst") payloadStart else payloadStart + 4L
                        } else {
                            payloadStart
                        }
                        walkContainer(childStart, boxEnd, depth + 1)
                    }
                    "moov", "trak", "mdia", "minf", "stbl", "udta" -> walkContainer(payloadStart, boxEnd, depth + 1)
                }
                pos = boxEnd
            }
        }

        var topPos = 0L
        var topBoxes = 0
        var sawFtypOrMoov = false
        while (topPos + 8L <= fileLen && topBoxes < 64) {
            topBoxes++
            val box = readBoxHeader(topPos, fileLen) ?: break
            val (type, payloadStart, boxEnd) = box
            when (type) {
                "ftyp" -> sawFtypOrMoov = true
                "moov" -> {
                    sawFtypOrMoov = true
                    walkContainer(payloadStart, boxEnd, 1)
                    break
                }
            }
            topPos = boxEnd
        }
        if (!sawFtypOrMoov) return null

        val tags = ilstTags
        if (tags == null && durationMs == null && sampleRateHz == null) return null
        FastTags(
            title = tags?.title,
            artist = tags?.artist,
            album = tags?.album,
            albumArtist = tags?.albumArtist,
            durationMs = durationMs ?: tags?.durationMs,
            trackNumber = tags?.trackNumber,
            discNumber = tags?.discNumber,
            sampleRateHz = sampleRateHz ?: tags?.sampleRateHz,
            bitsPerSample = bitsPerSample ?: tags?.bitsPerSample,
            channels = channels ?: tags?.channels,
            genre = tags?.genre,
            year = tags?.year,
            replayGainTrackDb = tags?.replayGainTrackDb,
            replayGainAlbumDb = tags?.replayGainAlbumDb,
            replayGainTrackPeak = tags?.replayGainTrackPeak,
            replayGainAlbumPeak = tags?.replayGainAlbumPeak,
        )
    }

    internal fun readMp4(stream: InputStream): FastTags? {
        val buf = readUpTo(stream, MAX_HEADER_BYTES)
        if (buf.size < 16) return null
        val ilstStart = indexOfBytes(buf, byteArrayOf('i'.code.toByte(), 'l'.code.toByte(), 's'.code.toByte(), 't'.code.toByte()))
        if (ilstStart < 4) return null
        val ilstSize = be32(buf, ilstStart - 4)
        if (ilstSize <= 8) return null
        val ilstEnd = (ilstStart - 4 + ilstSize).coerceAtMost(buf.size)
        return parseMp4Ilst(buf, ilstStart + 4, ilstEnd)
    }

    private fun parseMp4Ilst(buf: ByteArray, start: Int, ilstEnd: Int): FastTags? {
        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var albumArtist: String? = null
        var genre: String? = null
        var year: Int? = null
        var trackNumber: Int? = null
        var discNumber: Int? = null
        var rgTrackDb: Float? = null
        var rgAlbumDb: Float? = null
        var rgTrackPeak: Float? = null
        var rgAlbumPeak: Float? = null

        var pos = start
        while (pos + 8 <= ilstEnd) {
            val atomSize = be32(buf, pos)
            if (atomSize < 8 || pos + atomSize > ilstEnd) break
            val atomType = String(buf, pos + 4, 4, Charsets.ISO_8859_1)
            val atomEnd = pos + atomSize
            when (atomType) {
                "\u00A9nam" -> readMp4DataText(buf, pos + 8, atomEnd)?.let { title = it }
                "\u00A9ART" -> readMp4DataText(buf, pos + 8, atomEnd)?.let { artist = it }
                "\u00A9alb" -> readMp4DataText(buf, pos + 8, atomEnd)?.let { album = it }
                "aART" -> readMp4DataText(buf, pos + 8, atomEnd)?.let { albumArtist = it }
                "\u00A9gen" -> readMp4DataText(buf, pos + 8, atomEnd)?.let { genre = it }
                "\u00A9day" -> parseYear(readMp4DataText(buf, pos + 8, atomEnd))?.let { year = it }
                "trkn" -> readMp4PairFirst(buf, pos + 8, atomEnd)?.let { trackNumber = it }
                "disk" -> readMp4PairFirst(buf, pos + 8, atomEnd)?.let { discNumber = it }
                "----" -> readMp4Freeform(buf, pos + 8, atomEnd)?.let { (name, value) ->
                    when (name.uppercase(Locale.ROOT)) {
                        "REPLAYGAIN_TRACK_GAIN" -> parseReplayGainDb(value)?.let { rgTrackDb = it }
                        "REPLAYGAIN_ALBUM_GAIN" -> parseReplayGainDb(value)?.let { rgAlbumDb = it }
                        "REPLAYGAIN_TRACK_PEAK" -> parseReplayGainPeak(value)?.let { rgTrackPeak = it }
                        "REPLAYGAIN_ALBUM_PEAK" -> parseReplayGainPeak(value)?.let { rgAlbumPeak = it }
                    }
                }
            }
            pos = atomEnd
        }

        if (title == null && artist == null && album == null && genre == null &&
            year == null && rgTrackDb == null && rgAlbumDb == null
        ) return null
        return FastTags(
            title = title,
            artist = artist,
            album = album,
            albumArtist = albumArtist,
            trackNumber = trackNumber,
            discNumber = discNumber,
            genre = genre,
            year = year,
            replayGainTrackDb = rgTrackDb,
            replayGainAlbumDb = rgAlbumDb,
            replayGainTrackPeak = rgTrackPeak,
            replayGainAlbumPeak = rgAlbumPeak,
        )
    }

    private fun readMp4DataText(buf: ByteArray, start: Int, end: Int): String? {
        var pos = start
        while (pos + 16 <= end) {
            val sz = be32(buf, pos)
            if (sz < 16 || pos + sz > end) break
            if (String(buf, pos + 4, 4, Charsets.ISO_8859_1) == "data") {
                return String(buf, pos + 16, sz - 16, Charsets.UTF_8)
                    .trim { it == '\u0000' || it.isWhitespace() }
                    .takeIf { it.isNotEmpty() }
            }
            pos += sz
        }
        return null
    }

    private fun readMp4PairFirst(buf: ByteArray, start: Int, end: Int): Int? {
        var pos = start
        while (pos + 20 <= end) {
            val sz = be32(buf, pos)
            if (sz < 20 || pos + sz > end) break
            if (String(buf, pos + 4, 4, Charsets.ISO_8859_1) == "data") {
                val n = ((buf[pos + 18].toInt() and 0xFF) shl 8) or (buf[pos + 19].toInt() and 0xFF)
                return n.takeIf { it in 1..999 }
            }
            pos += sz
        }
        return null
    }

    private fun readMp4Freeform(buf: ByteArray, start: Int, end: Int): Pair<String, String>? {
        var name: String? = null
        var value: String? = null
        var pos = start
        while (pos + 12 <= end) {
            val sz = be32(buf, pos)
            if (sz < 12 || pos + sz > end) break
            val type = String(buf, pos + 4, 4, Charsets.ISO_8859_1)
            when (type) {
                "name" -> name = String(buf, pos + 12, sz - 12, Charsets.UTF_8).trim { it == '\u0000' || it.isWhitespace() }
                "data" -> if (sz > 16) {
                    value = String(buf, pos + 16, sz - 16, Charsets.UTF_8).trim { it == '\u0000' || it.isWhitespace() }
                }
            }
            pos += sz
        }
        return if (!name.isNullOrEmpty() && !value.isNullOrEmpty()) name to value else null
    }

    private fun decodeId3Txxx(data: ByteArray, offset: Int, length: Int): Pair<String, String>? {
        if (length <= 2) return null
        val encoding = data[offset].toInt() and 0xFF
        val bodyStart = offset + 1
        val bodyEnd = offset + length
        val isUtf16 = encoding == 1 || encoding == 2
        val charset = when (encoding) {
            0 -> Charsets.ISO_8859_1
            1 -> Charsets.UTF_16
            2 -> Charsets.UTF_16BE
            else -> Charsets.UTF_8
        }
        var split = -1
        if (isUtf16) {
            var i = bodyStart
            while (i + 1 < bodyEnd) {
                if (data[i] == 0.toByte() && data[i + 1] == 0.toByte()) {
                    split = i
                    break
                }
                i += 2
            }
        } else {
            for (i in bodyStart until bodyEnd) {
                if (data[i] == 0.toByte()) {
                    split = i
                    break
                }
            }
        }
        if (split <= bodyStart) return null
        val valStart = split + if (isUtf16) 2 else 1
        if (valStart >= bodyEnd) return null
        val desc = runCatching {
            String(data, bodyStart, split - bodyStart, charset).trim { it == '\u0000' || it.isWhitespace() }
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        val value = runCatching {
            String(data, valStart, bodyEnd - valStart, charset).trim { it == '\u0000' || it.isWhitespace() }
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        return desc to value
    }

    internal fun parseYear(raw: String?): Int? {
        val text = raw?.trim() ?: return null
        val match = YEAR_REGEX.find(text) ?: return null
        return match.value.toIntOrNull()?.takeIf { it in 1000..2999 }
    }

    internal fun cleanId3Genre(raw: String?): String? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() && it != "<unknown>" } ?: return null
        val stripped = text.replace(ID3_GENRE_NUM_PREFIX, "").trim()
        return stripped.takeIf { it.isNotEmpty() }
    }

    internal fun parseReplayGainDb(raw: String?): Float? {
        val text = raw?.trim() ?: return null
        val cleaned = text.replace("dB", "", ignoreCase = true).trim()
        val parsed = cleaned.toFloatOrNull() ?: return null
        if (!parsed.isFinite() || parsed < -40f || parsed > 40f) return null
        return parsed
    }

    internal fun parseReplayGainPeak(raw: String?): Float? {
        val parsed = raw?.trim()?.toFloatOrNull() ?: return null
        if (!parsed.isFinite() || parsed <= 0f || parsed > 4f) return null
        return parsed
    }

    private fun readUpTo(stream: InputStream, maxBytes: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(minOf(maxBytes, 16 * 1024))
        val chunk = ByteArray(8 * 1024)
        var remaining = maxBytes
        while (remaining > 0) {
            val n = stream.read(chunk, 0, minOf(chunk.size, remaining))
            if (n <= 0) break
            out.write(chunk, 0, n)
            remaining -= n
        }
        return out.toByteArray()
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || haystack.size < needle.size) return -1
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private val YEAR_REGEX = Regex("\\b(1\\d{3}|2\\d{3})\\b")
    private val ID3_GENRE_NUM_PREFIX = Regex("^\\(\\d+\\)\\s*")

    // ── Byte helpers ──────────────────────────────────────────────────────

    private fun parseExtended80(data: ByteArray, offset: Int): Double {
        if (offset + 10 > data.size) return 0.0
        val exp = ((data[offset].toInt() and 0x7F) shl 8) or (data[offset + 1].toInt() and 0xFF)
        var mantissa = 0L
        for (i in 2..9) {
            mantissa = (mantissa shl 8) or (data[offset + i].toLong() and 0xFF)
        }
        if (exp == 0 && mantissa == 0L) return 0.0
        val unbiased = exp - 16383 - 63
        // Unsigned 64-bit mantissa to Double.
        val mantissaDouble = if (mantissa >= 0) mantissa.toDouble()
        else (mantissa ushr 1).toDouble() * 2.0 + (mantissa and 1L).toDouble()
        return mantissaDouble * Math.pow(2.0, unbiased.toDouble())
    }

    private fun parseNumber(raw: String?): Int? {
        val head = raw?.substringBefore('/')?.trim() ?: return null
        return head.toIntOrNull()?.takeIf { it in 1..999 }
    }

    private fun le32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or
            ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or
            ((b[o + 3].toInt() and 0xFF) shl 24)

    private fun le64(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xFF) or
            ((b[o + 1].toLong() and 0xFF) shl 8) or
            ((b[o + 2].toLong() and 0xFF) shl 16) or
            ((b[o + 3].toLong() and 0xFF) shl 24) or
            ((b[o + 4].toLong() and 0xFF) shl 32) or
            ((b[o + 5].toLong() and 0xFF) shl 40) or
            ((b[o + 6].toLong() and 0xFF) shl 48) or
            ((b[o + 7].toLong() and 0xFF) shl 56)

    private fun be32(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 24) or
            ((b[o + 1].toInt() and 0xFF) shl 16) or
            ((b[o + 2].toInt() and 0xFF) shl 8) or
            (b[o + 3].toInt() and 0xFF)

    private fun be64(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xFF) shl 56) or
            ((b[o + 1].toLong() and 0xFF) shl 48) or
            ((b[o + 2].toLong() and 0xFF) shl 40) or
            ((b[o + 3].toLong() and 0xFF) shl 32) or
            ((b[o + 4].toLong() and 0xFF) shl 24) or
            ((b[o + 5].toLong() and 0xFF) shl 16) or
            ((b[o + 6].toLong() and 0xFF) shl 8) or
            (b[o + 7].toLong() and 0xFF)

    private fun syncSafe32(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0x7F) shl 21) or
            ((b[o + 1].toInt() and 0x7F) shl 14) or
            ((b[o + 2].toInt() and 0x7F) shl 7) or
            (b[o + 3].toInt() and 0x7F)

    private fun readExact(stream: InputStream, count: Int): ByteArray? {
        if (count < 0) return null
        val buf = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = stream.read(buf, read, count - read)
            if (n <= 0) return null
            read += n
        }
        return buf
    }

    private fun skipExact(stream: InputStream, count: Long): Boolean {
        var remaining = count
        val scratch = ByteArray(4096)
        while (remaining > 0) {
            val skipped = stream.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
            } else {
                val n = stream.read(scratch, 0, minOf(remaining, scratch.size.toLong()).toInt())
                if (n <= 0) return false
                remaining -= n
            }
        }
        return true
    }
}
