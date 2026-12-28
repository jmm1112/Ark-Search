package dev.vis.ark.media

import java.io.File
import java.io.RandomAccessFile
import java.util.Locale

/**
 * Validates downloaded media files before publishing them to MediaStore so that
 * manifest texts (.m3u8/.mpd), HTML/JSON error pages, or empty fMP4 moov headers
 * (~2.4 KB) are never falsely saved as completed videos or audio tracks.
 */
object MediaOutputValidator {

    enum class DetectedKind {
        MEDIA,
        HLS_MANIFEST,
        DASH_MANIFEST,
        HTML_ERROR,
        JSON_ERROR,
        EMPTY_OR_TRUNCATED,
    }

    data class ValidationResult(
        val valid: Boolean,
        val kind: DetectedKind,
        val reason: String = "",
    )

    const val MIN_VIDEO_BYTES = 16 * 1024L
    const val MIN_AUDIO_BYTES = 2 * 1024L

    fun inspectHeader(bytes: ByteArray, length: Int = bytes.size): DetectedKind {
        if (length <= 0) return DetectedKind.EMPTY_OR_TRUNCATED
        val sampleLen = length.coerceAtMost(1024)
        val ascii = String(bytes, 0, sampleLen, Charsets.ISO_8859_1)
            .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        val low = ascii.lowercase(Locale.ROOT)
        return when {
            low.startsWith("#extm3u") -> DetectedKind.HLS_MANIFEST
            low.startsWith("<mpd") || (low.startsWith("<?xml") && low.contains("<mpd")) -> DetectedKind.DASH_MANIFEST
            low.startsWith("<!doctype html") || low.startsWith("<html") ||
                (low.startsWith("<?xml") && (low.contains("<error") || low.contains("<code"))) -> DetectedKind.HTML_ERROR
            low.startsWith("{") && (low.contains("\"error\"") || low.contains("\"message\"") || low.contains("\"status\"")) &&
                length < 64 * 1024 -> DetectedKind.JSON_ERROR
            else -> DetectedKind.MEDIA
        }
    }

    fun inspectFileHeader(file: File): DetectedKind {
        if (!file.exists() || file.length() <= 0L) return DetectedKind.EMPTY_OR_TRUNCATED
        return runCatching {
            val buf = ByteArray(1024)
            val n = file.inputStream().use { it.read(buf) }
            inspectHeader(buf, n.coerceAtLeast(0))
        }.getOrDefault(DetectedKind.EMPTY_OR_TRUNCATED)
    }

    fun validate(file: File, kind: MediaKind, expectedMinBytes: Long = -1L): ValidationResult {
        if (!file.exists() || file.length() <= 0L) {
            return ValidationResult(false, DetectedKind.EMPTY_OR_TRUNCATED, "Empty media output")
        }
        val size = file.length()
        if (kind == MediaKind.SUBTITLE || kind == MediaKind.IMAGE) {
            if (kind == MediaKind.IMAGE) {
                val head = inspectFileHeader(file)
                if (head == DetectedKind.HTML_ERROR || head == DetectedKind.JSON_ERROR) {
                    return ValidationResult(false, head, "Server returned an error page instead of an image")
                }
            }
            return ValidationResult(true, DetectedKind.MEDIA)
        }
        val head = inspectFileHeader(file)
        when (head) {
            DetectedKind.HLS_MANIFEST ->
                return ValidationResult(false, head, "Playlist text was returned instead of video data")
            DetectedKind.DASH_MANIFEST ->
                return ValidationResult(false, head, "DASH manifest text was returned instead of video data")
            DetectedKind.HTML_ERROR ->
                return ValidationResult(false, head, "Server blocked the request or returned an error page")
            DetectedKind.JSON_ERROR ->
                return ValidationResult(false, head, "Server returned an error response instead of media")
            DetectedKind.EMPTY_OR_TRUNCATED ->
                return ValidationResult(false, head, "Empty media output")
            DetectedKind.MEDIA -> Unit
        }
        val minAllowed = when {
            expectedMinBytes > 0L -> expectedMinBytes
            kind == MediaKind.VIDEO -> MIN_VIDEO_BYTES
            else -> MIN_AUDIO_BYTES
        }
        if (size < minAllowed) {
            return ValidationResult(
                false,
                DetectedKind.EMPTY_OR_TRUNCATED,
                "Downloaded file is incomplete ($size bytes)",
            )
        }
        return ValidationResult(true, DetectedKind.MEDIA)
    }

