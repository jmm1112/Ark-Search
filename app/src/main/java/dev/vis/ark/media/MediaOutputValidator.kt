package dev.vis.ark.media

import java.io.File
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
}
