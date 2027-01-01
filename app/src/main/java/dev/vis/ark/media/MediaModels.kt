package dev.vis.ark.media

import java.util.Locale

enum class MediaKind { VIDEO, AUDIO, IMAGE, SUBTITLE }

enum class SourceKind { DIRECT, HLS, DASH, YTDLP, MSE }

enum class DrmStatus { NONE, EME, MANIFEST_ENCRYPTED }

enum class MediaCollection {
    DOWNLOADS,
    MOVIES,
    MUSIC,
    PICTURES;

    companion object {
        fun fromStored(raw: String?): MediaCollection =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: DOWNLOADS
    }
}

val SHARED_VIDEO_EXTS = setOf("mp4", "m4v", "webm", "mkv", "mov", "avi", "3gp", "flv", "ts", "mts", "m3u8", "mpd", "ogv", "wmv")
val SHARED_AUDIO_EXTS = setOf("mp3", "m4a", "aac", "ogg", "opus", "flac", "wav", "weba", "wma", "mka", "amr", "mid", "midi", "aiff")
val SHARED_IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp", "heic", "heif", "svg", "ico", "tiff", "tif")

fun collectionFor(kind: MediaKind?, mime: String?, name: String): MediaCollection {
    val ext = name.substringAfterLast('.', "").trim().lowercase(Locale.ROOT)
    // Extension-first for explicit known media extensions so a wrong server MIME (e.g. video/mp4 on a .png)
    // never drops images into Movies/Videos.
    when (ext) {
        in SHARED_IMAGE_EXTS -> return MediaCollection.PICTURES
        in SHARED_AUDIO_EXTS -> return MediaCollection.MUSIC
        in SHARED_VIDEO_EXTS -> return MediaCollection.MOVIES
        "srt", "vtt", "ass" -> return MediaCollection.DOWNLOADS
    }
    if (kind == MediaKind.VIDEO) return MediaCollection.MOVIES
    if (kind == MediaKind.AUDIO) return MediaCollection.MUSIC
    if (kind == MediaKind.IMAGE) return MediaCollection.PICTURES
    if (kind == MediaKind.SUBTITLE) return MediaCollection.DOWNLOADS

    val m = mime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
    return when {
        m.startsWith("image/") -> MediaCollection.PICTURES
        m.startsWith("audio/") -> MediaCollection.MUSIC
        m.startsWith("video/") -> MediaCollection.MOVIES
        else -> MediaCollection.DOWNLOADS
    }
}

fun inferMimeFromName(name: String, fallback: String = "application/octet-stream"): String {
    return when (name.substringAfterLast('.', "").trim().lowercase(Locale.ROOT)) {
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "mov" -> "video/quicktime"
        "avi" -> "video/x-msvideo"
        "3gp" -> "video/3gpp"
        "flv" -> "video/x-flv"
        "ts", "mts" -> "video/mp2t"
        "ogv" -> "video/ogg"
        "wmv" -> "video/x-ms-wmv"
        "mp3" -> "audio/mpeg"
        "m4a", "aac" -> "audio/mp4"
        "opus" -> "audio/opus"
        "ogg" -> "audio/ogg"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        "weba" -> "audio/webm"
        "wma" -> "audio/x-ms-wma"
        "mka" -> "audio/x-matroska"
        "amr" -> "audio/amr"
        "mid", "midi" -> "audio/midi"
        "aiff" -> "audio/aiff"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "avif" -> "image/avif"
        "bmp" -> "image/bmp"
        "heic" -> "image/heic"
        "heif" -> "image/heif"
        "svg" -> "image/svg+xml"
        "ico" -> "image/x-icon"
        "tiff", "tif" -> "image/tiff"
        "vtt" -> "text/vtt"
        "srt" -> "application/x-subrip"
        "ass" -> "text/x-ssa"
        "pdf" -> "application/pdf"
        "epub" -> "application/epub+zip"
        else -> fallback.ifBlank { "application/octet-stream" }
    }
}

fun sanitizeMediaFilename(raw: String, ext: String, fallback: String = "media"): String {
    val cleaned = raw
        .replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .trim('.')
        .take(96)
    val base = cleaned.ifBlank { fallback }
    val safeExt = ext.trim().trimStart('.').lowercase(Locale.ROOT).take(8)
    if (safeExt.isBlank()) return base
    return if (base.lowercase(Locale.ROOT).endsWith(".$safeExt")) base else "$base.$safeExt"
}

