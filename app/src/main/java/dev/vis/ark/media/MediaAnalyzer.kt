package dev.vis.ark.media

import android.content.Context
import android.net.Uri
import dev.vis.ark.browser.Engine
import dev.vis.ark.browser.Tab
import dev.vis.ark.data.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Coordinates 3-layer media discovery when the user taps Menu > Media:
 * 1) Volatile network-sniffed streams (from WebExtension webRequest)
 * 2) Live DOM/Shadow-DOM + MSE chunk scan (from content.js)
 * 3) Site extractor probe via YtdlpEngine (for obfuscated players & split streams)
 */
object MediaAnalyzer {

    private fun fetchManifestText(
        url: String,
        referer: String,
        origin: String,
        cookieHeader: String,
        ua: String,
    ): String? {
        fun tryFetch(sendRefAndOrigin: Boolean): String? = runCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 8_000
                instanceFollowRedirects = true
                if (ua.isNotBlank()) setRequestProperty("User-Agent", ua)
                if (sendRefAndOrigin && referer.isNotBlank()) setRequestProperty("Referer", referer)
                if (sendRefAndOrigin && origin.isNotBlank()) setRequestProperty("Origin", origin)
                if (cookieHeader.isNotBlank()) setRequestProperty("Cookie", cookieHeader)
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching null
                conn.inputStream.bufferedReader().use { it.readText().take(2_500_000) }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()

        return tryFetch(sendRefAndOrigin = true)
            ?: if (referer.isNotBlank() || origin.isNotBlank()) tryFetch(sendRefAndOrigin = false) else null
    }

    internal fun canonicalStreamUrl(url: String): String =
        url.substringBefore('#').substringBefore('?').trim().lowercase(Locale.ROOT)

    internal fun deriveOrigin(referer: String, explicitOrigin: String): String {
        if (explicitOrigin.isNotBlank()) return explicitOrigin
        return runCatching {
            val u = URL(referer)
            "${u.protocol}://${u.authority}"
        }.getOrDefault("")
    }

    internal fun formatHlsAudioLabel(name: String, lang: String): String {
        val cleanName = name.trim()
        val cleanLang = lang.trim()
        val label = when {
            cleanName.isNotBlank() && cleanLang.isNotBlank() && !cleanName.equals(cleanLang, ignoreCase = true) ->
                if (cleanName.contains(cleanLang, ignoreCase = true) || cleanLang.length <= 3) cleanName else "$cleanName ($cleanLang)"
            cleanName.isNotBlank() -> cleanName
            cleanLang.isNotBlank() -> cleanLang.uppercase(Locale.ROOT)
            else -> "Default"
        }
        return "$label · M4A"
    }

    internal fun estimateHlsAudioSizeBytes(durationSec: Int, bitrateKbps: Int = 128): Long =
        estimateMediaSizeBytes(bitrateKbps, durationSec)

    internal fun parseContentRangeTotal(header: String?): Long {
        if (header.isNullOrBlank()) return -1L
        val m = Regex("/(\\d+)\\s*$").find(header) ?: return -1L
        return m.groupValues[1].toLongOrNull()?.takeIf { it > 0L } ?: -1L
    }

    data class DirectProbeMeta(
        val sizeBytes: Long = -1L,
        val acceptRanges: Boolean = false,
        val dispositionName: String = "",
    )

    private fun parseDispositionFilename(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val star = Regex("""filename\*\s*=\s*(?:UTF-8''|utf-8'')([^;\r\n]+)""", RegexOption.IGNORE_CASE).find(raw)
        if (star != null) {
            runCatching { return java.net.URLDecoder.decode(star.groupValues[1].trim('"', '\'', ' '), "UTF-8") }
        }
        val plain = Regex("""filename\s*=\s*("?)([^";\r\n]+)\1""", RegexOption.IGNORE_CASE).find(raw)
        return plain?.groupValues?.getOrNull(2)?.trim().orEmpty()
    }

