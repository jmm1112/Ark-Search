package dev.vis.ark.player

import android.content.Context
import android.content.SharedPreferences
import androidx.media3.ui.AspectRatioFrameLayout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class MediaViewerKind { VIDEO, AUDIO, IMAGE }

enum class AudioPlaybackOrigin { LOCAL_MEDIA, DOWNLOADS }

enum class VideoScaleMode(val label: String, val resizeMode: Int, val aspectOverride: Float? = null) {
    FIT("Fit", AspectRatioFrameLayout.RESIZE_MODE_FIT),
    FILL("Stretch", AspectRatioFrameLayout.RESIZE_MODE_FILL),
    ZOOM("Crop", AspectRatioFrameLayout.RESIZE_MODE_ZOOM),
    RATIO_16_9("16:9", AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH, 16f / 9f),
    RATIO_4_3("4:3", AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH, 4f / 3f),
}

enum class VideoPlayerControl(val id: String, val label: String) {
    ASPECT_RATIO("aspect_ratio", "Aspect ratio"),
    MUTE("mute", "Mute audio"),
    LOCK("lock", "Lock screen"),
    LOOP("loop", "Loop"),
    ROTATE("rotate", "Rotate"),
    PIP("pip", "PiP"),
    AUDIO_TRACK("audio_track", "Audio track"),
    SUBTITLES("subtitles", "Subtitles"),
    SPEED("speed", "Speed");

    companion object {
        val defaultVisible: Set<VideoPlayerControl> = entries.toSet()
    }
}

enum class AudioRepeatMode(val label: String) {
    OFF("Off"),
    ALL("All"),
    ONE("One"),
}

enum class EqPreset(val label: String, val bandsMb: IntArray) {
    FLAT("Flat", intArrayOf(0, 0, 0, 0, 0)),
    BASS_BOOST("Bass Boost", intArrayOf(650, 450, 0, 100, 150)),
    VOCAL("Vocal", intArrayOf(-200, 150, 500, 350, -100)),
    ROCK("Rock", intArrayOf(450, 200, -150, 300, 500)),
    POP("Pop", intArrayOf(-150, 250, 450, 200, -100)),
    JAZZ("Jazz", intArrayOf(350, 150, -100, 250, 400)),
    CLASSICAL("Classical", intArrayOf(400, 200, -100, 250, 350)),
    CUSTOM("Custom", intArrayOf(0, 0, 0, 0, 0)),
}

data class PlayerItem(
    val uri: String,
    val name: String,
    val mime: String,
    val size: Long = 0L,
    val source: String = "",
    val downloadId: Long? = null,
    val durationMs: Long = 0L,
    val artist: String = "",
    val album: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val addedAt: Long = 0L,
    val isLocalPicked: Boolean = false,
) {
    val extension: String
        get() = name.substringAfterLast('.', "")
            .ifBlank { mime.substringAfter('/', "").substringBefore(';') }
            .uppercase()
            .take(8)
}

data class MediaViewerRequest(
    val kind: MediaViewerKind,
    val items: List<PlayerItem>,
    val startIndex: Int = 0,
    val isPrivate: Boolean = false,
    val autoPlay: Boolean = true,
    val audioOrigin: AudioPlaybackOrigin = AudioPlaybackOrigin.LOCAL_MEDIA,
) {
    val safeStartIndex: Int
        get() = if (items.isEmpty()) 0 else startIndex.coerceIn(0, items.lastIndex)
}

data class TrackOption(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val language: String,
    val selected: Boolean,
)

data class ImageExifInfo(
    val width: Int = 0,
    val height: Int = 0,
    val orientation: Int = 0,
    val dateTaken: String = "",
    val cameraMake: String = "",
    val cameraModel: String = "",
    val aperture: String = "",
    val shutter: String = "",
    val iso: String = "",
    val focalLength: String = "",
    val gpsLabel: String = "",
    val colorSpace: String = "",
)

/** Pure-Kotlin media viewer utilities (unit-tested on JVM). */
object PlayerUtils {
    private val VIDEO_EXTS = setOf("mp4", "m4v", "mkv", "webm", "mov", "avi", "3gp", "ts", "mts", "m3u8", "mpd", "flv", "wmv", "ogv")
    private val AUDIO_EXTS = setOf("mp3", "m4a", "aac", "flac", "ogg", "opus", "wav", "wma", "mka", "amr", "mid", "midi", "aiff")
    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif", "tiff", "tif")

    fun classifyViewerKind(name: String, mime: String): MediaViewerKind? {
        val m = mime.substringBefore(';').trim().lowercase()
        val ext = name.substringAfterLast('.', "").trim().lowercase()
        if (ext == "svg" || ext == "ico") return null
        // Check explicit file extensions first so a mislabeled MIME (e.g. video/mp4 on .png) never
        // places images inside Videos or opens them in the Video Player.
        when (ext) {
            in IMAGE_EXTS -> return MediaViewerKind.IMAGE
            in AUDIO_EXTS -> return MediaViewerKind.AUDIO
            in VIDEO_EXTS -> return MediaViewerKind.VIDEO
        }
        return when {
            m.startsWith("image/") && m != "image/svg+xml" && m != "image/x-icon" -> MediaViewerKind.IMAGE
            m.startsWith("audio/") -> MediaViewerKind.AUDIO
            m.startsWith("video/") -> MediaViewerKind.VIDEO
            else -> null
        }
    }

