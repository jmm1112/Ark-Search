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
}