    internal fun probeDirectMeta(
        url: String,
        referer: String,
        origin: String,
        cookieHeader: String,
        ua: String,
    ): DirectProbeMeta {
        if (!url.startsWith("http", ignoreCase = true)) return DirectProbeMeta()
        fun tryProbe(method: String, withRange: Boolean, sendRefAndOrigin: Boolean): DirectProbeMeta? = runCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 2_500
                readTimeout = 2_500
                instanceFollowRedirects = true
                setRequestProperty("Accept-Encoding", "identity")
                if (ua.isNotBlank()) setRequestProperty("User-Agent", ua)
                if (sendRefAndOrigin && referer.isNotBlank()) setRequestProperty("Referer", referer)
                if (sendRefAndOrigin && origin.isNotBlank()) setRequestProperty("Origin", origin)
                if (cookieHeader.isNotBlank()) setRequestProperty("Cookie", cookieHeader)
                if (withRange) setRequestProperty("Range", "bytes=0-0")
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299 && code != 206) return@runCatching null
                val acceptRanges = code == 206 ||
                    conn.getHeaderField("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                val disp = parseDispositionFilename(conn.getHeaderField("Content-Disposition"))
                val fromRange = parseContentRangeTotal(conn.getHeaderField("Content-Range"))
                val cl = conn.contentLengthLong
                val sz = when {
                    fromRange > 0L -> fromRange
                    !withRange && cl > 0L -> cl
                    withRange && code == 200 && cl > 1L -> cl
                    else -> -1L
                }
                if (sz > 0L || disp.isNotBlank() || acceptRanges) {
                    DirectProbeMeta(sizeBytes = sz, acceptRanges = acceptRanges, dispositionName = disp)
                } else null
            } finally {
                conn.disconnect()
            }
        }.getOrNull()

        val head = tryProbe("HEAD", withRange = false, sendRefAndOrigin = true)
        if (head != null && head.sizeBytes > 0L) return head
        val ranged = tryProbe("GET", withRange = true, sendRefAndOrigin = true)
        if (ranged != null && ranged.sizeBytes > 0L) return ranged
        if (referer.isNotBlank() || origin.isNotBlank()) {
            val headNoRef = tryProbe("HEAD", withRange = false, sendRefAndOrigin = false)
            if (headNoRef != null && headNoRef.sizeBytes > 0L) return headNoRef
            val rangedNoRef = tryProbe("GET", withRange = true, sendRefAndOrigin = false)
            if (rangedNoRef != null && rangedNoRef.sizeBytes > 0L) return rangedNoRef
        }
        return head ?: ranged ?: DirectProbeMeta()
    }

    private fun probeDirectContentLength(
        url: String,
        referer: String,
        origin: String,
        cookieHeader: String,
        ua: String,
    ): Long = probeDirectMeta(url, referer, origin, cookieHeader, ua).sizeBytes

    private val GENERIC_MEDIA_SEGMENTS = setOf(
        "videoplayback", "playback", "index", "master", "playlist", "manifest",
        "stream", "media", "watch", "play", "video", "audio", "chunk",
        "segment", "seg", "init", "file", "download", "embed", "out",
        "mediafile", "dash", "hls", "default", "source", "asset",
    )

    /**
     * Detects chunked adaptive video/audio requests (YouTube googlevideo.com/videoplayback, byte-range
     * segments, DASH/SABR chunks) that cannot be downloaded as standalone MP4 files via plain HTTP.
     */
    private val FRAGMENTED_PATH_REGEX = Regex(
        """(?:^|[/_\-.])(?:seg|segment|chunk|frag|fragment|part|init)(?:[/_\-.]?\d+|\.(?:mp4|m4v|m4a|m4s|webm|cmfv|cmfa)$)""",
        RegexOption.IGNORE_CASE,
    )
    private val FRAGMENTED_QUERY_REGEX = Regex(
        """(?:^|&)(?:bytestart|byteend|range|segment|seg|chunk|frag)=""",
        RegexOption.IGNORE_CASE,
    )

    internal fun isAdaptiveChunkUrl(url: String): Boolean {
        val low = url.lowercase(Locale.ROOT)
        if ("googlevideo.com/videoplayback" in low || "/videoplayback?" in low) return true
        val path = low.substringBefore('?').substringBefore('#')
        if (path.endsWith(".ts") || path.endsWith(".m4s") || path.endsWith(".cmfv") || path.endsWith(".cmfa")) return true
        if (path.endsWith(".mp4") || path.endsWith(".m4v") || path.endsWith(".m4a") || path.endsWith(".webm")) {
            val filePart = path.substringAfterLast('/')
            if (filePart == "init.mp4" || filePart == "init.m4v" || filePart == "init.m4a" || filePart == "init.webm") {
                return true
            }
            if (FRAGMENTED_PATH_REGEX.containsMatchIn(filePart)) return true
        }
        val query = low.substringAfter('?', "")
        if (query.isBlank()) return false
        if (FRAGMENTED_QUERY_REGEX.containsMatchIn(query)) return true
        if ("rn=" in query && "rbuf=" in query) return true
        if ("mime=video" in query && "clen=" in query && "itag=" in query) return true
        return false
    }

    internal fun isLikelyFragmentUnderParent(opt: MediaOption, hasAdaptiveParent: Boolean): Boolean {
        if (!hasAdaptiveParent || opt.sourceKind != SourceKind.DIRECT) return false
        if (isAdaptiveChunkUrl(opt.url)) return true
        // When a parent DASH/HLS stream is already listed, tiny direct MP4/WebM files on long videos are segments.
        val isTinyFragment = opt.sizeBytes in 1L..524_288L && opt.durationSec >= 30
        val isImpossiblySmallForDuration = opt.sizeBytes > 0L && opt.durationSec >= 120 &&
            (opt.sizeBytes / opt.durationSec.toLong()) < 2_500L // < ~20 kbps cannot be a full video file
        return isTinyFragment || isImpossiblySmallForDuration
    }

    internal fun deduplicateVideoOptions(
        videos: List<MediaOption>,
        coveredHlsUrls: Set<String> = emptySet(),
    ): List<MediaOption> {
        val coveredExact = coveredHlsUrls
        val coveredCanon = coveredHlsUrls.mapTo(HashSet()) { canonicalStreamUrl(it) }
        val hasLabeledHls = videos.any { it.sourceKind == SourceKind.HLS && it.qualityHeight > 0 }
        val hasExtractorFull = videos.any { it.sourceKind == SourceKind.YTDLP && !it.isPartialBuffer }
        val hasAdaptiveParent = videos.any { it.sourceKind == SourceKind.DASH || it.sourceKind == SourceKind.HLS }
        var groupedFragmentCount = 0

        val filtered = videos.filter { opt ->
            if (hasExtractorFull && opt.sourceKind != SourceKind.YTDLP) {
                // When yt-dlp returned clean full qualities, hide raw sniffed/chunk/MSE noise completely.
                if (opt.sourceKind == SourceKind.DIRECT || opt.sourceKind == SourceKind.MSE) return@filter false
                if (opt.sourceKind == SourceKind.HLS && opt.qualityHeight == 0) return@filter false
            }
            if (opt.sourceKind == SourceKind.DIRECT && isAdaptiveChunkUrl(opt.url)) {
                groupedFragmentCount++
                return@filter false
            }
            if (isLikelyFragmentUnderParent(opt, hasAdaptiveParent)) {
                groupedFragmentCount++
                return@filter false
            }
            if (opt.sourceKind == SourceKind.HLS && opt.qualityHeight == 0) {
                val canon = canonicalStreamUrl(opt.url)
                if (opt.url in coveredExact || canon in coveredCanon) return@filter false
                // When we already parsed named variants from a master playlist, hide unlabeled duplicate child playlists
                if (hasLabeledHls && opt.qualityLabel.startsWith("HLS")) return@filter false
            }
            true
        }

        // Collapse duplicate raw HLS streams and rotating-token DIRECT URLs
        val seenRawHls = HashSet<String>()
        val seenOther = HashSet<String>()
        val out = mutableListOf<MediaOption>()
        for (opt in sortVideoOptions(filtered)) {
            if (opt.sourceKind == SourceKind.HLS && opt.qualityHeight == 0) {
                val key = if (opt.segmentCount > 0 && opt.durationSec > 0) {
                    "seg:${opt.segmentCount}:dur:${opt.durationSec}"
                } else {
                    "url:${canonicalStreamUrl(opt.url)}"
                }
                if (!seenRawHls.add(key)) continue
            } else if (opt.sourceKind == SourceKind.YTDLP) {
                val key = "yt:${opt.qualityHeight}:${opt.videoCodec}:${opt.fps}:${opt.ytdlpFormatSpec}"
                if (!seenOther.add(key)) continue
            } else if (opt.sourceKind == SourceKind.DIRECT) {
                val key = "dir:${opt.qualityHeight}:${canonicalStreamUrl(opt.url)}"
                if (!seenOther.add(key)) continue
            } else {
                val key = "${opt.sourceKind}:${opt.qualityHeight}:${canonicalStreamUrl(opt.url)}"
                if (!seenOther.add(key)) continue
            }
            val enriched = if (groupedFragmentCount > 0 && opt.segmentCount == 0 &&
                (opt.sourceKind == SourceKind.DASH || opt.sourceKind == SourceKind.HLS)
            ) {
                opt.copy(segmentCount = groupedFragmentCount)
            } else {
                opt
            }
            out += enriched
        }
        return out
    }

    /**
     * 3-tier media extraction cascade:
     *  1. YouTube: Native Kotlin InnerTubeExtractor (Flow-style, zero Python overhead)
     *  2. Supported sites (YouTube, SoundCloud, Bandcamp, MediaCCC): NewPipeExtractor (Rhino JS deciphering)
     *  3. Universal fallback: hardened yt-dlp with default & mobile/VR client fallbacks
     */
    internal suspend fun probeWithCascade(
        ctx: Context,
        url: String,
        referer: String,
        userAgent: String,
        cookieNetscape: String,
    ): YtdlpEngine.ProbeOutput {
        if (YtdlpEngine.isYouTubeUrl(url)) {
            val itProbe = runCatching { InnerTubeExtractor.probe(url) }.getOrNull()
            if (itProbe != null && (itProbe.drmDetected || itProbe.videos.isNotEmpty())) {
                return itProbe
            }
        }
        if (NewPipeEngine.isSupportedUrl(url)) {
            val npProbe = runCatching { NewPipeEngine.probe(url) }.getOrNull()
            if (npProbe != null && (npProbe.drmDetected || npProbe.videos.isNotEmpty() || npProbe.audios.isNotEmpty())) {
                return npProbe
            }
        }
        return YtdlpEngine.probe(ctx, url, referer, userAgent, cookieNetscape)
    }

    fun analyzeTab(
        ctx: Context,
        tab: Tab,
        outFlow: MutableStateFlow<TabMediaSnapshot>,
    ): suspend () -> Unit = {
        val pageUrl = tab.url
        val baseTitle = YtdlpEngine.cleanMediaTitle(tab.title).ifBlank { tab.host.ifBlank { "Media" } }
        val isPrivate = tab.private
        val ua = runCatching { Engine.userAgent(tab.desktop) }.getOrDefault("Mozilla/5.0")

        outFlow.value = TabMediaSnapshot(
            tabId = tab.id,
            pageUrl = pageUrl,
            pageTitle = baseTitle,
            isPrivate = isPrivate,
            analyzing = true,
            probingExtractor = Prefs.mediaYtdlpEnabled,
        )

        val sniffed = MediaRegistry.eventsFor(tab.id, pageUrl)
        val (cookieNetscape, cookieHeader) = MediaRegistry.exportCookies(pageUrl, isPrivate)

        coroutineScope {
            val domDeferred = async {
                tab.requestPort("scanMedia", JSONObject(), timeoutMs = 3_000L)
            }
            val ytdlpDeferred = async {
                if (Prefs.mediaYtdlpEnabled && pageUrl.startsWith("http")) {
                    probeWithCascade(ctx, pageUrl, pageUrl, ua, cookieNetscape)
                } else null
            }

            val domJson = domDeferred.await()
            val merged = mergePassiveAndDom(
                tabId = tab.id,
                pageUrl = pageUrl,
                pageTitle = YtdlpEngine.cleanMediaTitle(domJson?.optString("title").orEmpty()).ifBlank { baseTitle },
                isPrivate = isPrivate,
                sniffed = sniffed,
                domJson = domJson,
                cookieHeader = cookieHeader,
                ua = ua,
            )
            outFlow.value = merged.copy(
                analyzing = Prefs.mediaYtdlpEnabled,
                probingExtractor = Prefs.mediaYtdlpEnabled,
            )

            var probe = ytdlpDeferred.await()
            // If main page yielded no videos, probe embedded player iframes discovered in DOM
            if (Prefs.mediaYtdlpEnabled && (probe == null || (probe.videos.isEmpty() && !probe.drmDetected))) {
                val embedsArr = domJson?.optJSONArray("embeds")
                if (embedsArr != null && embedsArr.length() > 0) {
                    val embedUrls = (0 until embedsArr.length())
                        .mapNotNull { embedsArr.optString(it).takeIf { u -> u.startsWith("http") && u != pageUrl } }
                        .distinct()
                        .take(2)
                    val embedResults = embedUrls.map { embedUrl ->
                        async { probeWithCascade(ctx, embedUrl, pageUrl, ua, cookieNetscape) }
                    }.awaitAll()
                    val bestEmbed = embedResults.firstOrNull { it.drmDetected }
                        ?: embedResults.firstOrNull { it.videos.isNotEmpty() }
                        ?: embedResults.firstOrNull { it.audios.isNotEmpty() }
                    if (bestEmbed != null) {
                        probe = bestEmbed
                    }
                }
            }
            if (probe != null) {
                outFlow.value = mergeWithProbe(outFlow.value, probe)
            } else {
                outFlow.value = outFlow.value.copy(analyzing = false, probingExtractor = false)
            }
        }
    }

    private fun sourceRank(kind: SourceKind): Int = when (kind) {
        SourceKind.YTDLP -> 0
        SourceKind.HLS -> 1
        SourceKind.DASH -> 2
        SourceKind.DIRECT -> 3
        SourceKind.MSE -> 4
    }

    private fun sortVideoOptions(list: List<MediaOption>): List<MediaOption> =
        list.sortedWith(
            compareBy<MediaOption> { it.isPartialBuffer }
                .thenBy { sourceRank(it.sourceKind) }
                .thenByDescending { it.qualityHeight }
                .thenByDescending { it.fps }
                .thenByDescending { it.bitrateKbps }
                .thenByDescending { it.sizeBytes },
        )

    private fun sortAudioOptions(list: List<MediaOption>): List<MediaOption> =
        list.sortedWith(
            compareBy<MediaOption> { it.isPartialBuffer }
                .thenBy { sourceRank(it.sourceKind) }
                .thenByDescending { it.bitrateKbps },
        )

    private suspend fun mergePassiveAndDom(
        tabId: Long,
        pageUrl: String,
        pageTitle: String,
        isPrivate: Boolean,
        sniffed: List<NetworkSniffEvent>,
        domJson: JSONObject?,
        cookieHeader: String,
        ua: String,
    ): TabMediaSnapshot = withContext(Dispatchers.IO) {
        val videos = mutableListOf<MediaOption>()
        val audios = mutableListOf<MediaOption>()
        val images = mutableListOf<MediaOption>()
        val subtitles = mutableListOf<MediaOption>()
        var drmStatus = DrmStatus.NONE
        var drmDetail = ""

        if (domJson?.optBoolean("hasDrm") == true) {
            drmStatus = DrmStatus.EME
            val sys = domJson.optJSONArray("drmSystems")
            drmDetail = (0 until (sys?.length() ?: 0)).joinToString(", ") { sys?.optString(it).orEmpty() }
                .ifBlank { "Protected EME Media" }
        }

        val domDurationSec = domJson?.optInt("maxDurationSec", 0) ?: 0
        val domBufferedSec = domJson?.optInt("maxBufferedSec", 0) ?: 0

        // Merge network sniff events + DOM-captured inline/blob manifests
        val inlineEvents = buildList {
            val arr = domJson?.optJSONArray("inlineManifests") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val url = obj.optString("url")
                if (url.isNotBlank()) {
                    add(
                        NetworkSniffEvent(
                            tabUrl = pageUrl,
                            incognito = isPrivate,
                            url = url,
                            mime = obj.optString("mime"),
                            sizeBytes = -1L,
                            referer = pageUrl,
                            reqType = "inline",
                            inlineText = obj.optString("inlineText"),
                        ),
                    )
                }
            }
        }
        val combinedEvents = (inlineEvents + sniffed).distinctBy { it.url }

        // 1) Process network-sniffed + inline HLS/DASH manifests + direct streams
        val seenUrls = HashSet<String>()
        val coveredHlsUrls = HashSet<String>()
        for (evt in combinedEvents) {
            val u = evt.url
            if (!seenUrls.add(u)) continue
            val lowPath = u.substringBefore('?').lowercase(Locale.ROOT)
            val mime = evt.mime.lowercase(Locale.ROOT)
            val trimmedInline = evt.inlineText.trimStart()
            val effReferer = evt.referer.ifBlank { pageUrl }
            val effOrigin = deriveOrigin(effReferer, evt.origin)
            val isHls = lowPath.endsWith(".m3u8") || mime.contains("mpegurl") || trimmedInline.startsWith("#EXTM3U")
            val isDash = lowPath.endsWith(".mpd") || mime.contains("dash+xml") || trimmedInline.startsWith("<MPD", ignoreCase = true)

            when {
                isHls -> {
                    val body = evt.inlineText.ifBlank {
                        if (u.startsWith("http")) fetchManifestText(u, effReferer, effOrigin, cookieHeader, ua) else null
                    }
                    val parsed = if (body != null) PlaylistParser.parseHlsMaster(u, body) else null
                    if (parsed != null && parsed.drmStatus != DrmStatus.NONE) {
                        drmStatus = parsed.drmStatus
                        if (drmDetail.isBlank()) drmDetail = parsed.drmDetail
                    }
                    val mediaPlaylist = if (body != null && parsed != null && !parsed.isMaster) {
                        PlaylistParser.parseHlsMediaPlaylist(u, body)
                    } else null
                    if (mediaPlaylist != null && mediaPlaylist.drmStatus != DrmStatus.NONE) {
                        drmStatus = mediaPlaylist.drmStatus
                        if (drmDetail.isBlank()) drmDetail = mediaPlaylist.drmDetail
                    }
                    val mediaDurSec = mediaPlaylist?.totalDurationSec?.toInt() ?: 0
                    var effDurSec = maxOf(mediaDurSec, domDurationSec)
                    var masterIsLive = mediaPlaylist?.isLive == true
                    if (parsed != null && parsed.variants.isNotEmpty()) {
                        if (effDurSec <= 0) {
                            val peekUrl = parsed.variants.first().url
                            if (peekUrl.startsWith("http")) {
                                val peekBody = fetchManifestText(peekUrl, effReferer, effOrigin, cookieHeader, ua)
                                if (peekBody != null) {
                                    val peekPl = PlaylistParser.parseHlsMediaPlaylist(peekUrl, peekBody)
                                    val pDur = peekPl.totalDurationSec.toInt()
                                    if (pDur > effDurSec) effDurSec = pDur
                                    if (peekPl.isLive) masterIsLive = true
                                }
                            }
                        }
                        val audioRenditions = parsed.renditions.filter { it.type == "AUDIO" }
                        for (v in parsed.variants) {
                            if (!v.url.startsWith("http")) continue
                            coveredHlsUrls += v.url
                            val matchedAudio = if (v.audioGroupId.isNotBlank()) {
                                val grp = audioRenditions.filter { it.groupId == v.audioGroupId }
                                grp.firstOrNull { it.isDefault } ?: grp.firstOrNull { it.autoSelect } ?: grp.firstOrNull()
                            } else {
                                audioRenditions.firstOrNull { it.isDefault } ?: audioRenditions.firstOrNull()
                            }
                            val h = v.height
                            val kbps = v.bandwidth / 1000
                            val estSize = if (masterIsLive) -1L else estimateMediaSizeBytes(kbps, effDurSec)
                            val vCodec = shortCodecLabel(v.codecs.substringBefore(','))
                            val aCodec = shortCodecLabel(v.codecs.substringAfter(',', ""))
                            val qLbl = when {
                                h > 0 -> "${h}p"
                                v.name.isNotBlank() -> v.name
                                kbps > 0 -> "$kbps kbps"
                                else -> "HLS Variant"
                            }
                            videos += MediaOption(
                                id = "hls_${u.hashCode()}_${h}_${v.bandwidth}",
                                url = v.url,
                                kind = MediaKind.VIDEO,
                                sourceKind = SourceKind.HLS,
                                title = pageTitle,
                                qualityLabel = qLbl,
                                qualityHeight = h,
                                ext = "mp4",
                                mime = "video/mp4",
                                sizeBytes = estSize,
                                sizeIsEstimate = estSize > 0L,
                                bitrateKbps = kbps,
                                durationSec = effDurSec,
                                width = v.width,
                                height = h,
                                fps = kotlin.math.round(v.frameRate).toInt().coerceAtLeast(0),
                                videoCodec = vCodec,
                                audioCodec = aCodec,
                                hasVideo = true,
                                hasAudio = true,
                                needsMux = matchedAudio != null || v.audioGroupId.isNotBlank(),
                                splitAudioUrl = matchedAudio?.url.orEmpty(),
                                referer = effReferer,
                                origin = effOrigin,
                                isDrm = parsed.drmStatus != DrmStatus.NONE,
                                isLive = masterIsLive,
                            )
                        }
                        for (r in parsed.renditions) {
                            if (!r.url.startsWith("http")) continue
                            coveredHlsUrls += r.url
                            if (r.type == "AUDIO") {
                                val estAudioSize = if (masterIsLive) -1L else estimateHlsAudioSizeBytes(effDurSec)
                                audios += MediaOption(
                                    id = "hls_a_${r.url.hashCode()}",
                                    url = r.url,
                                    kind = MediaKind.AUDIO,
                                    sourceKind = SourceKind.HLS,
                                    title = "$pageTitle (${r.name.ifBlank { r.lang.ifBlank { "Audio" } }})",
                                    qualityLabel = formatHlsAudioLabel(r.name, r.lang),
                                    ext = "m4a",
                                    mime = "audio/mp4",
                                    sizeBytes = estAudioSize,
                                    sizeIsEstimate = estAudioSize > 0L,
                                    bitrateKbps = if (estAudioSize > 0L) 128 else 0,
                                    durationSec = effDurSec,
                                    audioCodec = "AAC",
                                    hasVideo = false,
                                    hasAudio = true,
                                    referer = effReferer,
                                    origin = effOrigin,
                                    isLive = masterIsLive,
                                )
                            } else if (r.type == "SUBTITLES") {
                                subtitles += MediaOption(
                                    id = "hls_s_${r.url.hashCode()}",
                                    url = r.url,
                                    kind = MediaKind.SUBTITLE,
                                    sourceKind = SourceKind.DIRECT,
                                    title = "$pageTitle (${r.name.ifBlank { r.lang }})",
                                    qualityLabel = r.lang.uppercase(Locale.ROOT).ifBlank { "VTT" },
                                    ext = "vtt",
                                    mime = "text/vtt",
                                    subtitleLang = r.lang,
                                    referer = effReferer,
                                    origin = effOrigin,
                                )
                            }
                        }
                    } else if (u.startsWith("http") || body != null) {
                        val segs = mediaPlaylist?.segments.orEmpty()
                        val segCount = segs.size
                        val inferredH = YtdlpEngine.inferHeightFromHint(u)
                        val durLabel = formatMediaDuration(effDurSec)
                        val estSegBytes = if (segCount > 0 && !masterIsLive) {
                            val firstSeg = segs.first()
                            val rangeLen = if (firstSeg.byteRange.startsWith("bytes=")) {
                                val parts = firstSeg.byteRange.removePrefix("bytes=").split('-')
                                val s = parts.getOrNull(0)?.toLongOrNull()
                                val e = parts.getOrNull(1)?.toLongOrNull()
                                if (s != null && e != null && e >= s) e - s + 1L else -1L
                            } else -1L
                            if (rangeLen > 0L) {
                                rangeLen * segCount.toLong()
                            } else if (firstSeg.url.startsWith("http")) {
                                val one = probeDirectContentLength(firstSeg.url, effReferer, effOrigin, cookieHeader, ua)
                                if (one > 0L) one * segCount.toLong() else -1L
                            } else -1L
                        } else -1L
                        val label = when {
                            inferredH > 0 -> "${inferredH}p"
                            masterIsLive -> "LIVE HLS"
                            segCount > 0 && durLabel.isNotBlank() -> "HLS · $durLabel"
                            segCount > 0 -> "HLS · $segCount segs"
                            else -> "HLS Stream"
                        }
                        videos += MediaOption(
                            id = "hls_raw_${u.hashCode()}",
                            url = u,
                            kind = MediaKind.VIDEO,
                            sourceKind = SourceKind.HLS,
                            title = pageTitle,
                            qualityLabel = label,
                            qualityHeight = inferredH,
                            ext = "mp4",
                            mime = "video/mp4",
                            sizeBytes = estSegBytes,
                            sizeIsEstimate = estSegBytes > 0L,
                            durationSec = effDurSec,
                            height = inferredH,
                            segmentCount = segCount,
                            inlineManifestText = body.orEmpty(),
                            referer = effReferer,
                            origin = effOrigin,
                            initByteRange = mediaPlaylist?.initMapByteRange.orEmpty(),
                            isDrm = (parsed?.drmStatus == DrmStatus.MANIFEST_ENCRYPTED) ||
                                (mediaPlaylist?.drmStatus == DrmStatus.MANIFEST_ENCRYPTED),
                            eligibilityNote = parsed?.drmDetail?.ifBlank { mediaPlaylist?.drmDetail.orEmpty() }
                                ?: mediaPlaylist?.drmDetail.orEmpty(),
                            isLive = masterIsLive,
                        )
                    }
                }
                isDash -> {
                    val body = evt.inlineText.ifBlank {
                        if (u.startsWith("http")) fetchManifestText(u, effReferer, effOrigin, cookieHeader, ua) else null
                    }
                    val parsed = if (body != null) PlaylistParser.parseDashMpd(u, body) else null
                    if (parsed != null && parsed.drmStatus != DrmStatus.NONE) {
                        drmStatus = parsed.drmStatus
                        if (drmDetail.isBlank()) drmDetail = parsed.drmDetail
                    }
                    val bestAudio = parsed?.tracks?.firstOrNull { it.kind == MediaKind.AUDIO }
                    parsed?.tracks?.forEach { tr ->
                        val effDur = tr.durationSec.takeIf { it > 0 } ?: domDurationSec
                        val hasSegList = tr.segmentUrls.isNotEmpty()
                        val hasSeparateBase = tr.baseUrl.startsWith("http") && tr.baseUrl != u
                        val kbps = tr.bandwidth / 1000
                        val combinedKbps = kbps + if (tr.kind == MediaKind.VIDEO && bestAudio != null) bestAudio.bandwidth / 1000 else 0
                        val estSize = estimateMediaSizeBytes(combinedKbps, effDur)
                        val codecTag = shortCodecLabel(tr.codecs)
                        when (tr.kind) {
                            MediaKind.VIDEO -> videos += MediaOption(
                                id = "dash_${tr.id}_${tr.height}",
                                url = if (hasSeparateBase && !hasSegList) tr.baseUrl else u,
                                kind = MediaKind.VIDEO,
                                sourceKind = if (hasSegList || hasSeparateBase) SourceKind.DASH else SourceKind.YTDLP,
                                title = pageTitle,
                                qualityLabel = if (tr.height > 0) "${tr.height}p DASH" else "$kbps kbps",
                                qualityHeight = tr.height,
                                ext = "mp4",
                                mime = "video/mp4",
                                sizeBytes = estSize,
                                sizeIsEstimate = estSize > 0L,
                                bitrateKbps = kbps,
                                durationSec = effDur,
                                width = tr.width,
                                height = tr.height,
                                videoCodec = codecTag,
                                audioCodec = shortCodecLabel(bestAudio?.codecs.orEmpty()),
                                segmentCount = tr.segmentUrls.size,
                                needsMux = bestAudio != null,
                                splitAudioUrl = bestAudio?.baseUrl?.takeIf { it != u && bestAudio.segmentUrls.isEmpty() }.orEmpty(),
                                initUrl = tr.initUrl,
                                segmentUrls = tr.segmentUrls,
                                audioInitUrl = bestAudio?.initUrl.orEmpty(),
                                audioSegmentUrls = bestAudio?.segmentUrls.orEmpty(),
                                ytdlpFormatSpec = if (!hasSegList && !hasSeparateBase) "bv*[height<=${tr.height.coerceAtLeast(360)}]+ba/b" else "",
                                referer = effReferer,
                                origin = effOrigin,
                                isDrm = tr.isDrm,
                                eligibilityNote = tr.drmDetail,
                            )
                            MediaKind.AUDIO -> audios += MediaOption(
                                id = "dash_a_${tr.id}",
                                url = if (hasSeparateBase && !hasSegList) tr.baseUrl else u,
                                kind = MediaKind.AUDIO,
                                sourceKind = if (hasSegList || hasSeparateBase) SourceKind.DASH else SourceKind.YTDLP,
                                title = pageTitle,
                                qualityLabel = "M4A · $kbps kbps",
                                ext = "m4a",
                                mime = "audio/mp4",
                                sizeBytes = estSize,
                                sizeIsEstimate = estSize > 0L,
                                bitrateKbps = kbps,
                                durationSec = effDur,
                                audioCodec = codecTag,
                                segmentCount = tr.segmentUrls.size,
                                hasVideo = false,
                                hasAudio = true,
                                initUrl = tr.initUrl,
                                segmentUrls = tr.segmentUrls,
                                ytdlpFormatSpec = if (!hasSegList && !hasSeparateBase) "ba/b" else "",
                                referer = effReferer,
                                origin = effOrigin,
                                isDrm = tr.isDrm,
                                eligibilityNote = tr.drmDetail,
                            )
                            MediaKind.SUBTITLE -> if (tr.baseUrl.startsWith("http")) {
                                subtitles += MediaOption(
                                    id = "dash_s_${tr.id}",
                                    url = tr.baseUrl,
                                    kind = MediaKind.SUBTITLE,
                                    sourceKind = SourceKind.DIRECT,
                                    title = pageTitle,
                                    qualityLabel = tr.lang.uppercase(Locale.ROOT).ifBlank { "SUB" },
                                    ext = "vtt",
                                    mime = "text/vtt",
                                    subtitleLang = tr.lang,
                                    referer = effReferer,
                                    origin = effOrigin,
                                )
                            }
                            else -> Unit
                        }
                    }
                }
                lowPath.endsWith(".vtt") || lowPath.endsWith(".srt") || mime.contains("vtt") || mime.contains("subrip") -> {
                    val ext = if (lowPath.endsWith(".srt")) "srt" else "vtt"
                    subtitles += MediaOption(
                        id = "net_s_${u.hashCode()}",
                        url = u,
                        kind = MediaKind.SUBTITLE,
                        sourceKind = SourceKind.DIRECT,
                        title = guessTitleFromUrl(u, pageTitle),
                        qualityLabel = ext.uppercase(Locale.ROOT),
                        ext = ext,
                        mime = inferMimeFromName("sub.$ext"),
                        sizeBytes = evt.sizeBytes,
                        referer = effReferer,
                        origin = effOrigin,
                    )
                }
                mime.startsWith("audio/") || u.contains("mime=audio", true) ||
                    lowPath.endsWith(".mp3") || lowPath.endsWith(".m4a") ||
                    lowPath.endsWith(".aac") || lowPath.endsWith(".ogg") || lowPath.endsWith(".opus") ||
                    lowPath.endsWith(".flac") || lowPath.endsWith(".wav") -> {
                    val ext = extFromUrlOrMime(evt.dispositionName.ifBlank { u }, mime, "m4a")
                    if (!isAdaptiveChunkUrl(u)) {
                        val dispTitle = evt.dispositionName.substringBeforeLast('.').takeIf { it.isNotBlank() }
                        audios += MediaOption(
                            id = "net_a_${u.hashCode()}",
                            url = u,
                            kind = MediaKind.AUDIO,
                            sourceKind = SourceKind.DIRECT,
                            title = dispTitle ?: guessTitleFromUrl(u, pageTitle),
                            qualityLabel = "${ext.uppercase(Locale.ROOT)} · Direct",
                            ext = ext,
                            mime = mime.ifBlank { inferMimeFromName("a.$ext") },
                            sizeBytes = evt.sizeBytes,
                            durationSec = domDurationSec,
                            hasVideo = false,
                            hasAudio = true,
                            referer = effReferer,
                            origin = effOrigin,
                            dispositionName = evt.dispositionName,
                            acceptRanges = evt.acceptRanges,
                        )
                    }
                }
                mime.startsWith("image/") ||
                    evt.dispositionName.substringAfterLast('.', "").lowercase(Locale.ROOT) in SHARED_IMAGE_EXTS ||
                    lowPath.substringAfterLast('.', "").lowercase(Locale.ROOT) in SHARED_IMAGE_EXTS ||
                    Regex("[?&](format|fm|ext)=(png|jpg|jpeg|webp|gif|avif)(&|$)", RegexOption.IGNORE_CASE).containsMatchIn(u) -> {
                    val ext = extFromUrlOrMime(evt.dispositionName.ifBlank { u }, mime, "png")
                    val safeMime = if (mime.startsWith("image/")) mime else inferMimeFromName("img.$ext")
                    images += MediaOption(
                        id = "net_i_${u.hashCode()}",
                        url = u,
                        kind = MediaKind.IMAGE,
                        sourceKind = SourceKind.DIRECT,
                        title = guessTitleFromUrl(u, "image"),
                        qualityLabel = ext.uppercase(Locale.ROOT),
                        ext = ext,
                        mime = safeMime,
                        sizeBytes = evt.sizeBytes,
                        hasVideo = false,
                        hasAudio = false,
                        referer = effReferer,
                        origin = effOrigin,
                    )
                }
                else -> {
                    val dispExt = evt.dispositionName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    val pathExt = lowPath.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    val isExplicitVideo = mime.startsWith("video/") ||
                        pathExt in SHARED_VIDEO_EXTS ||
                        dispExt in SHARED_VIDEO_EXTS ||
                        u.contains("mime=video", true)
                    // Only accept genuine video streams/files; never dump unknown or image responses into Videos.
                    if (isExplicitVideo && !isAdaptiveChunkUrl(u) && u.startsWith("http")) {
                        val ext = extFromUrlOrMime(evt.dispositionName.ifBlank { u }, mime, "mp4")
                        val inferredH = YtdlpEngine.inferHeightFromHint(evt.dispositionName.ifBlank { u })
                        val dispTitle = evt.dispositionName.substringBeforeLast('.').takeIf { it.isNotBlank() }
                        val safeMime = if (mime.startsWith("video/")) mime else inferMimeFromName("v.$ext")
                        videos += MediaOption(
                            id = "net_v_${u.hashCode()}",
                            url = u,
                            kind = MediaKind.VIDEO,
                            sourceKind = SourceKind.DIRECT,
                            title = dispTitle ?: guessTitleFromUrl(u, pageTitle),
                            qualityLabel = if (inferredH > 0) "${inferredH}p" else "${ext.uppercase(Locale.ROOT)} · Original",
                            qualityHeight = inferredH,
                            ext = ext,
                            mime = safeMime,
                            sizeBytes = evt.sizeBytes,
                            durationSec = domDurationSec,
                            height = inferredH,
                            hasVideo = true,
                            hasAudio = true,
                            referer = effReferer,
                            origin = effOrigin,
                            dispositionName = evt.dispositionName,
                            acceptRanges = evt.acceptRanges,
                        )
                    }
                }
            }
        }

        // 2) Merge DOM scan results & enrich sniffed items with DOM resolution/duration/poster
        val domMedia = domJson?.optJSONArray("media") ?: JSONArray()
        for (i in 0 until domMedia.length()) {
            val item = domMedia.optJSONObject(i) ?: continue
            val u = item.optString("url")
            if (!u.startsWith("http")) continue
            val isAudio = item.optString("kind") == "audio"
            val w = item.optInt("width", 0)
            val h = item.optInt("height", 0)
            val dur = item.optInt("durationSec", 0).takeIf { it > 0 } ?: domDurationSec
            val domSize = item.optLong("sizeBytes", -1L).takeIf { it > 0L } ?: -1L
            val domPoster = item.optString("poster")
            val domLbl = item.optString("label").trim()
            if (!seenUrls.add(u)) {
                val targetList = if (isAudio) audios else videos
                val existingIdx = targetList.indexOfFirst { it.url == u }
                if (existingIdx >= 0) {
                    val prev = targetList[existingIdx]
                    val nextH = if (prev.qualityHeight <= 0 && h > 0) h else prev.qualityHeight
                    val nextLabel = if (!isAudio && nextH > 0 && (prev.qualityLabel.contains("Original") || prev.qualityLabel.contains("Direct"))) {
                        "${nextH}p"
                    } else prev.qualityLabel
                    targetList[existingIdx] = prev.copy(
                        width = if (prev.width <= 0 && w > 0) w else prev.width,
                        height = if (prev.height <= 0 && h > 0) h else prev.height,
                        qualityHeight = nextH,
                        qualityLabel = nextLabel,
                        durationSec = if (prev.durationSec <= 0 && dur > 0) dur else prev.durationSec,
                        sizeBytes = if (prev.sizeBytes <= 0L && domSize > 0L) domSize else prev.sizeBytes,
                        posterUrl = prev.posterUrl.ifBlank { domPoster },
                    )
                }
                continue
            }
            val ext = extFromUrlOrMime(u, item.optString("mime"), if (isAudio) "mp3" else "mp4")
            val effH = if (!isAudio && h <= 0) YtdlpEngine.inferHeightFromHint("$domLbl $u") else h
            val opt = MediaOption(
                id = "dom_${i}_${u.hashCode()}",
                url = u,
                kind = if (isAudio) MediaKind.AUDIO else MediaKind.VIDEO,
                sourceKind = when {
                    u.contains(".m3u8", true) -> SourceKind.HLS
                    u.contains(".mpd", true) -> SourceKind.DASH
                    else -> SourceKind.DIRECT
                },
                title = domLbl.ifBlank { pageTitle },
                qualityLabel = if (!isAudio && effH > 0) "${effH}p" else "${ext.uppercase(Locale.ROOT)} · Direct",
                qualityHeight = effH,
                ext = ext,
                mime = inferMimeFromName("f.$ext"),
                sizeBytes = domSize,
                durationSec = dur,
                width = w,
                height = effH,
                hasVideo = !isAudio,
                hasAudio = true,
                referer = pageUrl,
                posterUrl = domPoster,
                isDrm = item.optBoolean("hasDrm", false),
                eligibilityNote = if (item.optBoolean("hasDrm", false)) "EME DRM" else "",
            )
            if (isAudio) audios += opt else videos += opt
        }

        val domSubs = domJson?.optJSONArray("subtitles") ?: JSONArray()
        for (i in 0 until domSubs.length()) {
            val s = domSubs.optJSONObject(i) ?: continue
            val u = s.optString("url")
            if (u.startsWith("http") && seenUrls.add(u)) {
                val ext = extFromUrlOrMime(u, "", "vtt")
                val lang = s.optString("lang")
                subtitles += MediaOption(
                    id = "dom_sub_$i",
                    url = u,
                    kind = MediaKind.SUBTITLE,
                    sourceKind = SourceKind.DIRECT,
                    title = s.optString("label").ifBlank { pageTitle },
                    qualityLabel = (lang.ifBlank { ext }).uppercase(Locale.ROOT),
                    ext = ext,
                    mime = inferMimeFromName("s.$ext"),
                    subtitleLang = lang,
                    referer = pageUrl,
                )
            }
        }

        val probeOrigin = deriveOrigin(pageUrl, "")
        val domImgs = domJson?.optJSONArray("images") ?: JSONArray()
        for (i in 0 until domImgs.length()) {
            val im = domImgs.optJSONObject(i) ?: continue
            val u = im.optString("url")
            if (u.isNotBlank() && seenUrls.add(u)) {
                val w = im.optInt("width", 0)
                val h = im.optInt("height", 0)
                val ext = extFromUrlOrMime(u, "", "jpg")
                images += MediaOption(
                    id = "dom_img_$i",
                    url = u,
                    kind = MediaKind.IMAGE,
                    sourceKind = SourceKind.DIRECT,
                    title = im.optString("alt").ifBlank { guessTitleFromUrl(u, "image_${i + 1}") },
                    qualityLabel = if (w > 0 && h > 0) "${w}×${h}" else ext.uppercase(Locale.ROOT),
                    ext = ext,
                    mime = inferMimeFromName("i.$ext"),
                    width = w,
                    height = h,
                    hasVideo = false,
                    hasAudio = false,
                    referer = pageUrl,
                    origin = probeOrigin,
                )
            }
        }

        // 3) Buffered MSE tracks from obfuscated blob: players (only offered when non-DRM, clearly marked partial)
        val mseTracks = domJson?.optJSONArray("mseTracks") ?: JSONArray()
        if (drmStatus == DrmStatus.NONE && mseTracks.length() > 0) {
            val vTrack = (0 until mseTracks.length()).mapNotNull { mseTracks.optJSONObject(it) }
                .firstOrNull { it.optString("mime").contains("video", true) }
            val aTrack = (0 until mseTracks.length()).mapNotNull { mseTracks.optJSONObject(it) }
                .firstOrNull { it.optString("mime").contains("audio", true) }
            val bufFmt = formatMediaDuration(domBufferedSec)
            if (vTrack != null) {
                val totalBytes = vTrack.optLong("bytes", 0L) + (aTrack?.optLong("bytes", 0L) ?: 0L)
                videos += MediaOption(
                    id = "mse_mux_${vTrack.optString("id")}",
                    url = pageUrl,
                    kind = MediaKind.VIDEO,
                    sourceKind = SourceKind.MSE,
                    title = "$pageTitle (Buffered stream)",
                    qualityLabel = if (bufFmt.isNotBlank()) "Buffered (~$bufFmt) · MP4" else "Buffered Stream · MP4",
                    ext = "mp4",
                    mime = "video/mp4",
                    sizeBytes = totalBytes,
                    durationSec = domDurationSec,
                    hasVideo = true,
                    hasAudio = aTrack != null,
                    needsMux = aTrack != null,
                    mseTrackId = vTrack.optString("id"),
                    msePairedTrackId = aTrack?.optString("id").orEmpty(),
                    referer = pageUrl,
                    isPartialBuffer = true,
                    bufferedDurationSec = domBufferedSec,
                )
            }
            if (aTrack != null) {
                audios += MediaOption(
                    id = "mse_a_${aTrack.optString("id")}",
                    url = pageUrl,
                    kind = MediaKind.AUDIO,
                    sourceKind = SourceKind.MSE,
                    title = "$pageTitle (Buffered audio)",
                    qualityLabel = if (bufFmt.isNotBlank()) "Buffered (~$bufFmt) · M4A" else "Buffered Audio · M4A",
                    ext = "m4a",
                    mime = "audio/mp4",
                    sizeBytes = aTrack.optLong("bytes", 0L),
                    durationSec = domDurationSec,
                    hasVideo = false,
                    hasAudio = true,
                    mseTrackId = aTrack.optString("id"),
                    referer = pageUrl,
                    isPartialBuffer = true,
                    bufferedDurationSec = domBufferedSec,
                )
            }
        }

        // 3b) Full in-memory Blob tracks created via URL.createObjectURL(Blob) (not partial chunks!)
        val blobTracks = domJson?.optJSONArray("blobTracks") ?: JSONArray()
        if (drmStatus == DrmStatus.NONE && blobTracks.length() > 0) {
            for (bi in 0 until blobTracks.length()) {
                val b = blobTracks.optJSONObject(bi) ?: continue
                val bid = b.optString("id")
                val bMime = b.optString("mime").ifBlank { "video/mp4" }
                val bBytes = b.optLong("bytes", -1L)
                if (bid.isBlank() || bBytes <= 0L) continue
                val isAud = bMime.startsWith("audio", ignoreCase = true)
                val ext = extFromUrlOrMime("", bMime, if (isAud) "m4a" else "mp4")
                val opt = MediaOption(
                    id = "blob_$bid",
                    url = pageUrl,
                    kind = if (isAud) MediaKind.AUDIO else MediaKind.VIDEO,
                    sourceKind = SourceKind.MSE,
                    title = pageTitle,
                    qualityLabel = "Full Blob · ${ext.uppercase(Locale.ROOT)}",
                    ext = ext,
                    mime = bMime,
                    sizeBytes = bBytes,
                    durationSec = domDurationSec,
                    hasVideo = !isAud,
                    hasAudio = true,
                    mseTrackId = bid,
                    referer = pageUrl,
                    isPartialBuffer = false,
                )
                if (isAud) audios += opt else videos += opt
            }
        }

        // 4) Lightweight Content-Length + Accept-Ranges probe for direct video/audio streams lacking sizeBytes
        val sizeProbeSem = Semaphore(4)
        val skipDirectMetaProbe = Prefs.mediaYtdlpEnabled && YtdlpEngine.isYouTubeUrl(pageUrl)
        val probeTargets = if (skipDirectMetaProbe) emptyList() else (videos + audios)
            .filter {
                it.sourceKind == SourceKind.DIRECT &&
                    (it.sizeBytes <= 0L || !it.acceptRanges) &&
                    it.url.startsWith("http") &&
                    !isAdaptiveChunkUrl(it.url)
            }
            .distinctBy { it.url }
            .take(10)
        val probedMeta: Map<String, DirectProbeMeta> = if (probeTargets.isNotEmpty()) {
            coroutineScope {
                probeTargets.map { target ->
                    async {
                        sizeProbeSem.withPermit {
                            val meta = probeDirectMeta(
                                url = target.url,
                                referer = target.referer.ifBlank { pageUrl },
                                origin = target.origin.ifBlank { probeOrigin },
                                cookieHeader = cookieHeader,
                                ua = ua,
                            )
                            target.url to meta
                        }
                    }
                }.awaitAll().toMap()
            }
        } else emptyMap()

        val sizedVideos = videos.map { opt ->
            val pm = probedMeta[opt.url]
            if (pm == null) opt else {
                val nextSize = if (opt.sizeBytes <= 0L && pm.sizeBytes > 0L) pm.sizeBytes else opt.sizeBytes
                val nextDisp = opt.dispositionName.ifBlank { pm.dispositionName }
                val nextTitle = if (nextDisp.isNotBlank() && opt.title == pageTitle) nextDisp.substringBeforeLast('.') else opt.title
                opt.copy(
                    sizeBytes = nextSize,
                    sizeIsEstimate = if (opt.sizeBytes <= 0L && pm.sizeBytes > 0L) false else opt.sizeIsEstimate,
                    acceptRanges = opt.acceptRanges || pm.acceptRanges,
                    dispositionName = nextDisp,
                    title = nextTitle,
                )
            }
        }
        val sizedAudios = audios.map { opt ->
            val pm = probedMeta[opt.url]
            if (pm == null) opt else {
                val nextSize = if (opt.sizeBytes <= 0L && pm.sizeBytes > 0L) pm.sizeBytes else opt.sizeBytes
                val nextDisp = opt.dispositionName.ifBlank { pm.dispositionName }
                opt.copy(
                    sizeBytes = nextSize,
                    sizeIsEstimate = if (opt.sizeBytes <= 0L && pm.sizeBytes > 0L) false else opt.sizeIsEstimate,
                    acceptRanges = opt.acceptRanges || pm.acceptRanges,
                    dispositionName = nextDisp,
                )
            }
        }

        // Deduplicate HLS audio renditions and filter direct audio fragments when parent DASH/HLS audio exists
        val hasAdaptiveAudioParent = sizedAudios.any { it.sourceKind == SourceKind.DASH || it.sourceKind == SourceKind.HLS }
        val dedupedAudios = sizedAudios
            .filter { !isLikelyFragmentUnderParent(it, hasAdaptiveAudioParent) }
            .distinctBy { opt ->
                if (opt.sourceKind == SourceKind.HLS) "hls_a:${opt.qualityLabel}:${canonicalStreamUrl(opt.url)}"
                else opt.id
            }
        val finalVideos = deduplicateVideoOptions(sizedVideos.distinctBy { it.id }, coveredHlsUrls)
        val effectiveDrmStatus = when {
            finalVideos.any { it.isDrm } || dedupedAudios.any { it.isDrm } -> drmStatus.takeIf { it != DrmStatus.NONE } ?: DrmStatus.MANIFEST_ENCRYPTED
            finalVideos.isEmpty() && dedupedAudios.isEmpty() -> drmStatus
            else -> DrmStatus.NONE
        }

        TabMediaSnapshot(
            tabId = tabId,
            pageUrl = pageUrl,
            pageTitle = pageTitle,
            isPrivate = isPrivate,
            drmStatus = effectiveDrmStatus,
            drmDetail = if (effectiveDrmStatus != DrmStatus.NONE) drmDetail else "",
            analyzing = false,
            probingExtractor = false,
            videos = finalVideos,
            audios = sortAudioOptions(dedupedAudios),
            images = images.distinctBy { it.url },
            subtitles = subtitles.distinctBy { it.url },
        )
    }

    private fun mergeWithProbe(cur: TabMediaSnapshot, probe: YtdlpEngine.ProbeOutput): TabMediaSnapshot {
        val drm = when {
            cur.drmStatus != DrmStatus.NONE -> cur.drmStatus
            probe.drmDetected -> DrmStatus.MANIFEST_ENCRYPTED
            else -> DrmStatus.NONE
        }
        val drmDetail = cur.drmDetail.ifBlank { probe.drmDetail }
        val videos = if (drm != DrmStatus.NONE && cur.videos.isEmpty() && probe.videos.isEmpty()) {
            emptyList()
        } else {
            val passiveFull = cur.videos.filter { !it.isPartialBuffer }
            val enrichedProbeVideos = if (probe.videos.size == 1 && passiveFull.isNotEmpty()) {
                val bestPassiveSize = passiveFull.maxOfOrNull { it.sizeBytes } ?: -1L
                val bestPassiveHeight = passiveFull.maxOfOrNull { it.qualityHeight } ?: 0
                val p = probe.videos[0]
                val nextSize = if (p.sizeBytes <= 0L && bestPassiveSize > 0L) bestPassiveSize else p.sizeBytes
                val nextHeight = if ((p.qualityHeight <= 0 || p.qualityHeight >= 9999) && bestPassiveHeight in 144..4320) bestPassiveHeight else p.qualityHeight
                val nextLabel = if (p.qualityLabel == "Original" && nextHeight in 144..4320) "Original (${nextHeight}p)" else p.qualityLabel
                listOf(
                    p.copy(
                        sizeBytes = nextSize,
                        sizeIsEstimate = if (p.sizeBytes <= 0L && bestPassiveSize > 0L) {
                            passiveFull.firstOrNull { it.sizeBytes == bestPassiveSize }?.sizeIsEstimate ?: false
                        } else p.sizeIsEstimate,
                        qualityHeight = nextHeight,
                        height = if (p.height <= 0 && nextHeight in 144..4320) nextHeight else p.height,
                        qualityLabel = nextLabel,
                    ),
                )
            } else probe.videos

            val combined = enrichedProbeVideos + cur.videos.map {
                if (it.durationSec == 0 && probe.durationSec > 0) {
                    val est = if (it.sizeBytes <= 0L) estimateMediaSizeBytes(it.bitrateKbps, probe.durationSec) else it.sizeBytes
                    it.copy(
                        durationSec = probe.durationSec,
                        sizeBytes = est,
                        sizeIsEstimate = it.sizeIsEstimate || (it.sizeBytes <= 0L && est > 0L),
                    )
                } else it
            }
            deduplicateVideoOptions(combined)
        }
        val hasExtractorFullAudio = probe.audios.any { it.sourceKind == SourceKind.YTDLP }
        val audios = sortAudioOptions(
            (probe.audios + cur.audios.filter { !hasExtractorFullAudio || it.sourceKind == SourceKind.YTDLP || it.sourceKind == SourceKind.HLS })
                .distinctBy { "${it.sourceKind}:${it.audioConvertFormat}:${it.ytdlpFormatSpec}:${canonicalStreamUrl(it.url)}" },
        )
        val subs = (probe.subtitles + cur.subtitles).distinctBy { it.url }
        val hasFullVideo = videos.any { !it.isPartialBuffer }
        return cur.copy(
            pageTitle = probe.title.ifBlank { cur.pageTitle },
            drmStatus = drm,
            drmDetail = drmDetail,
            analyzing = false,
            probingExtractor = false,
            videos = videos,
            audios = audios,
            subtitles = subs,
            error = if (!hasFullVideo && drm == DrmStatus.NONE) probe.error else null,
        )
    }

    internal fun guessTitleFromUrl(url: String, fallback: String): String {
        val rawPath = runCatching { java.net.URI(url).path }.getOrNull()
            ?: url.substringBefore('#').substringBefore('?')
        val seg = rawPath.trimEnd('/').substringAfterLast('/')
            .substringBeforeLast('.')
            .replace(Regex("[_-]+"), " ")
            .trim()
        val low = seg.lowercase(Locale.ROOT)
        val isGeneric = low in GENERIC_MEDIA_SEGMENTS ||
            GENERIC_MEDIA_SEGMENTS.any { low == it || low.startsWith("$it ") }
        val looksOpaqueToken = low.length >= 16 && !low.contains(' ') && low.all { it.isLetterOrDigit() }
        return seg.takeIf { it.length in 3..64 && !isGeneric && !looksOpaqueToken && !it.all { c -> c.isDigit() } }
            ?: YtdlpEngine.cleanMediaTitle(fallback).ifBlank { fallback }
    }

    private fun extFromUrlOrMime(url: String, mime: String, defaultExt: String): String {
        val pathExt = url.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (pathExt in setOf("mp4", "m4v", "webm", "mkv", "mov", "mp3", "m4a", "aac", "ogg", "opus", "flac", "wav", "jpg", "jpeg", "png", "webp", "gif", "avif", "vtt", "srt")) {
            return pathExt
        }
        return when {
            mime.contains("mp4") -> if (mime.startsWith("audio")) "m4a" else "mp4"
            mime.contains("webm") -> "webm"
            mime.contains("mpeg") -> "mp3"
            mime.contains("opus") -> "opus"
            mime.contains("ogg") -> "ogg"
            mime.contains("flac") -> "flac"
            mime.contains("png") -> "png"
            mime.contains("webp") -> "webp"
            mime.contains("gif") -> "gif"
            mime.contains("avif") -> "avif"
            mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
            else -> defaultExt
        }
    }
}