    fun formatTimeMs(ms: Long): String {
        if (ms <= 0L || ms == Long.MIN_VALUE) return "00:00"
        val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%02d:%02d".format(minutes, seconds)
        }
    }

    fun formatSignedDeltaMs(deltaMs: Long): String {
        val sign = if (deltaMs >= 0L) "+" else "−"
        return "$sign${formatTimeMs(abs(deltaMs))}"
    }

    fun formatResolutionBadge(width: Int, height: Int): String {
        if (width <= 0 || height <= 0) return ""
        val minDim = min(width, height)
        val maxDim = max(width, height)
        return when {
            minDim >= 2160 || maxDim >= 3840 -> "4K"
            minDim >= 1440 || maxDim >= 2560 -> "1440p"
            minDim >= 1080 || maxDim >= 1920 -> "1080p"
            minDim >= 720 || maxDim >= 1280 -> "720p"
            minDim >= 480 -> "480p"
            minDim >= 360 -> "360p"
            else -> "${width}×${height}"
        }
    }

    fun formatMegapixels(width: Int, height: Int): String {
        if (width <= 0 || height <= 0) return ""
        val mp = (width.toLong() * height.toLong()) / 1_000_000.0
        return if (mp >= 1.0) "%.1f MP".format(mp) else "${width}×${height}"
    }

    fun formatSpeedLabel(speed: Float): String {
        val rounded = (speed * 100f).roundToInt() / 100f
        return if (rounded == rounded.toInt().toFloat()) {
            "${rounded.toInt()}.0×"
        } else {
            "${rounded.toString().trimEnd('0').trimEnd('.')}×"
        }
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return ""
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        return when {
            gb >= 1.0 -> "%.2f GB".format(gb)
            mb >= 1.0 -> "%.1f MB".format(mb)
            kb >= 1.0 -> "%.0f KB".format(kb)
            else -> "$bytes B"
        }
    }

    fun computeSafeSeekTarget(targetMs: Long, durationMs: Long): Long =
        if (durationMs > 0L) targetMs.coerceIn(0L, durationMs) else targetMs.coerceAtLeast(0L)

    fun computeDoubleTapSeek(
        currentPosMs: Long,
        durationMs: Long,
        stepMs: Long,
        forward: Boolean,
    ): Long {
        val delta = if (forward) stepMs else -stepMs
        return computeSafeSeekTarget(currentPosMs + delta, durationMs)
    }

    /**
     * Chains rapid ±10s skip presses/double-taps off the last pending seek target within [windowMs]
     * so decoders that seek asynchronously never lose repeated skip requests.
     */
    fun resolveAccumulatedSkipTarget(
        currentPosMs: Long,
        lastSeekTargetMs: Long,
        lastSeekAtMs: Long,
        nowMs: Long,
        durationMs: Long,
        stepMs: Long,
        forward: Boolean,
        windowMs: Long = 1_200L,
    ): Long {
        val usePending = lastSeekAtMs > 0L && (nowMs - lastSeekAtMs) in 0L..windowMs
        val basePos = if (usePending) lastSeekTargetMs else currentPosMs.coerceAtLeast(0L)
        return computeDoubleTapSeek(basePos, durationMs, stepMs, forward)
    }

    /** Returns true when a seek to >= 5s unexpectedly snapped back near 00:00. */
    fun isSeekSnapBack(requestedMs: Long, actualMs: Long): Boolean =
        requestedMs >= 5_000L && actualMs < 1_000L

    /** Prevents delayed STATE_READY from overwriting a manual user seek with a saved resume offset. */
    fun shouldApplyResumeSeek(
        resumeAppliedForUri: String,
        currentUri: String,
        userSeekedForUri: String,
    ): Boolean = currentUri.isNotBlank() && resumeAppliedForUri != currentUri && userSeekedForUri != currentUri

    /**
     * Guards the periodic progress poll against flashing a stale pre-seek position right after
     * `seekTo()`, while still allowing real positions through after [graceWindowMs] so genuine
     * snap-backs can be detected and handled.
     */
    fun shouldAcceptPositionUpdate(
        nowMs: Long,
        lastSeekAtMs: Long,
        lastSeekTargetMs: Long,
        reportedPosMs: Long,
        graceWindowMs: Long = 700L,
    ): Boolean {
        if (lastSeekAtMs <= 0L) return true
        val elapsed = nowMs - lastSeekAtMs
        if (elapsed !in 0L until graceWindowMs) return true
        return abs(reportedPosMs - lastSeekTargetMs) <= 2_500L
    }

    fun computeSwipeLevel(currentLevel: Float, dragDeltaPx: Float, screenHeightPx: Float): Float {
        if (screenHeightPx <= 1f) return currentLevel.coerceIn(0f, 1f)
        val sensitivity = 1.45f
        val change = (-dragDeltaPx / screenHeightPx) * sensitivity
        return (currentLevel + change).coerceIn(0f, 1f)
    }

    fun computeTargetVolumeStep(level: Float, maxVolume: Int): Int {
        if (maxVolume <= 0) return 0
        val clamped = level.coerceIn(0f, 1f)
        val pct = (clamped * 100f).roundToInt()
        if (pct <= 0) return 0
        return (clamped * maxVolume.toFloat()).roundToInt().coerceIn(1, maxVolume)
    }

    fun isVolumeMuted(level: Float, targetStep: Int): Boolean =
        targetStep <= 0 || (level.coerceIn(0f, 1f) * 100f).roundToInt() <= 0

    fun computeHorizontalSeekTarget(
        startPosMs: Long,
        durationMs: Long,
        dragDeltaPx: Float,
        screenWidthPx: Float,
    ): Long {
        if (durationMs <= 0L || screenWidthPx <= 1f) return startPosMs.coerceAtLeast(0L)
        // Full-width swipe scrubs up to 180s (or full duration if shorter).
        val fullRangeMs = min(durationMs, 180_000L).coerceAtLeast(15_000L)
        val deltaMs = ((dragDeltaPx / screenWidthPx) * fullRangeMs).toLong()
        return (startPosMs + deltaMs).coerceIn(0L, durationMs)
    }

    fun clampZoom(scale: Float, minZoom: Float = 1f, maxZoom: Float = 8f): Float =
        scale.coerceIn(minZoom, maxZoom)

    fun wrapRotationDegrees(degrees: Float): Float {
        val mod = degrees % 360f
        return if (mod < 0f) mod + 360f else mod
    }

    fun clampEqBandLevel(levelMb: Int, minMb: Int, maxMb: Int): Short =
        levelMb.coerceIn(minMb, maxMb).toShort()

    fun shouldResumeSavedPosition(savedMs: Long, durationMs: Long): Boolean {
        if (durationMs <= 15_000L || savedMs <= 5_000L) return false
        return savedMs < (durationMs * 0.94f).toLong()
    }

    fun nextRepeatMode(current: AudioRepeatMode): AudioRepeatMode = when (current) {
        AudioRepeatMode.OFF -> AudioRepeatMode.ALL
        AudioRepeatMode.ALL -> AudioRepeatMode.ONE
        AudioRepeatMode.ONE -> AudioRepeatMode.OFF
    }

    fun nextScaleMode(current: VideoScaleMode): VideoScaleMode {
        val entries = VideoScaleMode.entries
        return entries[(current.ordinal + 1) % entries.size]
    }

    /** Returns the target index for explicit Next, or null when current item should simply restart at 0ms. */
    fun resolveNextVideoIndex(currentIndex: Int, queueSize: Int): Int? {
        if (queueSize <= 1) return null
        return if (currentIndex + 1 < queueSize) currentIndex + 1 else 0
    }

    /**
     * Returns the previous playlist index when at the beginning of a track (>4s restarts current track instead),
     * or null when the current track should seek back to 0ms.
     */
    fun resolvePreviousVideoIndex(currentIndex: Int, positionMs: Long, queueSize: Int): Int? {
        if (queueSize <= 1 || positionMs > 4_000L || currentIndex <= 0) return null
        return currentIndex - 1
    }

    /** Returns true only when an incoming audio queue request matches the exact active queue order and track index. */
    fun shouldReuseAudioQueue(
        isActive: Boolean,
        currentUris: List<String>,
        requestedUris: List<String>,
        currentIndex: Int,
        requestedIndex: Int,
    ): Boolean = isActive && currentIndex == requestedIndex && currentUris == requestedUris

    /** Formats an equalizer center frequency cleanly (e.g. 230 -> "230 Hz", 3600 -> "3.6 kHz", 14000 -> "14 kHz"). */
    fun formatEqFrequency(centerFreqHz: Int): String {
        if (centerFreqHz < 1000) return "${centerFreqHz.coerceAtLeast(0)} Hz"
        val tenths = ((centerFreqHz / 100.0).roundToInt())
        val whole = tenths / 10
        val frac = tenths % 10
        return if (frac == 0) "$whole kHz" else "$whole.$frac kHz"
    }

    /** Normalizes an equalizer band millibel level into 0f..1f for vertical fader rendering. */
    fun eqLevelToFraction(levelMb: Int, minMb: Int, maxMb: Int): Float {
        if (maxMb <= minMb) return 0.5f
        return ((levelMb - minMb).toFloat() / (maxMb - minMb).toFloat()).coerceIn(0f, 1f)
    }

    /** Converts a 0f..1f fader fraction back into a clamped equalizer millibel level snapped to 0.5 dB steps. */
    fun fractionToEqLevel(fraction: Float, minMb: Int, maxMb: Int): Int {
        if (maxMb <= minMb) return minMb
        val raw = minMb + fraction.coerceIn(0f, 1f) * (maxMb - minMb)
        val stepped = if (maxMb - minMb >= 200) (raw / 50f).roundToInt() * 50 else raw.roundToInt()
        return stepped.coerceIn(minMb, maxMb)
    }

    /** Formats a compact signed dB readout above vertical EQ faders (e.g. "0", "+3.5", "-2.0"). */
    fun formatEqDbCompact(levelMb: Int): String {
        val tenths = (levelMb / 10f).roundToInt()
        if (tenths == 0) return "0"
        val sign = if (tenths > 0) "+" else "−"
        val absTenths = abs(tenths)
        return "$sign${absTenths / 10}.${absTenths % 10}"
    }

    /**
     * Resolves hardware EQ band levels from saved raw CSV values, falling back to [preset]'s curve
     * when saved bands are blank or mismatched in length (e.g. synced/restored from another device).
     */
    fun resolveEqBands(savedBandsRaw: String?, preset: EqPreset, count: Int): List<Int> {
        if (count <= 0) return emptyList()
        val parsed = savedBandsRaw
            ?.split(",")
            ?.mapNotNull { it.trim().toIntOrNull() }
        if (parsed != null && parsed.size == count) return parsed
        return if (preset != EqPreset.CUSTOM) {
            List(count) { i -> preset.bandsMb.getOrElse(i) { 0 } }
        } else {
            List(count) { 0 }
        }
    }

    /**
     * Resolves whether a seek is moving forward relative to the active pending seek target
     * (when inside the rapid-skip window) instead of a stale pre-seek decoder position.
     */
    fun resolveSeekDirection(
        targetMs: Long,
        currentPosMs: Long,
        lastSeekTargetMs: Long,
        lastSeekAtMs: Long,
        nowMs: Long,
        windowMs: Long = 1_200L,
    ): Boolean {
        val usePending = lastSeekAtMs > 0L && (nowMs - lastSeekAtMs) in 0L..windowMs
        val basePos = if (usePending) lastSeekTargetMs else currentPosMs.coerceAtLeast(0L)
        return targetMs >= basePos
    }

    /** Snaps video speed slider values to the nearest 0.05× step without downward truncation bias. */
    fun snapVideoSpeed(rawSpeed: Float): Float =
        ((rawSpeed * 20f).roundToInt() / 20f).coerceIn(0.25f, 3f)

    /** Resolves subtitle MIME type using the display filename first (for opaque SAF URIs), then content type. */
    fun guessSubtitleMime(nameOrUri: String, contentType: String = ""): String {
        val ext = nameOrUri.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase()
        val mime = contentType.substringBefore(';').trim().lowercase()
        return when {
            ext == "vtt" || mime == "text/vtt" -> "text/vtt"
            ext == "ass" || ext == "ssa" || mime == "text/x-ssa" || mime == "text/x-ass" -> "text/x-ssa"
            ext == "ttml" || ext == "xml" || mime == "application/ttml+xml" -> "application/ttml+xml"
            else -> "application/x-subrip"
        }
    }

    data class CachedSeekRepairEntry(
        val path: String,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
    )

    /** Returns true for local/content/file URIs that can be remuxed locally for seeking; skips live/remote HTTP URLs. */
    fun isRepairableLocalUri(uri: String): Boolean {
        val trimmed = uri.trim()
        if (trimmed.isBlank()) return false
        val low = trimmed.lowercase()
        return low.startsWith("content://") || low.startsWith("file://") || trimmed.startsWith("/")
    }

    /** Builds a deterministic cache key from original URI and byte size so edited/replaced files never reuse stale caches. */
    fun buildSeekRepairCacheKey(uri: String, sizeBytes: Long): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest("$uri|$sizeBytes".toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    /** Resolves which timestamp to seek to once an on-play seek-repaired file replaces the unseekable stream. */
    fun resolvePostRepairSeekPosition(
        requestedTargetMs: Long?,
        livePlayerPosMs: Long,
        durationMs: Long,
    ): Long {
        val raw = if (requestedTargetMs != null && requestedTargetMs > 0L) requestedTargetMs else livePlayerPosMs
        return computeSafeSeekTarget(raw, durationMs)
    }

    /** Plans oldest-first LRU eviction for the on-play seek repair cache directory, always preserving [keepPath]. */
    fun selectSeekRepairEvictionPaths(
        entries: List<CachedSeekRepairEntry>,
        keepPath: String = "",
        maxFiles: Int = 3,
        maxTotalBytes: Long = 600L * 1024L * 1024L,
    ): List<String> {
        val ordered = entries.sortedBy { it.lastModifiedMs }
        val evict = mutableListOf<String>()
        val remaining = ordered.toMutableList()
        while (remaining.size > maxFiles || remaining.sumOf { it.sizeBytes.coerceAtLeast(0L) } > maxTotalBytes) {
            val victimIdx = remaining.indexOfFirst { it.path != keepPath }
            if (victimIdx < 0) break
            evict += remaining.removeAt(victimIdx).path
        }
        return evict
    }
}