fun formatMediaDuration(seconds: Int): String {
    if (seconds <= 0) return ""
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return when {
        h > 0 -> "${h}h ${m}m"
        m > 0 -> "${m}m ${s}s"
        else -> "${s}s"
    }
}

fun formatMediaTimestamp(seconds: Int): String {
    if (seconds <= 0) return "0:00"
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.ROOT, "%d:%02d", m, s)
}

/** Parses SS, MM:SS, or HH:MM:SS into non-negative seconds; returns null on invalid input. */
fun parseMediaTimestamp(raw: String): Int? {
    val clean = raw.trim()
    if (clean.isEmpty()) return 0
    val parts = clean.split(':')
    if (parts.size > 3) return null
    val nums = parts.map { it.trim().toIntOrNull() ?: return null }
    if (nums.any { it < 0 }) return null
    return when (nums.size) {
        1 -> nums[0]
        2 -> if (nums[1] >= 60) null else nums[0] * 60 + nums[1]
        3 -> if (nums[1] >= 60 || nums[2] >= 60) null else nums[0] * 3600 + nums[1] * 60 + nums[2]
        else -> null
    }
}

fun estimateMediaSizeBytes(bitrateKbps: Int, durationSec: Int): Long {
    if (bitrateKbps <= 0 || durationSec <= 0) return -1L
    return (bitrateKbps.toLong() * 1000L / 8L) * durationSec.toLong()
}

fun shortCodecLabel(raw: String): String {
    val low = raw.trim().lowercase(Locale.ROOT)
    return when {
        low.isBlank() || low == "none" -> ""
        low.startsWith("av01") || low.startsWith("av1") -> "AV1"
        low.startsWith("avc") || low.startsWith("h264") -> "H.264"
        low.startsWith("hev") || low.startsWith("hvc") || low.startsWith("h265") -> "HEVC"
        low.startsWith("vp09") || low.startsWith("vp9") -> "VP9"
        low.startsWith("vp08") || low.startsWith("vp8") -> "VP8"
        low.startsWith("mp4a") || low.startsWith("aac") -> "AAC"
        low.startsWith("opus") -> "Opus"
        low.startsWith("vorbis") -> "Vorbis"
        low.startsWith("mp3") || low.startsWith("mp4a.40.34") -> "MP3"
        low.startsWith("flac") -> "FLAC"
        else -> raw.substringBefore('.').uppercase(Locale.ROOT).take(6)
    }
}

private val HEVC_FILENAME_REGEX = Regex("(^|[^a-z0-9])(hevc|h\\.?265|x265|hev1|hvc1)([^a-z0-9]|$)", RegexOption.IGNORE_CASE)

/** Returns true when a codec string or media filename indicates HEVC / H.265 video. */
fun isHevcVideo(codec: String, fileName: String = ""): Boolean {
    val low = codec.trim().lowercase(Locale.ROOT)
    if (low.startsWith("hev") || low.startsWith("hvc") || low.startsWith("h265") || low.contains("hevc") || low.contains("h.265")) {
        return true
    }
    return fileName.isNotBlank() && HEVC_FILENAME_REGEX.containsMatchIn(fileName)
}

/**
 * Builds ordered FFmpeg remux argument lists (excluding binary/global probe flags) that write
 * seekable faststart MP4 files with normalized non-negative timestamps.
 * For HEVC streams, tries `-tag:v hvc1` first for reliable Android MediaCodec seeking before
 * falling back to untagged stream copy if FFmpeg rejects the tag for a particular input.
 */