    /** Returns true when a remuxed MP4 is plausibly complete relative to the raw video input. */
    fun isPlausibleMuxedOutput(videoInputBytes: Long, muxedOutputBytes: Long): Boolean {
        if (muxedOutputBytes <= 0L) return false
        if (videoInputBytes <= 64 * 1024L) return muxedOutputBytes >= 1024L
        if (muxedOutputBytes < MIN_VIDEO_BYTES) return false
        // Guard against Android MediaMuxer writing only an init/moov header (~2.4 KB)
        return muxedOutputBytes >= (videoInputBytes * 0.15).toLong()
    }

    /**
     * Walks leading ISO BMFF box headers (`ftyp`, `moov` -> `mvex`, `moof`, `sidx`) to detect
     * fragmented MP4 files lacking a segment index (`sidx`).
     * Fragmented MP4 downloads without `sidx` often fail seeking or snap back to 00:00 in ExoPlayer.
     */
    fun isFragmentedMp4Bytes(bytes: ByteArray, length: Int = bytes.size): Boolean {
        val len = length.coerceAtMost(bytes.size)
        if (len < 16) return false
        fun readU32(offset: Int): Long =
            ((bytes[offset].toLong() and 0xFF) shl 24) or
                ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
                ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
                (bytes[offset + 3].toLong() and 0xFF)

        fun readType(offset: Int): String =
            String(bytes, offset, 4, Charsets.ISO_8859_1)

        if (readType(4) != "ftyp") return false

        fun containsChildBox(start: Int, end: Int, target: String): Boolean {
            var pos = start
            while (pos + 8 <= end) {
                var size = readU32(pos)
                val type = readType(pos + 4)
                var headerLen = 8
                if (size == 1L) {
                    if (pos + 16 > end) return false
                    val hi = readU32(pos + 8)
                    val lo = readU32(pos + 12)
                    size = (hi shl 32) or lo
                    headerLen = 16
                } else if (size == 0L) {
                    size = (end - pos).toLong()
                }
                if (size < headerLen.toLong()) return false
                if (type == target) return true
                val next = pos + size
                if (next <= pos || next > end) return false
                pos = next.toInt()
            }
            return false
        }

        var pos = 0
        var hasFragment = false
        var hasSidx = false
        while (pos + 8 <= len) {
            var size = readU32(pos)
            val type = readType(pos + 4)
            var headerLen = 8
            if (size == 1L) {
                if (pos + 16 > len) break
                val hi = readU32(pos + 8)
                val lo = readU32(pos + 12)
                size = (hi shl 32) or lo
                headerLen = 16
            } else if (size == 0L) {
                break
            }
            if (size < headerLen.toLong()) break
            when (type) {
                "moof" -> hasFragment = true
                "sidx" -> hasSidx = true
                "moov" -> {
                    val moovEnd = minOf(len.toLong(), pos + size).toInt()
                    if (containsChildBox(pos + headerLen, moovEnd, "mvex")) {
                        hasFragment = true
                    }
                }
                "mdat" -> break
            }
            val next = pos + size
            if (next <= pos || next > len) break
            pos = next.toInt()
        }
        return hasFragment && !hasSidx
    }

    fun isFragmentedMp4(file: File): Boolean {
        if (!file.isFile || file.length() < 64L) return false
        return runCatching {
            val buf = ByteArray(128 * 1024)
            val n = file.inputStream().use { it.read(buf) }
            isFragmentedMp4Bytes(buf, n.coerceAtLeast(0))
        }.getOrDefault(false)
    }