/** Lightweight persistence for playback speed, resume positions, favorites, and equalizer state. */
object PlayerPrefs {
    private const val FILE = "ark_media_player"
    private const val KEY_VIDEO_SPEED = "video_speed"
    private const val KEY_AUDIO_SPEED = "audio_speed"
    private const val KEY_AUDIO_PITCH = "audio_pitch"
    private const val KEY_SCALE_MODE = "video_scale_mode"
    private const val KEY_REPEAT_MODE = "audio_repeat_mode"
    private const val KEY_SHUFFLE = "audio_shuffle"
    private const val KEY_EQ_ENABLED = "eq_enabled"
    private const val KEY_EQ_PRESET = "eq_preset"
    private const val KEY_EQ_BANDS = "eq_bands"
    private const val KEY_BASS_BOOST = "bass_boost"
    private const val KEY_FAVORITES = "audio_favorites"
    private const val KEY_FAV_META = "audio_favorites_meta"
    private const val KEY_BG_VIDEO_AUDIO = "video_bg_audio"
    private const val KEY_VISIBLE_CONTROLS = "video_visible_controls"
    private const val KEY_SKIP_AS_PREV_NEXT = "video_skip_as_prev_next"
    private const val KEY_PREV_NEXT_AS_SKIP = "video_prev_next_as_skip"
    private const val KEY_LM_VIDEO_VIEW = "local_media_video_view"
    private const val KEY_LM_SORT = "local_media_sort"
    private const val KEY_LM_AUDIO_SECTION = "local_media_audio_section"
    private const val KEY_LM_PLAYLISTS = "local_media_playlists"
    private const val KEY_UPDATED_AT = "sync_updated_at"
    private const val KEY_SCALAR_META = "sync_scalar_meta"
    private const val KEY_RESUME_PREFIX = "resume_"
    private const val KEY_RESUME_ORDER = "resume_keys"
    private const val MAX_RESUME_ENTRIES = 120

    private const val SCALAR_VIDEO_SPEED = "videoSpeed"
    private const val SCALAR_AUDIO_SPEED = "audioSpeed"
    private const val SCALAR_AUDIO_PITCH = "audioPitch"
    private const val SCALAR_SCALE_MODE = "scaleMode"
    private const val SCALAR_REPEAT_MODE = "repeatMode"
    private const val SCALAR_SHUFFLE = "shuffle"
    private const val SCALAR_BG_VIDEO_AUDIO = "bgVideoAudio"
    private const val SCALAR_EQ_ENABLED = "eqEnabled"
    private const val SCALAR_EQ_PRESET = "eqPreset"
    private const val SCALAR_EQ_BANDS = "eqBands"
    private const val SCALAR_BASS_BOOST = "bassBoost"
    private const val SCALAR_VISIBLE_CONTROLS = "videoVisibleControls"
    private const val SCALAR_PREV_NEXT_AS_SKIP = "videoPrevNextAsSkip"
    private const val SCALAR_LM_VIDEO_VIEW = "localMediaVideoView"
    private const val SCALAR_LM_SORT = "localMediaSort"
    private const val SCALAR_LM_AUDIO_SECTION = "localMediaAudioSection"

    private val SCALAR_TO_SP_KEY = mapOf(
        SCALAR_VIDEO_SPEED to KEY_VIDEO_SPEED,
        SCALAR_AUDIO_SPEED to KEY_AUDIO_SPEED,
        SCALAR_AUDIO_PITCH to KEY_AUDIO_PITCH,
        SCALAR_SCALE_MODE to KEY_SCALE_MODE,
        SCALAR_REPEAT_MODE to KEY_REPEAT_MODE,
        SCALAR_SHUFFLE to KEY_SHUFFLE,
        SCALAR_BG_VIDEO_AUDIO to KEY_BG_VIDEO_AUDIO,
        SCALAR_EQ_ENABLED to KEY_EQ_ENABLED,
        SCALAR_EQ_PRESET to KEY_EQ_PRESET,
        SCALAR_EQ_BANDS to KEY_EQ_BANDS,
        SCALAR_BASS_BOOST to KEY_BASS_BOOST,
        SCALAR_VISIBLE_CONTROLS to KEY_VISIBLE_CONTROLS,
        SCALAR_PREV_NEXT_AS_SKIP to KEY_PREV_NEXT_AS_SKIP,
        SCALAR_LM_VIDEO_VIEW to KEY_LM_VIDEO_VIEW,
        SCALAR_LM_SORT to KEY_LM_SORT,
        SCALAR_LM_AUDIO_SECTION to KEY_LM_AUDIO_SECTION,
    )