fun buildRemuxAttemptArgs(
    videoPath: String,
    audioPath: String?,
    outPath: String,
    isHevc: Boolean,
): List<List<String>> {
    val baseInputs = buildList {
        add("-i"); add(videoPath)
        if (!audioPath.isNullOrBlank()) {
            add("-i"); add(audioPath)
            add("-map"); add("0:v:0")
            add("-map"); add("1:a:0")
        }
    }
    val tailSeekFlags = listOf("-avoid_negative_ts", "make_zero", "-movflags", "+faststart", outPath)
    fun variant(videoTag: List<String>, audioFlags: List<String>, copyAll: Boolean): List<String> = buildList {
        addAll(baseInputs)
        if (copyAll) {
            add("-c"); add("copy")
        } else {
            add("-c:v"); add("copy")
        }
        addAll(videoTag)
        addAll(audioFlags)
        addAll(tailSeekFlags)
    }
    val untagged = listOf(
        // 1) Lossless copy + ADTS-to-ASC filter (MPEG-TS / ADTS AAC)
        variant(emptyList(), listOf("-bsf:a", "aac_adtstoasc"), copyAll = true),
        // 2) Lossless copy without ADTS filter (fMP4 / MP3 / already-ASC AAC)
        variant(emptyList(), emptyList(), copyAll = true),
        // 3) Copy video + transcode incompatible audio (e.g. Opus inside MP4)
        variant(emptyList(), listOf("-c:a", "aac"), copyAll = false),
    )
    if (!isHevc) return untagged
    val hvc1Tag = listOf("-tag:v", "hvc1")
    return listOf(
        variant(hvc1Tag, listOf("-bsf:a", "aac_adtstoasc"), copyAll = true),
        variant(hvc1Tag, emptyList(), copyAll = true),
        variant(hvc1Tag, listOf("-c:a", "aac"), copyAll = false),
    ) + untagged
}

/** Builds yt-dlp `--postprocessor-args` value for FFmpeg merging with seek-safe MP4 flags. */
fun buildYtdlpMergerPostprocessorArgs(isHevc: Boolean): String =
    if (isHevc) {
        "Merger+ffmpeg:-movflags +faststart -avoid_negative_ts make_zero -tag:v hvc1"
    } else {
        "Merger+ffmpeg:-movflags +faststart -avoid_negative_ts make_zero"
    }

data class SeekRemuxTarget(
    val outExt: String,
    val args: List<String>,
)

private val SEEK_INDEXED_ARTIFACT_PREFIXES = listOf(
    "muxed.",
    "seekable.",
    "mse_seekable.",
    "hls_muxed.",
    "dash_muxed.",
    "compat_h264.",
    "seek_indexed",
    "trimmed.",
    "subbed.",
    "meta_tagged.",
)

/** Returns true when a temporary file was already emitted by one of Ark's FFmpeg seek-indexed outputs. */
fun isAlreadySeekIndexedArtifactName(fileName: String): Boolean {
    val low = fileName.trim().lowercase(Locale.ROOT)
    if (low.isBlank()) return false
    return SEEK_INDEXED_ARTIFACT_PREFIXES.any { low.startsWith(it) }
}

/**
 * Builds ordered pure-stream-copy FFmpeg remux targets across MP4 (`+faststart`), WebM (`Cues`),
 * and MKV (`SeekHead` + `Cues`) so any unindexed downloaded or local video gains clean seek tables
 * without re-encoding video frames.
 */
fun buildSeekableRemuxPlan(
    inputPath: String,
    inputExt: String,
    mp4OutPath: String,
    webmOutPath: String,
    mkvOutPath: String,
    isHevc: Boolean,
): List<SeekRemuxTarget> {
    val ext = inputExt.trim().trimStart('.').lowercase(Locale.ROOT)
    val mkvAllStreams = SeekRemuxTarget(
        outExt = "mkv",
        args = listOf("-i", inputPath, "-map", "0", "-c", "copy", "-avoid_negative_ts", "make_zero", mkvOutPath),
    )
    val mkvMediaStreams = SeekRemuxTarget(
        outExt = "mkv",
        args = listOf("-i", inputPath, "-map", "0:v:0", "-map", "0:a?", "-map", "0:s?", "-c", "copy", "-avoid_negative_ts", "make_zero", mkvOutPath),
    )
    val mkvVideoAudioOnly = SeekRemuxTarget(
        outExt = "mkv",
        args = listOf("-i", inputPath, "-map", "0:v:0", "-map", "0:a?", "-c", "copy", "-avoid_negative_ts", "make_zero", mkvOutPath),
    )
    return when (ext) {
        "webm" -> listOf(
            SeekRemuxTarget(
                outExt = "webm",
                args = listOf("-i", inputPath, "-map", "0:v:0", "-map", "0:a?", "-map", "0:s?", "-c", "copy", "-avoid_negative_ts", "make_zero", webmOutPath),
            ),
            mkvAllStreams,
            mkvMediaStreams,
            mkvVideoAudioOnly,
        )
        "mkv" -> listOf(
            mkvAllStreams,
            mkvMediaStreams,
            mkvVideoAudioOnly,
        )
        else -> {
            val mp4Targets = buildRemuxAttemptArgs(
                videoPath = inputPath,
                audioPath = null,
                outPath = mp4OutPath,
                isHevc = isHevc,
            ).map { args -> SeekRemuxTarget(outExt = "mp4", args = args) }
            mp4Targets + listOf(mkvMediaStreams, mkvVideoAudioOnly)
        }
    }
}