    data class Mp4BoxInspection(
        val isIsoBmff: Boolean = false,
        val hasMoov: Boolean = false,
        val moovBeforeMdat: Boolean = false,
        val hasMvex: Boolean = false,
        val hasMoof: Boolean = false,
        val hasSidx: Boolean = false,
        val hasHev1: Boolean = false,
    ) {
        val isSeekOptimizedMp4: Boolean
            get() = isIsoBmff && hasMoov && moovBeforeMdat && !((hasMvex || hasMoof) && !hasSidx) && !hasHev1
    }

    private fun readU32(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)

    private fun containsFourCcBytes(bytes: ByteArray, start: Int, end: Int, target: ByteArray): Boolean {
        if (target.isEmpty() || end - start < target.size) return false
        val limit = end - target.size
        var i = start
        while (i <= limit) {
            var matched = true
            for (j in target.indices) {
                if (bytes[i + j] != target[j]) {
                    matched = false
                    break
                }
            }
            if (matched) return true
            i++
        }
        return false
    }

    private fun moovContainsChildBox(bytes: ByteArray, start: Int, end: Int, targetType: String): Boolean {
        var pos = start
        while (pos + 8 <= end) {
            var size = readU32(bytes, pos)
            val type = String(bytes, pos + 4, 4, Charsets.ISO_8859_1)
            var headerLen = 8
            if (size == 1L) {
                if (pos + 16 > end) return false
                val hi = readU32(bytes, pos + 8)
                val lo = readU32(bytes, pos + 12)
                size = (hi shl 32) or lo
                headerLen = 16
            } else if (size == 0L) {
                size = (end - pos).toLong()
            }
            if (size < headerLen.toLong()) return false
            if (type == targetType) return true
            val next = pos + size
            if (next <= pos || next > end) return false
            pos = next.toInt()
        }
        return false
    }

    /** Inspects an in-memory ISO BMFF / MP4 buffer for moov ordering, fragmentation without sidx, and `hev1` sample entries. */
    fun inspectMp4SeekabilityBytes(bytes: ByteArray, length: Int = bytes.size): Mp4BoxInspection {
        val len = length.coerceAtMost(bytes.size).toLong()
        return inspectMp4WithReader(
            totalLen = len,
            readAt = { offset, dst ->
                val start = offset.toInt()
                if (start < 0 || start >= len) -1
                else {
                    val count = minOf(dst.size, (len - start).toInt())
                    bytes.copyInto(dst, destinationOffset = 0, startIndex = start, endIndex = start + count)
                    count
                }
            },
        )
    }

