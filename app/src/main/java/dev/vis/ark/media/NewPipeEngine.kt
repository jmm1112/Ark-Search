package dev.vis.ark.media

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Lightweight NewPipeExtractor v0.27.1 bridge backed by HttpURLConnection (no OkHttp dependency).
 * Provides battle-tested Rhino JS signature/n-param deciphering for YouTube plus native extraction
 * for SoundCloud, Bandcamp, PeerTube, and MediaCCC without spawning Python.
 * Strictly skips DRM/encrypted/unplayable streams.
 */
object NewPipeEngine {
    private const val TAG = "ArkNewPipe"
    private const val DEFAULT_UA = "Mozilla/5.0 (Windows NT 10.0; rv:128.0) Gecko/20100101 Firefox/128.0"

    @Volatile private var initialized = false
    private val initLock = Any()

    private class HttpUrlConnDownloader : Downloader() {
        override fun execute(request: Request): Response {
            val conn = (URL(request.url()).openConnection() as HttpURLConnection).apply {
                requestMethod = request.httpMethod()
                connectTimeout = 7_000
                readTimeout = 12_000
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("User-Agent", DEFAULT_UA)
                request.headers().forEach { (k, values) ->
                    if (k.isNotBlank() && values.isNotEmpty()) {
                        setRequestProperty(k, values.joinToString(", "))
                    }
                }
                val data = request.dataToSend()
                if (data != null && data.isNotEmpty()) {
                    doOutput = true
                    setFixedLengthStreamingMode(data.size)
                    outputStream.use { it.write(data) }
                }
            }
            return try {
                val code = conn.responseCode
                val msg = conn.responseMessage.orEmpty()
                if (code == 429) {
                    throw ReCaptchaException("Rate limited (HTTP 429)", request.url())
                }
                val stream = if (code in 200..399) conn.inputStream else conn.errorStream
                val body = stream?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                    out.toString("UTF-8")
                }.orEmpty()
                val headers = LinkedHashMap<String, List<String>>()
                conn.headerFields.forEach { (k, v) ->
                    if (k != null && v != null) headers[k] = v
                }
                Response(code, msg, headers, body, conn.url.toString())
            } finally {
                conn.disconnect()
            }
        }
    }

    fun ensureInitialized(): Boolean {
        if (initialized) return true
        synchronized(initLock) {
            if (initialized) return true
            return runCatching {
                NewPipe.init(HttpUrlConnDownloader(), Localization.DEFAULT)
                initialized = true
                true
            }.onFailure {
                Log.w(TAG, "NewPipe init failed", it)
            }.getOrDefault(false)
        }
    }

    internal fun isSupportedUrl(rawUrl: String): Boolean {
        val low = rawUrl.lowercase(Locale.ROOT)
        return YtdlpEngine.isYouTubeUrl(rawUrl) ||
            "soundcloud.com/" in low ||
            "bandcamp.com/" in low ||
            "media.ccc.de/" in low
    }

    suspend fun probe(pageUrl: String): YtdlpEngine.ProbeOutput? = withContext(Dispatchers.IO) {
        if (!isSupportedUrl(pageUrl)) return@withContext null
        if (!ensureInitialized()) return@withContext null
        val normalized = if (YtdlpEngine.isYouTubeUrl(pageUrl)) YtdlpEngine.normalizeExtractorUrl(pageUrl) else pageUrl
        try {
            val service = ServiceList.all().firstOrNull { svc ->
                runCatching { svc.streamLHFactory.acceptUrl(normalized) }.getOrDefault(false)
            } ?: return@withContext null
            val info = StreamInfo.getInfo(service, normalized)
            mapStreamInfo(normalized, info)
        } catch (t: Throwable) {
            val msg = t.message.orEmpty()
            if (YtdlpEngine.isDrmErrorText(msg)) {
                YtdlpEngine.ProbeOutput(drmDetected = true, drmDetail = "DRM-protected stream")
            } else {
                Log.w(TAG, "NewPipe probe failed for $normalized: ${msg.take(160)}")
                null
            }
        }
    }

    private fun mapStreamInfo(pageUrl: String, info: StreamInfo): YtdlpEngine.ProbeOutput {
        val title = YtdlpEngine.cleanMediaTitle(info.name.orEmpty())
        val dur = info.duration.toInt().coerceAtLeast(0)
        val thumb = info.thumbnails.maxByOrNull { it.width * it.height }?.url.orEmpty()
        val hlsUrl = info.hlsUrl.orEmpty().takeIf { it.startsWith("http") }.orEmpty()

        val audioStreams: List<AudioStream> = info.audioStreams
            .filter { it.isUrl && it.content.startsWith("http") }
            .sortedWith(
                compareByDescending<AudioStream> { it.format?.suffix.equals("m4a", true) }
                    .thenByDescending { it.averageBitrate },
            )
        val bestAudio = audioStreams.firstOrNull()
        val bestAudioKbps = bestAudio?.averageBitrate?.takeIf { it > 0 } ?: 128

        val combined: List<VideoStream> = info.videoStreams.filter { it.isUrl && it.content.startsWith("http") }
        val videoOnly: List<VideoStream> = info.videoOnlyStreams.filter { it.isUrl && it.content.startsWith("http") }
        val bestByHeight = LinkedHashMap<Int, Pair<VideoStream, Boolean>>()

        for (vs in combined + videoOnly) {
            val h = vs.height.takeIf { it in 144..4320 } ?: YtdlpEngine.inferHeightFromHint(vs.resolution)
            if (h <= 0) continue
            val hasA = !vs.isVideoOnly
            val prev = bestByHeight[h]
            val curMp4 = vs.format?.suffix.equals("mp4", true)
            val prevMp4 = prev?.first?.format?.suffix.equals("mp4", true) == true
            val better = prev == null ||
                (hasA && !prev.second && h <= 720) ||
                (hasA == prev.second && curMp4 && !prevMp4) ||
                (hasA == prev.second && curMp4 == prevMp4 && vs.fps > prev.first.fps) ||
                (hasA == prev.second && curMp4 == prevMp4 && vs.fps == prev.first.fps && vs.bitrate > prev.first.bitrate)
            if (better) bestByHeight[h] = vs to hasA
        }

        val sortedHeights = bestByHeight.keys.sortedDescending()
        val videoList = mutableListOf<MediaOption>()
        for ((idx, h) in sortedHeights.withIndex()) {
            val (vs, hasA) = bestByHeight[h] ?: continue
            val needsMux = !hasA && bestAudio != null
            val vKbps = (vs.bitrate / 1000).coerceAtLeast(0)
            val estSize = if (dur > 0) estimateMediaSizeBytes(vKbps + if (needsMux) bestAudioKbps else 0, dur) else -1L
            val spec = if (hasA) {
                "b[height<=$h]/bv*[height<=$h]+ba/b"
            } else {
                "bv*[height<=$h][ext=mp4]+ba[ext=m4a]/bv*[height<=$h]+ba/b[height<=$h]/bv*+ba/b"
            }
            videoList += MediaOption(
                id = if (idx == 0) "np_v_best" else "np_v_${h}_${vs.itag}",
                url = pageUrl,
                kind = MediaKind.VIDEO,
                sourceKind = SourceKind.YTDLP,
                title = title.ifBlank { "Video" },
                qualityLabel = if (idx == 0) "Original (${h}p)" else "${h}p",
                qualityHeight = h,
                ext = "mp4",
                mime = "video/mp4",
                sizeBytes = estSize,
                sizeIsEstimate = estSize > 0L,
                bitrateKbps = vKbps + if (needsMux) bestAudioKbps else 0,
                durationSec = dur,
                width = vs.width,
                height = h,
                fps = vs.fps,
                videoCodec = vs.codec?.substringBefore('.')?.uppercase(Locale.ROOT).orEmpty(),
                audioCodec = if (hasA) "AAC" else bestAudio?.codec?.substringBefore('.')?.uppercase(Locale.ROOT).orEmpty(),
                hasVideo = true,
                hasAudio = hasA || bestAudio != null,
                needsMux = needsMux,
                ytdlpFormatSpec = spec,
                referer = pageUrl,
                posterUrl = thumb,
                directVideoUrl = vs.content,
                directAudioUrl = if (needsMux) bestAudio?.content.orEmpty() else "",
                manifestUrl = hlsUrl,
                streamProtocol = "https",
                httpHeaders = mapOf("User-Agent" to DEFAULT_UA),
            )
        }

        if (videoList.isEmpty() && hlsUrl.isNotBlank()) {
            videoList += MediaOption(
                id = "np_v_hls",
                url = hlsUrl,
                kind = MediaKind.VIDEO,
                sourceKind = SourceKind.HLS,
                title = title.ifBlank { "Video" },
                qualityLabel = "Original (HLS)",
                qualityHeight = 1080,
                ext = "mp4",
                mime = "video/mp4",
                durationSec = dur,
                hasVideo = true,
                hasAudio = true,
                referer = pageUrl,
                posterUrl = thumb,
                manifestUrl = hlsUrl,
                streamProtocol = "m3u8",
            )
        }

        val audioList = mutableListOf<MediaOption>()
        for ((fmt, label, mime) in listOf(
            Triple("m4a", "M4A · Best", "audio/mp4"),
            Triple("mp3", "MP3 · Compatible", "audio/mpeg"),
            Triple("opus", "Opus · Small", "audio/opus"),
            Triple("wav", "WAV · Lossless", "audio/wav"),
        )) {
            val match = when (fmt) {
                "m4a" -> audioStreams.firstOrNull { it.format?.suffix.equals("m4a", true) }
                "opus" -> audioStreams.firstOrNull { it.format?.suffix.equals("opus", true) }
                else -> null
            }
            val kbps = match?.averageBitrate?.takeIf { it > 0 } ?: when (fmt) {
                "mp3" -> 192
                "opus" -> 128
                "wav" -> 1411
                else -> bestAudioKbps
            }
            audioList += MediaOption(
                id = "np_extract_$fmt",
                url = pageUrl,
                kind = MediaKind.AUDIO,
                sourceKind = SourceKind.YTDLP,
                title = title.ifBlank { "Audio" },
                qualityLabel = label,
                ext = fmt,
                mime = mime,
                sizeBytes = estimateMediaSizeBytes(kbps, dur),
                sizeIsEstimate = dur > 0,
                bitrateKbps = kbps,
                durationSec = dur,
                hasVideo = false,
                hasAudio = true,
                ytdlpFormatSpec = "ba[ext=m4a]/ba/b",
                audioConvertFormat = if (match != null) "" else fmt,
                referer = pageUrl,
                posterUrl = thumb,
                directVideoUrl = match?.content.orEmpty(),
                directAudioUrl = match?.content.orEmpty(),
                streamProtocol = "https",
                httpHeaders = mapOf("User-Agent" to DEFAULT_UA),
            )
        }
        val seenRawAudio = HashSet<String>()
        for (aud in audioStreams) {
            val ext = aud.format?.suffix?.lowercase(Locale.ROOT).orEmpty().ifBlank { "m4a" }
            val abr = aud.averageBitrate.coerceAtLeast(0)
            if (!seenRawAudio.add("$ext:$abr") || seenRawAudio.size > 16) continue
            val estSize = if (abr > 0 && dur > 0) estimateMediaSizeBytes(abr, dur) else -1L
            audioList += MediaOption(
                id = "np_a_${aud.itag}_$abr",
                url = pageUrl,
                kind = MediaKind.AUDIO,
                sourceKind = SourceKind.YTDLP,
                title = title.ifBlank { "Audio" },
                qualityLabel = "${ext.uppercase(Locale.ROOT)}${if (abr > 0) " · ${abr}kbps" else ""}",
                ext = ext,
                mime = inferMimeFromName("a.$ext"),
                sizeBytes = estSize,
                sizeIsEstimate = estSize > 0L,
                bitrateKbps = abr,
                durationSec = dur,
                hasVideo = false,
                hasAudio = true,
                ytdlpFormatSpec = "${aud.itag}/ba/b",
                referer = pageUrl,
                posterUrl = thumb,
                directVideoUrl = aud.content,
                directAudioUrl = aud.content,
                streamProtocol = "https",
                httpHeaders = mapOf("User-Agent" to DEFAULT_UA),
            )
        }

        val subs = info.subtitles.take(16).mapIndexedNotNull { idx, sub ->
            val u = sub.content.takeIf { it.startsWith("http") } ?: return@mapIndexedNotNull null
            val lang = sub.languageTag.ifBlank { "und" }
            val ext = sub.format?.suffix?.lowercase(Locale.ROOT).orEmpty().ifBlank { "vtt" }
            MediaOption(
                id = "np_sub_${lang}_$idx",
                url = u,
                kind = MediaKind.SUBTITLE,
                sourceKind = SourceKind.DIRECT,
                title = "${title.ifBlank { "Subtitles" }} ($lang)",
                qualityLabel = "${lang.uppercase(Locale.ROOT)} · ${ext.uppercase(Locale.ROOT)}",
                ext = ext,
                mime = inferMimeFromName("sub.$ext", "text/vtt"),
                subtitleLang = lang,
                referer = pageUrl,
            )
        }

        return YtdlpEngine.ProbeOutput(
            title = title,
            posterUrl = thumb,
            durationSec = dur,
            videos = videoList,
            audios = audioList,
            subtitles = subs,
        )
    }

    suspend fun resolveMatchingOption(option: MediaOption): MediaOption? = withContext(Dispatchers.IO) {
        val probe = probe(option.url) ?: return@withContext null
        if (probe.drmDetected) return@withContext null
        if (option.kind == MediaKind.AUDIO) {
            return@withContext probe.audios.firstOrNull {
                it.directVideoUrl.startsWith("http") && it.ext.equals(option.ext, true)
            } ?: probe.audios.firstOrNull { it.directVideoUrl.startsWith("http") }
        }
        val desiredH = option.qualityHeight.takeIf { it in 144..4320 } ?: 1080
        val candidates = probe.videos.filter { it.directVideoUrl.startsWith("http") || it.manifestUrl.startsWith("http") }
        val picked = candidates.firstOrNull { it.qualityHeight == desiredH }
            ?: candidates.filter { it.qualityHeight in 144..desiredH }.maxByOrNull { it.qualityHeight }
            ?: candidates.minByOrNull { it.qualityHeight }
        picked?.copy(
            title = option.title.ifBlank { picked.title },
            embedSubtitles = option.embedSubtitles,
            convertToH264 = option.convertToH264,
            trimStartSec = option.trimStartSec,
            trimEndSec = option.trimEndSec,
            embedMetadata = option.embedMetadata,
            subtitleLang = option.subtitleLang,
            subtitleUrl = option.subtitleUrl,
        )
    }
}