data class MediaOption(
    val id: String,
    val url: String,
    val kind: MediaKind,
    val sourceKind: SourceKind,
    val title: String,
    val qualityLabel: String = "",
    val qualityHeight: Int = 0,
    val ext: String = "",
    val mime: String = "",
    val sizeBytes: Long = -1L,
    val sizeIsEstimate: Boolean = false,
    val bitrateKbps: Int = 0,
    val durationSec: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Int = 0,
    val videoCodec: String = "",
    val audioCodec: String = "",
    val segmentCount: Int = 0,
    val hasVideo: Boolean = kind == MediaKind.VIDEO,
    val hasAudio: Boolean = kind == MediaKind.AUDIO,
    val needsMux: Boolean = false,
    val ytdlpFormatSpec: String = "",
    val audioConvertFormat: String = "",
    val splitAudioUrl: String = "",
    val initUrl: String = "",
    val segmentUrls: List<String> = emptyList(),
    val audioInitUrl: String = "",
    val audioSegmentUrls: List<String> = emptyList(),
    val inlineManifestText: String = "",
    val mseTrackId: String = "",
    val msePairedTrackId: String = "",
    val subtitleLang: String = "",
    val subtitleUrl: String = "",
    val referer: String = "",
    val origin: String = "",
    val posterUrl: String = "",
    val isDrm: Boolean = false,
    val isPartialBuffer: Boolean = false,
    val bufferedDurationSec: Int = 0,
    val directVideoUrl: String = "",
    val directAudioUrl: String = "",
    val manifestUrl: String = "",
    val streamProtocol: String = "",
    val httpHeaders: Map<String, String> = emptyMap(),
    val initByteRange: String = "",
    val isLive: Boolean = false,
    val dispositionName: String = "",
    val acceptRanges: Boolean = false,
    val embedSubtitles: Boolean = false,
    val convertToH264: Boolean = false,
    val trimStartSec: Int = 0,
    val trimEndSec: Int = 0,
    val embedMetadata: Boolean = false,
    val eligibilityNote: String = "",
) {
    val isDownloadEligible: Boolean get() = !isDrm

    fun eligibilityReason(): String = when {
        isDrm -> {
            val detail = eligibilityNote.trim()
            if (detail.isNotBlank()) {
                "$detail — authorized offline playback requires a provider-issued persistent license."
            } else {
                "DRM-protected stream — authorized offline playback requires a provider-issued persistent license."
            }
        }
        isPartialBuffer -> "Partial in-memory buffer only. Select an Extractor, HLS, or DASH stream for the full video."
        else -> ""
    }
}

data class NetworkSniffEvent(
    val tabUrl: String,
    val incognito: Boolean,
    val url: String,
    val mime: String,
    val sizeBytes: Long,
    val referer: String,
    val reqType: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val inlineText: String = "",
    val origin: String = "",
    val dispositionName: String = "",
    val acceptRanges: Boolean = false,
)

data class TabMediaSnapshot(
    val tabId: Long,
    val pageUrl: String = "",
    val pageTitle: String = "",
    val isPrivate: Boolean = false,
    val drmStatus: DrmStatus = DrmStatus.NONE,
    val drmDetail: String = "",
    val analyzing: Boolean = false,
    val probingExtractor: Boolean = false,
    val videos: List<MediaOption> = emptyList(),
    val audios: List<MediaOption> = emptyList(),
    val images: List<MediaOption> = emptyList(),
    val subtitles: List<MediaOption> = emptyList(),
    val error: String? = null,
) {
    val totalCount: Int get() = videos.size + audios.size + images.size + subtitles.size
    val hasDrm: Boolean get() = drmStatus != DrmStatus.NONE
}