    /** Walks top-level ISO BMFF boxes using random-access seeks (<1ms even on multi-GB MP4 files). */
    fun inspectMp4Seekability(file: File): Mp4BoxInspection {
        if (!file.isFile || file.length() < 16L) return Mp4BoxInspection()
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val totalLen = raf.length()
                inspectMp4WithReader(
                    totalLen = totalLen,
                    readAt = { offset, dst ->
                        if (offset < 0L || offset >= totalLen) -1
                        else {
                            raf.seek(offset)
                            raf.read(dst)
                        }
                    },
                )
            }
        }.getOrDefault(Mp4BoxInspection())
    }

    private inline fun inspectMp4WithReader(
        totalLen: Long,
        readAt: (offset: Long, dst: ByteArray) -> Int,
    ): Mp4BoxInspection {
        if (totalLen < 16L) return Mp4BoxInspection()
        val hdr = ByteArray(16)
        if (readAt(0L, hdr) < 12) return Mp4BoxInspection()
        val isIso = String(hdr, 4, 4, Charsets.ISO_8859_1) == "ftyp"
        if (!isIso) return Mp4BoxInspection()

        var pos = 0L
        var moovOffset = -1L
        var mdatOffset = -1L
        var hasMvex = false
        var hasMoof = false
        var hasSidx = false
        var hasHev1 = false
        var boxesVisited = 0
        val hev1Bytes = "hev1".toByteArray(Charsets.ISO_8859_1)

        while (pos + 8L <= totalLen && boxesVisited < 512) {
            boxesVisited++
            val readCount = readAt(pos, hdr)
            if (readCount < 8) break
            var size = readU32(hdr, 0)
            val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
            var headerLen = 8L
            if (size == 1L) {
                if (readCount < 16) break
                val hi = readU32(hdr, 8)
                val lo = readU32(hdr, 12)
                size = (hi shl 32) or lo
                headerLen = 16L
            } else if (size == 0L) {
                size = totalLen - pos
            }
            if (size < headerLen || pos + size > totalLen) break

            when (type) {
                "moov" -> {
                    if (moovOffset < 0L) moovOffset = pos
                    val payloadSize = (size - headerLen).coerceAtMost(4L * 1024L * 1024L).toInt()
                    if (payloadSize > 0) {
                        val moovBuf = ByteArray(payloadSize)
                        val got = readAt(pos + headerLen, moovBuf)
                        if (got > 0) {
                            if (moovContainsChildBox(moovBuf, 0, got, "mvex")) hasMvex = true
                            if (containsFourCcBytes(moovBuf, 0, got, hev1Bytes)) hasHev1 = true
                        }
                    }
                }
                "mdat" -> if (mdatOffset < 0L) mdatOffset = pos
                "moof" -> hasMoof = true
                "sidx" -> hasSidx = true
            }
            pos += size
        }

        val hasMoov = moovOffset >= 0L
        val moovBeforeMdat = hasMoov && (mdatOffset < 0L || moovOffset < mdatOffset)
        return Mp4BoxInspection(
            isIsoBmff = true,
            hasMoov = hasMoov,
            moovBeforeMdat = moovBeforeMdat,
            hasMvex = hasMvex,
            hasMoof = hasMoof,
            hasSidx = hasSidx,
            hasHev1 = hasHev1,
        )
    }

    private val EBML_MAGIC = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())
    private val MKV_CUES_ID = byteArrayOf(0x1C, 0x53, 0xBB.toByte(), 0x6B)

    /** Returns true when a Matroska/WebM file starts with EBML header and contains a `Cues` seek table. */
    fun hasMkvCuesBytes(headBytes: ByteArray, tailBytes: ByteArray = ByteArray(0)): Boolean {
        if (headBytes.size < 4) return false
        for (i in EBML_MAGIC.indices) {
            if (headBytes[i] != EBML_MAGIC[i]) return false
        }
        return containsFourCcBytes(headBytes, 0, headBytes.size, MKV_CUES_ID) ||
            containsFourCcBytes(tailBytes, 0, tailBytes.size, MKV_CUES_ID)
    }

    fun hasMkvCues(file: File): Boolean {
        if (!file.isFile || file.length() < 64L) return false
        return runCatching {
            val len = file.length()
            RandomAccessFile(file, "r").use { raf ->
                val headLen = minOf(len, 64L * 1024L).toInt()
                val head = ByteArray(headLen)
                raf.seek(0L)
                raf.readFully(head)
                val tailLen = minOf((len - headLen).coerceAtLeast(0L), 256L * 1024L).toInt()
                val tail = if (tailLen > 0) {
                    ByteArray(tailLen).also { buf ->
                        raf.seek(len - tailLen)
                        raf.readFully(buf)
                    }
                } else {
                    ByteArray(0)
                }
                hasMkvCuesBytes(head, tail)
            }
        }.getOrDefault(false)
    }

    /**
     * Returns true when a completed video file is missing seek indexes (or uses a raw/unindexed
     * container such as `.ts`, `.flv`, `.avi`, fMP4 without `sidx`, MP4 with trailing `moov`,
     * `hev1`-tagged HEVC, or MKV/WebM without `Cues`).
     */
    fun needsVideoSeekNormalization(file: File): Boolean {
        if (!file.isFile || file.length() <= 0L) return false
        if (isAlreadySeekIndexedArtifactName(file.name)) return false
        return when (file.extension.lowercase(Locale.ROOT)) {
            "mp4", "m4v", "mov" -> !inspectMp4Seekability(file).isSeekOptimizedMp4
            "mkv", "webm" -> !hasMkvCues(file)
            else -> true
        }
    }
}