    private val _syncRevision = MutableStateFlow(0)
    val syncRevision: StateFlow<Int> = _syncRevision.asStateFlow()

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private fun readScalarTimestamps(ctx: Context): LinkedHashMap<String, Long> {
        val p = prefs(ctx)
        val out = LinkedHashMap<String, Long>()
        val raw = p.getString(KEY_SCALAR_META, null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                val obj = org.json.JSONObject(raw)
                obj.keys().forEach { k ->
                    if (k in SCALAR_TO_SP_KEY) {
                        val ts = obj.optLong(k, 0L)
                        if (ts > 0L) out[k] = ts
                    }
                }
            }
        }
        val legacyAt = p.getLong(KEY_UPDATED_AT, 0L)
        if (legacyAt > 0L) {
            SCALAR_TO_SP_KEY.forEach { (scalarKey, spKey) ->
                if (scalarKey !in out && p.contains(spKey)) {
                    out[scalarKey] = legacyAt
                }
            }
        }
        return out
    }

    private fun encodeScalarTimestamps(map: Map<String, Long>): String {
        val obj = org.json.JSONObject()
        map.forEach { (k, ts) ->
            if (k in SCALAR_TO_SP_KEY && ts > 0L) obj.put(k, ts)
        }
        return obj.toString()
    }

    private fun touchScalarAndNotify(ctx: Context, scalarKey: String) {
        val p = prefs(ctx)
        val meta = readScalarTimestamps(ctx)
        val now = System.currentTimeMillis()
        val next = maxOf(now, (meta[scalarKey] ?: 0L) + 1L)
        meta[scalarKey] = next
        val maxAt = maxOf(p.getLong(KEY_UPDATED_AT, 0L), next)
        p.edit()
            .putString(KEY_SCALAR_META, encodeScalarTimestamps(meta))
            .putLong(KEY_UPDATED_AT, maxAt)
            .apply()
        runCatching { dev.vis.ark.sync.LocalSync.settingsChanged() }
    }

    fun getUpdatedAt(ctx: Context): Long = prefs(ctx).getLong(KEY_UPDATED_AT, 0L)

    fun getVideoSpeed(ctx: Context): Float = prefs(ctx).getFloat(KEY_VIDEO_SPEED, 1f).coerceIn(0.25f, 3f)
    fun setVideoSpeed(ctx: Context, speed: Float) {
        prefs(ctx).edit().putFloat(KEY_VIDEO_SPEED, speed.coerceIn(0.25f, 3f)).apply()
        touchScalarAndNotify(ctx, SCALAR_VIDEO_SPEED)
    }

    fun getAudioSpeed(ctx: Context): Float = prefs(ctx).getFloat(KEY_AUDIO_SPEED, 1f).coerceIn(0.5f, 2.5f)
    fun setAudioSpeed(ctx: Context, speed: Float) {
        prefs(ctx).edit().putFloat(KEY_AUDIO_SPEED, speed.coerceIn(0.5f, 2.5f)).apply()
        touchScalarAndNotify(ctx, SCALAR_AUDIO_SPEED)
    }

    fun getAudioPitch(ctx: Context): Float = prefs(ctx).getFloat(KEY_AUDIO_PITCH, 1f).coerceIn(0.5f, 2f)
    fun setAudioPitch(ctx: Context, pitch: Float) {
        prefs(ctx).edit().putFloat(KEY_AUDIO_PITCH, pitch.coerceIn(0.5f, 2f)).apply()
        touchScalarAndNotify(ctx, SCALAR_AUDIO_PITCH)
    }

    fun getScaleMode(ctx: Context): VideoScaleMode {
        val name = prefs(ctx).getString(KEY_SCALE_MODE, VideoScaleMode.FIT.name)
        return VideoScaleMode.entries.firstOrNull { it.name == name } ?: VideoScaleMode.FIT
    }

    fun setScaleMode(ctx: Context, mode: VideoScaleMode) {
        prefs(ctx).edit().putString(KEY_SCALE_MODE, mode.name).apply()
        touchScalarAndNotify(ctx, SCALAR_SCALE_MODE)
    }

    fun getRepeatMode(ctx: Context): AudioRepeatMode {
        val name = prefs(ctx).getString(KEY_REPEAT_MODE, AudioRepeatMode.OFF.name)
        return AudioRepeatMode.entries.firstOrNull { it.name == name } ?: AudioRepeatMode.OFF
    }

    fun setRepeatMode(ctx: Context, mode: AudioRepeatMode) {
        prefs(ctx).edit().putString(KEY_REPEAT_MODE, mode.name).apply()
        touchScalarAndNotify(ctx, SCALAR_REPEAT_MODE)
    }

    fun getShuffle(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_SHUFFLE, false)
    fun setShuffle(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_SHUFFLE, enabled).apply()
        touchScalarAndNotify(ctx, SCALAR_SHUFFLE)
    }

    fun getBackgroundVideoAudio(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_BG_VIDEO_AUDIO, false)
    fun setBackgroundVideoAudio(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_BG_VIDEO_AUDIO, enabled).apply()
        touchScalarAndNotify(ctx, SCALAR_BG_VIDEO_AUDIO)
    }

    fun getVisibleVideoControls(ctx: Context): Set<VideoPlayerControl> {
        val raw = prefs(ctx).getString(KEY_VISIBLE_CONTROLS, null) ?: return VideoPlayerControl.defaultVisible
        if (raw.isEmpty()) return emptySet()
        val ids = raw.split(",").toSet()
        return VideoPlayerControl.entries.filter { it.id in ids }.toSet()
    }

    fun setVisibleVideoControls(ctx: Context, controls: Set<VideoPlayerControl>) {
        prefs(ctx).edit().putString(KEY_VISIBLE_CONTROLS, controls.joinToString(",") { it.id }).apply()
        touchScalarAndNotify(ctx, SCALAR_VISIBLE_CONTROLS)
    }

    fun getVideoPrevNextAsSkip(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_PREV_NEXT_AS_SKIP, false)
    fun setVideoPrevNextAsSkip(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit()
            .putBoolean(KEY_PREV_NEXT_AS_SKIP, enabled)
            .putBoolean(KEY_SKIP_AS_PREV_NEXT, !enabled)
            .apply()
        touchScalarAndNotify(ctx, SCALAR_PREV_NEXT_AS_SKIP)
        runCatching { ArkVideoHub.reloadFromPrefsIfActive(ctx) }
    }

    fun getVideoSkipAsPrevNext(ctx: Context): Boolean = !getVideoPrevNextAsSkip(ctx)
    fun setVideoSkipAsPrevNext(ctx: Context, enabled: Boolean) {
        setVideoPrevNextAsSkip(ctx, !enabled)
    }

    fun getEqEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_EQ_ENABLED, false)
    fun setEqEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_EQ_ENABLED, enabled).apply()
        touchScalarAndNotify(ctx, SCALAR_EQ_ENABLED)
    }

    fun getEqPreset(ctx: Context): EqPreset {
        val name = prefs(ctx).getString(KEY_EQ_PRESET, EqPreset.FLAT.name)
        return EqPreset.entries.firstOrNull { it.name == name } ?: EqPreset.FLAT
    }

    fun setEqPreset(ctx: Context, preset: EqPreset) {
        prefs(ctx).edit().putString(KEY_EQ_PRESET, preset.name).apply()
        touchScalarAndNotify(ctx, SCALAR_EQ_PRESET)
    }

    fun getEqBands(ctx: Context, count: Int): List<Int> =
        PlayerUtils.resolveEqBands(prefs(ctx).getString(KEY_EQ_BANDS, null), getEqPreset(ctx), count)

    fun setEqBands(ctx: Context, bands: List<Int>) {
        prefs(ctx).edit().putString(KEY_EQ_BANDS, bands.joinToString(",")).apply()
        touchScalarAndNotify(ctx, SCALAR_EQ_BANDS)
    }

    fun getBassBoost(ctx: Context): Int = prefs(ctx).getInt(KEY_BASS_BOOST, 0).coerceIn(0, 1000)
    fun setBassBoost(ctx: Context, strength: Int) {
        prefs(ctx).edit().putInt(KEY_BASS_BOOST, strength.coerceIn(0, 1000)).apply()
        touchScalarAndNotify(ctx, SCALAR_BASS_BOOST)
    }

    fun getLocalMediaVideoView(ctx: Context): LocalMediaVideoView {
        val raw = prefs(ctx).getString(KEY_LM_VIDEO_VIEW, LocalMediaVideoView.ALL.name)
        return LocalMediaVideoView.entries.firstOrNull { it.name == raw } ?: LocalMediaVideoView.ALL
    }
    fun setLocalMediaVideoView(ctx: Context, view: LocalMediaVideoView) {
        prefs(ctx).edit().putString(KEY_LM_VIDEO_VIEW, view.name).apply()
        touchScalarAndNotify(ctx, SCALAR_LM_VIDEO_VIEW)
    }

    fun getLocalMediaSort(ctx: Context): LocalMediaSort {
        val raw = prefs(ctx).getString(KEY_LM_SORT, LocalMediaSort.NEWEST.name)
        return LocalMediaSort.entries.firstOrNull { it.name == raw } ?: LocalMediaSort.NEWEST
    }
    fun setLocalMediaSort(ctx: Context, sort: LocalMediaSort) {
        prefs(ctx).edit().putString(KEY_LM_SORT, sort.name).apply()
        touchScalarAndNotify(ctx, SCALAR_LM_SORT)
    }

    fun getLocalMediaAudioSection(ctx: Context): LocalMediaAudioSection {
        val raw = prefs(ctx).getString(KEY_LM_AUDIO_SECTION, LocalMediaAudioSection.SONGS.name)
        return LocalMediaAudioSection.entries.firstOrNull { it.name == raw } ?: LocalMediaAudioSection.SONGS
    }
    fun setLocalMediaAudioSection(ctx: Context, section: LocalMediaAudioSection) {
        prefs(ctx).edit().putString(KEY_LM_AUDIO_SECTION, section.name).apply()
        touchScalarAndNotify(ctx, SCALAR_LM_AUDIO_SECTION)
    }

    private fun readAllPlaylists(ctx: Context): List<LocalMediaPlaylist> =
        LocalMediaUtils.decodePlaylists(prefs(ctx).getString(KEY_LM_PLAYLISTS, null))

    fun getPlaylists(ctx: Context): List<LocalMediaPlaylist> =
        readAllPlaylists(ctx).filterNot { it.deleted }.sortedBy { it.name.lowercase() }

    private fun saveAllPlaylists(ctx: Context, playlists: List<LocalMediaPlaylist>) {
        prefs(ctx).edit()
            .putString(KEY_LM_PLAYLISTS, LocalMediaUtils.encodePlaylists(playlists))
            .apply()
        runCatching { dev.vis.ark.sync.LocalSync.settingsChanged() }
    }

    fun createPlaylist(ctx: Context, name: String, initialUris: List<String> = emptyList()): LocalMediaPlaylist? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return null
        val playlist = LocalMediaPlaylist(
            id = java.util.UUID.randomUUID().toString(),
            name = trimmed,
            uris = initialUris.distinct(),
            updatedAt = System.currentTimeMillis(),
            deleted = false,
        )
        saveAllPlaylists(ctx, readAllPlaylists(ctx) + playlist)
        return playlist
    }

    fun renamePlaylist(ctx: Context, id: String, newName: String): Boolean {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return false
        var changed = false
        val now = System.currentTimeMillis()
        val updated = readAllPlaylists(ctx).map { pl ->
            if (pl.id == id && !pl.deleted && pl.name != trimmed) {
                changed = true
                pl.copy(name = trimmed, updatedAt = now)
            } else {
                pl
            }
        }
        if (changed) saveAllPlaylists(ctx, updated)
        return changed
    }

    fun deletePlaylist(ctx: Context, id: String) {
        val now = System.currentTimeMillis()
        val updated = readAllPlaylists(ctx).map { pl ->
            if (pl.id == id) pl.copy(deleted = true, updatedAt = now) else pl
        }
        saveAllPlaylists(ctx, updated)
    }

    fun addTrackToPlaylist(ctx: Context, playlistId: String, uri: String) {
        if (uri.isBlank()) return
        val now = System.currentTimeMillis()
        val updated = readAllPlaylists(ctx).map { pl ->
            if (pl.id == playlistId && uri !in pl.uris) {
                pl.copy(uris = pl.uris + uri, deleted = false, updatedAt = now)
            } else {
                pl
            }
        }
        saveAllPlaylists(ctx, updated)
    }

    fun removeTrackFromPlaylist(ctx: Context, playlistId: String, uri: String) {
        val now = System.currentTimeMillis()
        val updated = readAllPlaylists(ctx).map { pl ->
            if (pl.id == playlistId) {
                pl.copy(uris = pl.uris.filterNot { it == uri }, updatedAt = now)
            } else {
                pl
            }
        }
        saveAllPlaylists(ctx, updated)
    }

    private fun readFavoriteStates(ctx: Context): LinkedHashMap<String, dev.vis.ark.sync.LocalSyncMerge.FavoriteSyncEntry> {
        val p = prefs(ctx)
        val out = LinkedHashMap<String, dev.vis.ark.sync.LocalSyncMerge.FavoriteSyncEntry>()
        val raw = p.getString(KEY_FAV_META, null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                val obj = org.json.JSONObject(raw)
                obj.keys().forEach { uri ->
                    if (uri.isBlank()) return@forEach
                    val entry = obj.optJSONObject(uri) ?: return@forEach
                    out[uri] = dev.vis.ark.sync.LocalSyncMerge.FavoriteSyncEntry(
                        liked = entry.optBoolean("liked", false),
                        updatedAt = entry.optLong("at", 1L).coerceAtLeast(1L),
                    )
                }
            }
        }
        val fallbackAt = getUpdatedAt(ctx).coerceAtLeast(1L)
        getFavorites(ctx).forEach { uri ->
            if (uri.isNotBlank() && uri !in out) {
                out[uri] = dev.vis.ark.sync.LocalSyncMerge.FavoriteSyncEntry(liked = true, updatedAt = fallbackAt)
            }
        }
        return out
    }

    private fun encodeFavoriteStates(states: Map<String, dev.vis.ark.sync.LocalSyncMerge.FavoriteSyncEntry>): String {
        val obj = org.json.JSONObject()
        states.forEach { (uri, entry) ->
            if (uri.isNotBlank()) {
                obj.put(
                    uri,
                    org.json.JSONObject()
                        .put("liked", entry.liked)
                        .put("at", entry.updatedAt),
                )
            }
        }
        return obj.toString()
    }

    fun getFavorites(ctx: Context): Set<String> =
        prefs(ctx).getStringSet(KEY_FAVORITES, emptySet())?.toSet() ?: emptySet()

    fun toggleFavorite(ctx: Context, uri: String): Boolean {
        if (uri.isBlank()) return false
        val states = readFavoriteStates(ctx)
        val added = !(states[uri]?.liked ?: (uri in getFavorites(ctx)))
        val now = System.currentTimeMillis()
        states[uri] = dev.vis.ark.sync.LocalSyncMerge.FavoriteSyncEntry(liked = added, updatedAt = now)
        val active = states.filterValues { it.liked }.keys.toSet()
        prefs(ctx).edit()
            .putStringSet(KEY_FAVORITES, active)
            .putString(KEY_FAV_META, encodeFavoriteStates(states))
            .apply()
        runCatching { dev.vis.ark.sync.LocalSync.settingsChanged() }
        return added
    }

    /** Exports portable media player preferences & favorites for Local Sync and Encrypted Backup. */
    fun exportSyncJson(ctx: Context): org.json.JSONObject {
        val p = prefs(ctx)
        val states = readFavoriteStates(ctx)
        val favs = org.json.JSONArray()
        states.filterValues { it.liked }.keys.sorted().forEach { favs.put(it) }
        val favStatesObj = org.json.JSONObject()
        states.forEach { (uri, entry) ->
            favStatesObj.put(
                uri,
                org.json.JSONObject()
                    .put("liked", entry.liked)
                    .put("at", entry.updatedAt),
            )
        }
        val scalarMeta = readScalarTimestamps(ctx)
        val scalarMetaObj = org.json.JSONObject()
        scalarMeta.forEach { (k, ts) -> scalarMetaObj.put(k, ts) }
        val maxScalarAt = maxOf(p.getLong(KEY_UPDATED_AT, 0L), scalarMeta.values.maxOrNull() ?: 0L)
        val bandsRaw = p.getString(KEY_EQ_BANDS, "").orEmpty()
        return org.json.JSONObject()
            .put("updatedAt", maxScalarAt)
            .put("scalarTimestamps", scalarMetaObj)
            .put(SCALAR_VIDEO_SPEED, getVideoSpeed(ctx).toDouble())
            .put(SCALAR_AUDIO_SPEED, getAudioSpeed(ctx).toDouble())
            .put(SCALAR_AUDIO_PITCH, getAudioPitch(ctx).toDouble())
            .put(SCALAR_SCALE_MODE, getScaleMode(ctx).name)
            .put(SCALAR_REPEAT_MODE, getRepeatMode(ctx).name)
            .put(SCALAR_SHUFFLE, getShuffle(ctx))
            .put(SCALAR_BG_VIDEO_AUDIO, getBackgroundVideoAudio(ctx))
            .put(SCALAR_EQ_ENABLED, getEqEnabled(ctx))
            .put(SCALAR_EQ_PRESET, getEqPreset(ctx).name)
            .put(SCALAR_EQ_BANDS, bandsRaw)
            .put(SCALAR_BASS_BOOST, getBassBoost(ctx))
            .put(SCALAR_VISIBLE_CONTROLS, getVisibleVideoControls(ctx).joinToString(",") { it.id })
            .put("videoSkipAsPrevNext", getVideoSkipAsPrevNext(ctx))
            .put(SCALAR_PREV_NEXT_AS_SKIP, getVideoPrevNextAsSkip(ctx))
            .put(SCALAR_LM_VIDEO_VIEW, getLocalMediaVideoView(ctx).name)
            .put(SCALAR_LM_SORT, getLocalMediaSort(ctx).name)
            .put(SCALAR_LM_AUDIO_SECTION, getLocalMediaAudioSection(ctx).name)
            .put("localMediaPlaylists", org.json.JSONArray(LocalMediaUtils.encodePlaylists(readAllPlaylists(ctx))))
            .put("favorites", favs)
            .put("favoriteStates", favStatesObj)
    }

    /** Applies merged media player preferences received from Local Sync or Encrypted Backup. */
    fun importSyncJson(
        ctx: Context,
        o: org.json.JSONObject,
        forceReplace: Boolean = false,
        stampRestoredKeysAt: Long = 0L,
    ) {
        val localAt = getUpdatedAt(ctx)
        val remoteAt = o.optLong("updatedAt", 0L)
        val applyLegacyFavs = forceReplace || remoteAt >= localAt
        val p = prefs(ctx)
        val localScalarValues = LinkedHashMap<String, Any>().apply {
            put(SCALAR_VIDEO_SPEED, getVideoSpeed(ctx))
            put(SCALAR_AUDIO_SPEED, getAudioSpeed(ctx))
            put(SCALAR_AUDIO_PITCH, getAudioPitch(ctx))
            put(SCALAR_SCALE_MODE, getScaleMode(ctx).name)
            put(SCALAR_REPEAT_MODE, getRepeatMode(ctx).name)
            put(SCALAR_SHUFFLE, getShuffle(ctx))
            put(SCALAR_BG_VIDEO_AUDIO, getBackgroundVideoAudio(ctx))
            put(SCALAR_EQ_ENABLED, getEqEnabled(ctx))
            put(SCALAR_EQ_PRESET, getEqPreset(ctx).name)
            put(SCALAR_EQ_BANDS, p.getString(KEY_EQ_BANDS, "").orEmpty())
            put(SCALAR_BASS_BOOST, getBassBoost(ctx))
            put(SCALAR_VISIBLE_CONTROLS, getVisibleVideoControls(ctx).joinToString(",") { it.id })
            put(SCALAR_PREV_NEXT_AS_SKIP, getVideoPrevNextAsSkip(ctx))
            put(SCALAR_LM_VIDEO_VIEW, getLocalMediaVideoView(ctx).name)
            put(SCALAR_LM_SORT, getLocalMediaSort(ctx).name)
            put(SCALAR_LM_AUDIO_SECTION, getLocalMediaAudioSection(ctx).name)
        }
        val localScalarTs = readScalarTimestamps(ctx)

        val remoteScalarValues = LinkedHashMap<String, Any>()
        if (o.has(SCALAR_VIDEO_SPEED)) remoteScalarValues[SCALAR_VIDEO_SPEED] = o.optDouble(SCALAR_VIDEO_SPEED, 1.0).toFloat().coerceIn(0.25f, 3f)
        if (o.has(SCALAR_AUDIO_SPEED)) remoteScalarValues[SCALAR_AUDIO_SPEED] = o.optDouble(SCALAR_AUDIO_SPEED, 1.0).toFloat().coerceIn(0.5f, 2.5f)
        if (o.has(SCALAR_AUDIO_PITCH)) remoteScalarValues[SCALAR_AUDIO_PITCH] = o.optDouble(SCALAR_AUDIO_PITCH, 1.0).toFloat().coerceIn(0.5f, 2f)
        o.optString(SCALAR_SCALE_MODE).takeIf { it.isNotBlank() && VideoScaleMode.entries.any { m -> m.name == it } }?.let {
            remoteScalarValues[SCALAR_SCALE_MODE] = it
        }
        o.optString(SCALAR_REPEAT_MODE).takeIf { it.isNotBlank() && AudioRepeatMode.entries.any { m -> m.name == it } }?.let {
            remoteScalarValues[SCALAR_REPEAT_MODE] = it
        }
        if (o.has(SCALAR_SHUFFLE)) remoteScalarValues[SCALAR_SHUFFLE] = o.optBoolean(SCALAR_SHUFFLE)
        if (o.has(SCALAR_BG_VIDEO_AUDIO)) remoteScalarValues[SCALAR_BG_VIDEO_AUDIO] = o.optBoolean(SCALAR_BG_VIDEO_AUDIO)
        if (o.has(SCALAR_EQ_ENABLED)) remoteScalarValues[SCALAR_EQ_ENABLED] = o.optBoolean(SCALAR_EQ_ENABLED)
        o.optString(SCALAR_EQ_PRESET).takeIf { it.isNotBlank() && EqPreset.entries.any { pr -> pr.name == it } }?.let {
            remoteScalarValues[SCALAR_EQ_PRESET] = it
        }
        if (o.has(SCALAR_EQ_BANDS)) remoteScalarValues[SCALAR_EQ_BANDS] = o.optString(SCALAR_EQ_BANDS)
        if (o.has(SCALAR_BASS_BOOST)) remoteScalarValues[SCALAR_BASS_BOOST] = o.optInt(SCALAR_BASS_BOOST, 0).coerceIn(0, 1000)
        if (o.has(SCALAR_VISIBLE_CONTROLS)) {
            val ids = o.optString(SCALAR_VISIBLE_CONTROLS, "")
                .split(",")
                .filter { id -> VideoPlayerControl.entries.any { it.id == id } }
            remoteScalarValues[SCALAR_VISIBLE_CONTROLS] = ids.joinToString(",")
        }
        if (o.has(SCALAR_PREV_NEXT_AS_SKIP)) {
            remoteScalarValues[SCALAR_PREV_NEXT_AS_SKIP] = o.optBoolean(SCALAR_PREV_NEXT_AS_SKIP)
        } else if (o.has("videoSkipAsPrevNext")) {
            remoteScalarValues[SCALAR_PREV_NEXT_AS_SKIP] = !o.optBoolean("videoSkipAsPrevNext")
        }
        o.optString(SCALAR_LM_VIDEO_VIEW).takeIf { v -> LocalMediaVideoView.entries.any { it.name == v } }?.let {
            remoteScalarValues[SCALAR_LM_VIDEO_VIEW] = it
        }
        o.optString(SCALAR_LM_SORT).takeIf { v -> LocalMediaSort.entries.any { it.name == v } }?.let {
            remoteScalarValues[SCALAR_LM_SORT] = it
        }
        o.optString(SCALAR_LM_AUDIO_SECTION).takeIf { v -> LocalMediaAudioSection.entries.any { it.name == v } }?.let {
            remoteScalarValues[SCALAR_LM_AUDIO_SECTION] = it
        }

        val remoteTsObj = o.optJSONObject("scalarTimestamps")
        val remoteScalarTs = LinkedHashMap<String, Long>()
        remoteScalarValues.keys.forEach { k ->
            val ts = when {
                remoteTsObj == null -> remoteAt.coerceAtLeast(0L)
                remoteTsObj.has(k) -> remoteTsObj.optLong(k, 0L)
                k == SCALAR_PREV_NEXT_AS_SKIP && remoteTsObj.has("videoSkipAsPrevNext") ->
                    remoteTsObj.optLong("videoSkipAsPrevNext", 0L)
                else -> 0L
            }
            if (ts > 0L) remoteScalarTs[k] = ts
        }

        val mergedScalars = dev.vis.ark.sync.LocalSyncMerge.mergePlayerScalars(
            localValues = localScalarValues,
            localTimestamps = localScalarTs,
            remoteValues = remoteScalarValues,
            remoteTimestamps = remoteScalarTs,
            forceReplace = forceReplace,
        )

        val ed = p.edit()
        var anyUpdated = false
        if (forceReplace) {
            val replacedStates = LinkedHashMap<String, dev.vis.ark.sync.LocalSyncMerge.FavoriteSyncEntry>()
            val stampTs = stampRestoredKeysAt.takeIf { it > 0L }
            val remoteStatesObj = o.optJSONObject("favoriteStates")
            if (remoteStatesObj != null) {
                remoteStatesObj.keys().forEach { uri ->
                    if (uri.isBlank()) return@forEach
                    val entry = remoteStatesObj.optJSONObject(uri) ?: return@forEach
                    replacedStates[uri] = dev.vis.ark.sync.LocalSyncMerge.FavoriteSyncEntry(
                        liked = entry.optBoolean("liked", false),
                        updatedAt = stampTs ?: entry.optLong("at", remoteAt.coerceAtLeast(1L)).coerceAtLeast(1L),
                    )
                }
            } else {
                val ts = stampTs ?: remoteAt.coerceAtLeast(System.currentTimeMillis())
                o.optJSONArray("favorites")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val u = arr.optString(i)
                        if (u.isNotBlank()) {
                            replacedStates[u] = dev.vis.ark.sync.LocalSyncMerge.FavoriteSyncEntry(liked = true, updatedAt = ts)
                        }
                    }
                }
            }
            ed.putStringSet(KEY_FAVORITES, replacedStates.filterValues { it.liked }.keys.toSet())
            ed.putString(KEY_FAV_META, encodeFavoriteStates(replacedStates))
            anyUpdated = true
        } else {
            val localStates = readFavoriteStates(ctx)
            val remoteStatesObj = o.optJSONObject("favoriteStates")
            if (remoteStatesObj != null) {
                val remoteStates = LinkedHashMap<String, dev.vis.ark.sync.LocalSyncMerge.FavoriteSyncEntry>()
                remoteStatesObj.keys().forEach { uri ->
                    if (uri.isBlank()) return@forEach
                    val entry = remoteStatesObj.optJSONObject(uri) ?: return@forEach
                    remoteStates[uri] = dev.vis.ark.sync.LocalSyncMerge.FavoriteSyncEntry(
                        liked = entry.optBoolean("liked", false),
                        updatedAt = entry.optLong("at", 1L).coerceAtLeast(1L),
                    )
                }
                val merged = dev.vis.ark.sync.LocalSyncMerge.mergeFavoriteStates(localStates, remoteStates)
                if (merged != localStates) {
                    ed.putStringSet(KEY_FAVORITES, merged.filterValues { it.liked }.keys.toSet())
                    ed.putString(KEY_FAV_META, encodeFavoriteStates(merged))
                    anyUpdated = true
                }
            } else if (applyLegacyFavs && o.has("favorites")) {
                val legacyRemote = LinkedHashMap<String, dev.vis.ark.sync.LocalSyncMerge.FavoriteSyncEntry>()
                val ts = remoteAt.coerceAtLeast(1L)
                o.optJSONArray("favorites")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val u = arr.optString(i)
                        if (u.isNotBlank()) {
                            legacyRemote[u] = dev.vis.ark.sync.LocalSyncMerge.FavoriteSyncEntry(liked = true, updatedAt = ts)
                        }
                    }
                }
                val merged = dev.vis.ark.sync.LocalSyncMerge.mergeFavoriteStates(localStates, legacyRemote)
                if (merged != localStates) {
                    ed.putStringSet(KEY_FAVORITES, merged.filterValues { it.liked }.keys.toSet())
                    ed.putString(KEY_FAV_META, encodeFavoriteStates(merged))
                    anyUpdated = true
                }
            }
        }

        if (forceReplace || mergedScalars.values != localScalarValues || mergedScalars.timestamps != localScalarTs) {
            mergedScalars.values.forEach { (k, v) ->
                if (!forceReplace && localScalarValues[k] == v) return@forEach
                when (k) {
                    SCALAR_VIDEO_SPEED -> ed.putFloat(KEY_VIDEO_SPEED, (v as Number).toFloat())
                    SCALAR_AUDIO_SPEED -> ed.putFloat(KEY_AUDIO_SPEED, (v as Number).toFloat())
                    SCALAR_AUDIO_PITCH -> ed.putFloat(KEY_AUDIO_PITCH, (v as Number).toFloat())
                    SCALAR_SCALE_MODE -> ed.putString(KEY_SCALE_MODE, v as String)
                    SCALAR_REPEAT_MODE -> ed.putString(KEY_REPEAT_MODE, v as String)
                    SCALAR_SHUFFLE -> ed.putBoolean(KEY_SHUFFLE, v as Boolean)
                    SCALAR_BG_VIDEO_AUDIO -> ed.putBoolean(KEY_BG_VIDEO_AUDIO, v as Boolean)
                    SCALAR_EQ_ENABLED -> ed.putBoolean(KEY_EQ_ENABLED, v as Boolean)
                    SCALAR_EQ_PRESET -> ed.putString(KEY_EQ_PRESET, v as String)
                    SCALAR_EQ_BANDS -> ed.putString(KEY_EQ_BANDS, v as String)
                    SCALAR_BASS_BOOST -> ed.putInt(KEY_BASS_BOOST, (v as Number).toInt())
                    SCALAR_VISIBLE_CONTROLS -> ed.putString(KEY_VISIBLE_CONTROLS, v as String)
                    SCALAR_PREV_NEXT_AS_SKIP -> {
                        val skipMode = v as Boolean
                        ed.putBoolean(KEY_PREV_NEXT_AS_SKIP, skipMode)
                        ed.putBoolean(KEY_SKIP_AS_PREV_NEXT, !skipMode)
                    }
                    SCALAR_LM_VIDEO_VIEW -> ed.putString(KEY_LM_VIDEO_VIEW, v as String)
                    SCALAR_LM_SORT -> ed.putString(KEY_LM_SORT, v as String)
                    SCALAR_LM_AUDIO_SECTION -> ed.putString(KEY_LM_AUDIO_SECTION, v as String)
                }
            }
            val finalTimestamps = if (forceReplace && stampRestoredKeysAt > 0L) {
                val ts = stampRestoredKeysAt.coerceAtLeast(1L)
                LinkedHashMap<String, Long>().apply {
                    mergedScalars.values.keys.forEach { put(it, ts) }
                }
            } else {
                mergedScalars.timestamps
            }
            ed.putString(KEY_SCALAR_META, encodeScalarTimestamps(finalTimestamps))
            val nextUpdatedAt = maxOf(
                localAt,
                finalTimestamps.values.maxOrNull() ?: 0L,
                if (forceReplace) maxOf(remoteAt, stampRestoredKeysAt) else 0L,
            )
            ed.putLong(KEY_UPDATED_AT, nextUpdatedAt)
            anyUpdated = true
        }

        o.optJSONArray("localMediaPlaylists")?.let { arr ->
            val remotePlaylists = LocalMediaUtils.decodePlaylists(arr.toString())
            if (forceReplace) {
                val toStore = if (stampRestoredKeysAt > 0L) {
                    val ts = stampRestoredKeysAt.coerceAtLeast(1L)
                    remotePlaylists.map { it.copy(updatedAt = ts) }
                } else {
                    remotePlaylists
                }
                ed.putString(KEY_LM_PLAYLISTS, LocalMediaUtils.encodePlaylists(toStore))
                anyUpdated = true
            } else {
                val localPlaylists = readAllPlaylists(ctx)
                val mergedPlaylists = LocalMediaUtils.mergePlaylists(localPlaylists, remotePlaylists)
                if (mergedPlaylists != localPlaylists) {
                    ed.putString(KEY_LM_PLAYLISTS, LocalMediaUtils.encodePlaylists(mergedPlaylists))
                    anyUpdated = true
                }
            }
        }

        if (anyUpdated) {
            ed.apply()
            _syncRevision.value += 1
            runCatching { ArkAudioHub.reloadFromPrefsIfActive(ctx) }
            runCatching { ArkVideoHub.reloadFromPrefsIfActive(ctx) }
        }
    }

    fun getResumePosition(ctx: Context, uri: String): Long =
        prefs(ctx).getLong(KEY_RESUME_PREFIX + uri.hashCode(), 0L)

    fun saveResumePosition(ctx: Context, uri: String, posMs: Long, durationMs: Long) {
        val p = prefs(ctx)
        val key = KEY_RESUME_PREFIX + uri.hashCode()
        val order = (p.getString(KEY_RESUME_ORDER, "") ?: "")
            .split("|")
            .filter { it.isNotBlank() && it != key }
            .toMutableList()
        val editor = p.edit()
        if (posMs <= 5_000L || (durationMs > 0L && posMs >= (durationMs * 0.94f).toLong())) {
            editor.remove(key)
        } else {
            editor.putLong(key, posMs)
            order.add(key)
            while (order.size > MAX_RESUME_ENTRIES) {
                editor.remove(order.removeAt(0))
            }
        }
        editor.putString(KEY_RESUME_ORDER, order.joinToString("|")).apply()
    }

    /** Updates persisted favorites, playlists, and resume offset when a local file URI changes after rename. */
    fun remapMediaUri(ctx: Context, oldUri: String, newUri: String) {
        if (oldUri.isBlank() || newUri.isBlank() || oldUri == newUri) return
        val p = prefs(ctx)
        val ed = p.edit()
        val now = System.currentTimeMillis()
        var syncChanged = false

        val states = readFavoriteStates(ctx)
        val oldState = states.remove(oldUri)
        if (oldState != null) {
            states[newUri] = dev.vis.ark.sync.LocalSyncMerge.FavoriteSyncEntry(liked = oldState.liked, updatedAt = now)
            ed.putStringSet(KEY_FAVORITES, states.filterValues { it.liked }.keys.toSet())
            ed.putString(KEY_FAV_META, encodeFavoriteStates(states))
            syncChanged = true
        }

        val playlists = readAllPlaylists(ctx)
        var playlistsChanged = false
        val updatedPlaylists = playlists.map { pl ->
            if (oldUri in pl.uris) {
                playlistsChanged = true
                pl.copy(
                    uris = pl.uris.map { u -> if (u == oldUri) newUri else u }.distinct(),
                    updatedAt = now,
                )
            } else {
                pl
            }
        }
        if (playlistsChanged) {
            ed.putString(KEY_LM_PLAYLISTS, LocalMediaUtils.encodePlaylists(updatedPlaylists))
            syncChanged = true
        }

        val oldResumeKey = KEY_RESUME_PREFIX + oldUri.hashCode()
        val newResumeKey = KEY_RESUME_PREFIX + newUri.hashCode()
        if (p.contains(oldResumeKey) && oldResumeKey != newResumeKey) {
            val pos = p.getLong(oldResumeKey, 0L)
            ed.remove(oldResumeKey)
            if (pos > 0L) ed.putLong(newResumeKey, pos)
            val order = (p.getString(KEY_RESUME_ORDER, "") ?: "")
                .split("|")
                .map { if (it == oldResumeKey) newResumeKey else it }
                .filter { it.isNotBlank() }
                .distinct()
            ed.putString(KEY_RESUME_ORDER, order.joinToString("|"))
        }

        ed.apply()
        if (syncChanged) {
            _syncRevision.value += 1
            runCatching { dev.vis.ark.sync.LocalSync.settingsChanged() }
        }
    }

    /** Removes persisted favorites, playlist references, and resume offset when a local file is deleted. */
    fun removeMediaUri(ctx: Context, uri: String) {
        if (uri.isBlank()) return
        val p = prefs(ctx)
        val ed = p.edit()
        val now = System.currentTimeMillis()
        var syncChanged = false

        val states = readFavoriteStates(ctx)
        val oldState = states[uri]
        if (oldState != null && oldState.liked) {
            states[uri] = dev.vis.ark.sync.LocalSyncMerge.FavoriteSyncEntry(liked = false, updatedAt = now)
            ed.putStringSet(KEY_FAVORITES, states.filterValues { it.liked }.keys.toSet())
            ed.putString(KEY_FAV_META, encodeFavoriteStates(states))
            syncChanged = true
        }

        val playlists = readAllPlaylists(ctx)
        var playlistsChanged = false
        val updatedPlaylists = playlists.map { pl ->
            if (uri in pl.uris) {
                playlistsChanged = true
                pl.copy(
                    uris = pl.uris.filterNot { it == uri },
                    updatedAt = now,
                )
            } else {
                pl
            }
        }
        if (playlistsChanged) {
            ed.putString(KEY_LM_PLAYLISTS, LocalMediaUtils.encodePlaylists(updatedPlaylists))
            syncChanged = true
        }

        val resumeKey = KEY_RESUME_PREFIX + uri.hashCode()
        if (p.contains(resumeKey)) {
            ed.remove(resumeKey)
            val order = (p.getString(KEY_RESUME_ORDER, "") ?: "")
                .split("|")
                .filter { it.isNotBlank() && it != resumeKey }
                .distinct()
            ed.putString(KEY_RESUME_ORDER, order.joinToString("|"))
        }

        ed.apply()
        if (syncChanged) {
            _syncRevision.value += 1
            runCatching { dev.vis.ark.sync.LocalSync.settingsChanged() }
        }
    }
}
