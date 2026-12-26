package dev.vis.ark.media

import java.io.StringReader
import java.net.URI
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource

/** Pure-Kotlin HLS (.m3u8) and DASH (.mpd) manifest parsers + DRM detectors. */
object PlaylistParser {

    data class HlsVariant(
        val url: String,
        val bandwidth: Int,
        val width: Int,
        val height: Int,
        val codecs: String,
        val audioGroupId: String,
        val name: String = "",
        val frameRate: Double = 0.0,
    )

    data class HlsRendition(
        val type: String, // AUDIO, SUBTITLES
        val groupId: String,
        val name: String,
        val lang: String,
        val url: String,
        val isDefault: Boolean = false,
        val autoSelect: Boolean = false,
    )

    data class HlsParseResult(
        val isMaster: Boolean,
        val drmStatus: DrmStatus,
        val drmDetail: String,
        val variants: List<HlsVariant>,
        val renditions: List<HlsRendition>,
    )

    data class HlsSegment(
        val url: String,
        val durationSec: Double,
        val keyMethod: String = "NONE",
        val keyUri: String = "",
        val keyIv: String = "",
        val byteRange: String = "", // HTTP Range header value e.g. "bytes=0-1023"
    )

    data class HlsMediaPlaylist(
        val drmStatus: DrmStatus,
        val drmDetail: String,
        val initMapUrl: String,
        val segments: List<HlsSegment>,
        val totalDurationSec: Double,
        val mediaSequence: Long = 0L,
        val initMapByteRange: String = "",
        val isLive: Boolean = false,
        val hasEndList: Boolean = true,
    )

    data class DashRepresentation(
        val id: String,
        val mime: String,
        val codecs: String,
        val bandwidth: Int,
        val width: Int,
        val height: Int,
        val lang: String,
        val kind: MediaKind,
        val baseUrl: String,
        val initUrl: String = "",
        val segmentUrls: List<String> = emptyList(),
        val durationSec: Int = 0,
        val isDrm: Boolean = false,
        val drmDetail: String = "",
    )

    data class DashParseResult(
        val drmStatus: DrmStatus,
        val drmDetail: String,
        val tracks: List<DashRepresentation>,
        val durationSec: Int = 0,
    )

    fun resolveUrl(base: String, ref: String): String {
        val r = ref.trim()
        if (r.isEmpty()) return ""
        if (r.startsWith("http://", true) || r.startsWith("https://", true)) return r
        return runCatching { URI(base).resolve(r).toString() }.getOrDefault(r)
    }

    internal fun parseIso8601DurationSec(raw: String): Int {
        if (raw.isBlank()) return 0
        val m = Regex("""^P(?:(\d+)D)?T?(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?$""", RegexOption.IGNORE_CASE)
            .find(raw.trim()) ?: return 0
        val days = m.groupValues[1].toDoubleOrNull() ?: 0.0
        val hours = m.groupValues[2].toDoubleOrNull() ?: 0.0
        val mins = m.groupValues[3].toDoubleOrNull() ?: 0.0
        val secs = m.groupValues[4].toDoubleOrNull() ?: 0.0
        return (days * 86400.0 + hours * 3600.0 + mins * 60.0 + secs).toInt().coerceAtLeast(0)
    }

    private fun parseAttrs(raw: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var i = 0
        val n = raw.length
        while (i < n) {
            while (i < n && (raw[i] == ',' || raw[i].isWhitespace())) i++
            val eq = raw.indexOf('=', i)
            if (eq <= i) break
            val key = raw.substring(i, eq).trim().uppercase()
            var vStart = eq + 1
            if (vStart < n && raw[vStart] == '"') {
                vStart++
                val vEnd = raw.indexOf('"', vStart)
                if (vEnd < 0) {
                    out[key] = raw.substring(vStart)
                    break
                }
                out[key] = raw.substring(vStart, vEnd)
                i = vEnd + 1
            } else {
                var vEnd = vStart
                while (vEnd < n && raw[vEnd] != ',') vEnd++
                out[key] = raw.substring(vStart, vEnd).trim()
                i = vEnd + 1
            }
        }
        return out
    }

    private fun detectHlsDrm(line: String): Pair<DrmStatus, String>? {
        if (!line.startsWith("#EXT-X-KEY", true) && !line.startsWith("#EXT-X-SESSION-KEY", true)) return null
        val attrs = parseAttrs(line.substringAfter(':', ""))
        val method = attrs["METHOD"]?.uppercase().orEmpty()
        val keyFormat = attrs["KEYFORMAT"]?.lowercase().orEmpty()
        if (method == "SAMPLE-AES" || method == "SAMPLE-AES-CTR" || method == "SAMPLE-AES-CENC" ||
            keyFormat.contains("edef8ba9") || keyFormat.contains("widevine") ||
            keyFormat.contains("fairplay") || keyFormat.contains("playready") ||
            keyFormat.contains("streamingkeydelivery")
        ) {
            val sys = when {
                keyFormat.contains("widevine") || keyFormat.contains("edef8ba9") -> "Widevine DRM"
                keyFormat.contains("fairplay") -> "FairPlay DRM"
                keyFormat.contains("playready") -> "PlayReady DRM"
                else -> method.ifBlank { "Encrypted DRM" }
            }
            return DrmStatus.MANIFEST_ENCRYPTED to sys
        }
        return null
    }

    fun parseHlsMaster(manifestUrl: String, text: String): HlsParseResult {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val variants = mutableListOf<HlsVariant>()
        val renditions = mutableListOf<HlsRendition>()
        var drmStatus = DrmStatus.NONE
        var drmDetail = ""
        var isMaster = false
        var pendingStream: Map<String, String>? = null

        for (line in lines) {
            detectHlsDrm(line)?.let { (st, detail) ->
                drmStatus = st
                if (drmDetail.isBlank()) drmDetail = detail
            }
            when {
                line.startsWith("#EXT-X-MEDIA:", true) -> {
                    isMaster = true
                    val a = parseAttrs(line.substringAfter(':', ""))
                    val type = a["TYPE"]?.uppercase().orEmpty()
                    val uri = a["URI"].orEmpty()
                    if (uri.isNotBlank() && (type == "AUDIO" || type == "SUBTITLES")) {
                        renditions += HlsRendition(
                            type = type,
                            groupId = a["GROUP-ID"].orEmpty(),
                            name = a["NAME"].orEmpty(),
                            lang = a["LANGUAGE"].orEmpty(),
                            url = resolveUrl(manifestUrl, uri),
                            isDefault = a["DEFAULT"]?.equals("YES", ignoreCase = true) == true,
                            autoSelect = a["AUTOSELECT"]?.equals("YES", ignoreCase = true) == true,
                        )
                    }
                }
                line.startsWith("#EXT-X-STREAM-INF:", true) -> {
                    isMaster = true
                    pendingStream = parseAttrs(line.substringAfter(':', ""))
                }
                line.startsWith("#") -> Unit
                pendingStream != null -> {
                    val a = pendingStream
                    pendingStream = null
                    val res = a["RESOLUTION"].orEmpty()
                    val w = res.substringBefore('x', "0").toIntOrNull() ?: 0
                    val h = res.substringAfter('x', "0").toIntOrNull() ?: 0
                    val bw = (a["BANDWIDTH"] ?: a["AVERAGE-BANDWIDTH"])?.toIntOrNull() ?: 0
                    val fps = a["FRAME-RATE"]?.toDoubleOrNull() ?: 0.0
                    variants += HlsVariant(
                        url = resolveUrl(manifestUrl, line),
                        bandwidth = bw,
                        width = w,
                        height = h,
                        codecs = a["CODECS"].orEmpty(),
                        audioGroupId = a["AUDIO"].orEmpty(),
                        name = a["NAME"].orEmpty(),
                        frameRate = fps,
                    )
                }
            }
        }
        return HlsParseResult(
            isMaster = isMaster,
            drmStatus = drmStatus,
            drmDetail = drmDetail,
            variants = variants.sortedWith(compareByDescending<HlsVariant> { it.height }.thenByDescending { it.bandwidth }),
            renditions = renditions,
        )
    }

    private fun parseByteRangeSpec(spec: String, fallbackOffset: Long): Pair<String, Long> {
        val clean = spec.trim()
        val len = clean.substringBefore('@').toLongOrNull() ?: 0L
        val off = clean.substringAfter('@', "").toLongOrNull() ?: fallbackOffset
        if (len <= 0L) return "" to fallbackOffset
        val end = off + len - 1L
        return "bytes=$off-$end" to (end + 1L)
    }

    fun parseHlsMediaPlaylist(playlistUrl: String, text: String): HlsMediaPlaylist {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        var drmStatus = DrmStatus.NONE
        var drmDetail = ""
        var initMapUrl = ""
        var initMapByteRange = ""
        var curMethod = "NONE"
        var curKeyUri = ""
        var curKeyIv = ""
        var nextDur = 0.0
        var totalDur = 0.0
        var mediaSequence = 0L
        var nextByteRange = ""
        var lastByteEnd = 0L
        var hasEndListTag = false
        var playlistType = ""
        val segments = mutableListOf<HlsSegment>()

        for (line in lines) {
            detectHlsDrm(line)?.let { (st, detail) ->
                drmStatus = st
                if (drmDetail.isBlank()) drmDetail = detail
            }
            when {
                line.equals("#EXT-X-ENDLIST", true) -> {
                    hasEndListTag = true
                }
                line.startsWith("#EXT-X-PLAYLIST-TYPE:", true) -> {
                    playlistType = line.substringAfter(':', "").trim().uppercase()
                }
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:", true) -> {
                    mediaSequence = line.substringAfter(':', "").trim().toLongOrNull() ?: 0L
                }
                line.startsWith("#EXT-X-MAP:", true) -> {
                    val a = parseAttrs(line.substringAfter(':', ""))
                    a["URI"]?.let { initMapUrl = resolveUrl(playlistUrl, it) }
                    a["BYTERANGE"]?.let { br ->
                        val (hdr, _) = parseByteRangeSpec(br, 0L)
                        if (hdr.isNotBlank()) initMapByteRange = hdr
                    }
                }
                line.startsWith("#EXT-X-KEY:", true) -> {
                    val a = parseAttrs(line.substringAfter(':', ""))
                    curMethod = a["METHOD"]?.uppercase().orEmpty().ifBlank { "NONE" }
                    if (curMethod == "NONE") {
                        curKeyUri = ""
                        curKeyIv = ""
                    } else {
                        curKeyUri = a["URI"]?.let { resolveUrl(playlistUrl, it) }.orEmpty()
                        curKeyIv = a["IV"].orEmpty()
                    }
                }
                line.startsWith("#EXT-X-BYTERANGE:", true) -> {
                    val (hdr, nextOff) = parseByteRangeSpec(line.substringAfter(':', ""), lastByteEnd)
                    if (hdr.isNotBlank()) {
                        nextByteRange = hdr
                        lastByteEnd = nextOff
                    }
                }
                line.startsWith("#EXTINF:", true) -> {
                    nextDur = line.substringAfter(':', "").substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                }
                line.startsWith("#") -> Unit
                else -> {
                    segments += HlsSegment(
                        url = resolveUrl(playlistUrl, line),
                        durationSec = nextDur,
                        keyMethod = curMethod,
                        keyUri = curKeyUri,
                        keyIv = curKeyIv,
                        byteRange = nextByteRange,
                    )
                    totalDur += nextDur
                    nextDur = 0.0
                    nextByteRange = ""
                }
            }
        }
        val effectiveHasEnd = hasEndListTag || playlistType == "VOD"
        val isLive = !effectiveHasEnd && segments.isNotEmpty()
        return HlsMediaPlaylist(
            drmStatus = drmStatus,
            drmDetail = drmDetail,
            initMapUrl = initMapUrl,
            segments = segments,
            totalDurationSec = totalDur,
            mediaSequence = mediaSequence,
            initMapByteRange = initMapByteRange,
            isLive = isLive,
            hasEndList = effectiveHasEnd,
        )
    }

    private data class DashSegTemplate(
        val initialization: String = "",
        val media: String = "",
        val timescale: Long = 1L,
        val duration: Long = 0L,
        val startNumber: Long = 1L,
        val timeline: List<Triple<Long, Long, Int>> = emptyList(), // (t or -1, d, r)
    )

    private fun readDashSegTemplate(node: org.w3c.dom.Node, fallback: DashSegTemplate?): DashSegTemplate {
        val attrs = node.attributes
        val init = attrs?.getNamedItem("initialization")?.nodeValue ?: fallback?.initialization.orEmpty()
        val media = attrs?.getNamedItem("media")?.nodeValue ?: fallback?.media.orEmpty()
        val timescale = attrs?.getNamedItem("timescale")?.nodeValue?.toLongOrNull()?.coerceAtLeast(1L)
            ?: fallback?.timescale ?: 1L
        val duration = attrs?.getNamedItem("duration")?.nodeValue?.toLongOrNull() ?: fallback?.duration ?: 0L
        val startNumber = attrs?.getNamedItem("startNumber")?.nodeValue?.toLongOrNull() ?: fallback?.startNumber ?: 1L
        val timeline = mutableListOf<Triple<Long, Long, Int>>()
        val kids = node.childNodes
        for (k in 0 until kids.length) {
            val ch = kids.item(k)
            if (ch.nodeName.endsWith("SegmentTimeline")) {
                val sKids = ch.childNodes
                for (si in 0 until sKids.length) {
                    val sn = sKids.item(si)
                    if (!sn.nodeName.endsWith("S")) continue
                    val sa = sn.attributes ?: continue
                    val d = sa.getNamedItem("d")?.nodeValue?.toLongOrNull() ?: continue
                    val t = sa.getNamedItem("t")?.nodeValue?.toLongOrNull() ?: -1L
                    val r = sa.getNamedItem("r")?.nodeValue?.toIntOrNull() ?: 0
                    timeline += Triple(t, d, r)
                }
            }
        }
        return DashSegTemplate(
            initialization = init,
            media = media,
            timescale = timescale,
            duration = duration,
            startNumber = startNumber,
            timeline = if (timeline.isNotEmpty()) timeline else fallback?.timeline.orEmpty(),
        )
    }

    private val dashVarToken = Regex("""\$([A-Za-z]+)(?:%0(\d+)d)?\$""")

    private fun expandDashTemplate(
        template: String,
        repId: String,
        bandwidth: Int,
        number: Long,
        time: Long,
    ): String {
        if (!template.contains('$')) return template
        return dashVarToken.replace(template.replace("$$", "\u0000")) { m ->
            val name = m.groupValues[1]
            val padWidth = m.groupValues[2].toIntOrNull()
            fun fmt(v: Long): String = if (padWidth != null && padWidth in 1..16) {
                v.toString().padStart(padWidth, '0')
            } else v.toString()

            when (name) {
                "RepresentationID" -> repId
                "Bandwidth" -> fmt(bandwidth.toLong())
                "Number" -> fmt(number)
                "Time" -> fmt(time)
                else -> m.value
            }
        }.replace('\u0000', '$')
    }

    fun parseDashMpd(manifestUrl: String, xmlText: String): DashParseResult {
        var drmStatus = DrmStatus.NONE
        var drmDetail = ""
        var mpdDurationSec = 0
        val tracks = mutableListOf<DashRepresentation>()

        runCatching {
            val factory = DocumentBuilderFactory.newInstance()
            runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            val doc = factory.newDocumentBuilder().parse(InputSource(StringReader(xmlText)))
            val mpdEl = doc.documentElement
            mpdDurationSec = parseIso8601DurationSec(
                mpdEl?.attributes?.getNamedItem("mediaPresentationDuration")?.nodeValue.orEmpty(),
            )
            var mpdBase = manifestUrl
            mpdEl?.childNodes?.let { mKids ->
                for (mi in 0 until mKids.length) {
                    val mch = mKids.item(mi)
                    if (mch.nodeName.endsWith("BaseURL")) {
                        val b = resolveUrl(manifestUrl, mch.textContent.orEmpty())
                        if (b.isNotBlank()) mpdBase = b
                    }
                }
            }

            fun classifyContentProtection(schemeRaw: String, valRaw: String): String? {
                val scheme = schemeRaw.lowercase()
                val valAttr = valRaw.lowercase()
                return when {
                    scheme.contains("edef8ba9") || valAttr.contains("widevine") -> "Widevine DRM"
                    scheme.contains("9a04f079") || valAttr.contains("playready") -> "PlayReady DRM"
                    scheme.contains("94ce86fb") || valAttr.contains("fairplay") -> "FairPlay DRM"
                    scheme.contains("e2719d58") || valAttr.contains("clearkey") -> "ClearKey DRM"
                    (scheme.contains("mp4protection") || scheme.contains("drm")) &&
                        (valAttr == "cenc" || valAttr == "cbcs" || valAttr == "cens" || valAttr == "cbc1") ->
                        "DRM (${valAttr.uppercase()})"
                    else -> null
                }
            }

            fun findDirectProtectionDetail(node: org.w3c.dom.Node?): String? {
                val kids = node?.childNodes ?: return null
                var fallbackDetail: String? = null
                for (ci in 0 until kids.length) {
                    val ch = kids.item(ci)
                    if (!ch.nodeName.endsWith("ContentProtection")) continue
                    val attrs = ch.attributes ?: continue
                    val scheme = attrs.getNamedItem("schemeIdUri")?.nodeValue.orEmpty()
                    val valAttr = attrs.getNamedItem("value")?.nodeValue.orEmpty()
                    val detected = classifyContentProtection(scheme, valAttr) ?: continue
                    if (!detected.startsWith("DRM (")) return detected
                    if (fallbackDetail == null) fallbackDetail = detected
                }
                return fallbackDetail
            }

            val mpdDrmDetail = findDirectProtectionDetail(mpdEl)
            if (mpdDrmDetail != null) {
                drmStatus = DrmStatus.MANIFEST_ENCRYPTED
                drmDetail = mpdDrmDetail
            }

            val sets = doc.getElementsByTagName("AdaptationSet")
            for (i in 0 until sets.length) {
                val setNode = sets.item(i)
                val setAttrs = setNode.attributes
                val contentType = setAttrs?.getNamedItem("contentType")?.nodeValue?.lowercase().orEmpty()
                val setMime = setAttrs?.getNamedItem("mimeType")?.nodeValue?.lowercase().orEmpty()
                val lang = setAttrs?.getNamedItem("lang")?.nodeValue.orEmpty()
                val setDrmDetail = findDirectProtectionDetail(setNode) ?: mpdDrmDetail
                val children = setNode.childNodes
                var setBase = mpdBase
                var setTemplate: DashSegTemplate? = null
                for (c in 0 until children.length) {
                    val ch = children.item(c)
                    when {
                        ch.nodeName.endsWith("BaseURL") -> {
                            val b = resolveUrl(mpdBase, ch.textContent.orEmpty())
                            if (b.isNotBlank()) setBase = b
                        }
                        ch.nodeName.endsWith("SegmentTemplate") -> {
                            setTemplate = readDashSegTemplate(ch, setTemplate)
                        }
                    }
                }
                for (c in 0 until children.length) {
                    val rep = children.item(c)
                    if (!rep.nodeName.endsWith("Representation")) continue
                    val ra = rep.attributes ?: continue
                    val mime = (ra.getNamedItem("mimeType")?.nodeValue ?: setMime).lowercase()
                    val codecs = (ra.getNamedItem("codecs")?.nodeValue ?: setAttrs?.getNamedItem("codecs")?.nodeValue).orEmpty()
                    val bw = ra.getNamedItem("bandwidth")?.nodeValue?.toIntOrNull() ?: 0
                    val w = ra.getNamedItem("width")?.nodeValue?.toIntOrNull() ?: 0
                    val h = ra.getNamedItem("height")?.nodeValue?.toIntOrNull() ?: 0
                    val id = ra.getNamedItem("id")?.nodeValue ?: "rep_${i}_$c"
                    var repBase = ""
                    var repTemplate: DashSegTemplate? = setTemplate
                    var segListInit = ""
                    val segListUrls = mutableListOf<String>()

                    val rKids = rep.childNodes
                    for (rk in 0 until rKids.length) {
                        val rch = rKids.item(rk)
                        when {
                            rch.nodeName.endsWith("BaseURL") -> {
                                repBase = resolveUrl(setBase, rch.textContent.orEmpty())
                            }
                            rch.nodeName.endsWith("SegmentTemplate") -> {
                                repTemplate = readDashSegTemplate(rch, setTemplate)
                            }
                            rch.nodeName.endsWith("SegmentList") -> {
                                val slKids = rch.childNodes
                                for (sk in 0 until slKids.length) {
                                    val sch = slKids.item(sk)
                                    when {
                                        sch.nodeName.endsWith("Initialization") -> {
                                            val u = sch.attributes?.getNamedItem("sourceURL")?.nodeValue.orEmpty()
                                            if (u.isNotBlank()) segListInit = resolveUrl(setBase, u)
                                        }
                                        sch.nodeName.endsWith("SegmentURL") -> {
                                            val u = sch.attributes?.getNamedItem("media")?.nodeValue.orEmpty()
                                            if (u.isNotBlank()) segListUrls += resolveUrl(setBase, u)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val effectiveBase = repBase.ifBlank { setBase }.ifBlank { manifestUrl }
                    var initUrl = segListInit
                    val segmentUrls = mutableListOf<String>()
                    segmentUrls += segListUrls
                    var repDurSec = mpdDurationSec

                    if (segmentUrls.isEmpty() && repTemplate != null && repTemplate.media.isNotBlank()) {
                        if (repTemplate.initialization.isNotBlank()) {
                            initUrl = resolveUrl(
                                effectiveBase,
                                expandDashTemplate(repTemplate.initialization, id, bw, repTemplate.startNumber, 0L),
                            )
                        }
                        val maxSegs = 25_000
                        if (repTemplate.timeline.isNotEmpty()) {
                            var curT = 0L
                            var num = repTemplate.startNumber
                            var totalUnits = 0L
                            for ((tAttr, d, rRaw) in repTemplate.timeline) {
                                if (tAttr >= 0L) curT = tAttr
                                val repeats = if (rRaw < 0) {
                                    if (mpdDurationSec > 0 && d > 0L) {
                                        (((mpdDurationSec.toLong() * repTemplate.timescale) - curT) / d - 1L).toInt().coerceIn(0, 10_000)
                                    } else 0
                                } else rRaw
                                for (repIdx in 0..repeats) {
                                    if (segmentUrls.size >= maxSegs) break
                                    val expanded = expandDashTemplate(repTemplate.media, id, bw, num, curT)
                                    segmentUrls += resolveUrl(effectiveBase, expanded)
                                    curT += d
                                    totalUnits += d
                                    num++
                                }
                            }
                            if (repDurSec == 0 && totalUnits > 0L) {
                                repDurSec = (totalUnits / repTemplate.timescale).toInt()
                            }
                        } else if (repTemplate.duration > 0L && mpdDurationSec > 0) {
                            val totalNeeded = ((mpdDurationSec.toDouble() * repTemplate.timescale) / repTemplate.duration)
                            val count = kotlin.math.ceil(totalNeeded).toInt().coerceIn(1, maxSegs)
                            for (idx in 0 until count) {
                                val num = repTemplate.startNumber + idx
                                val tVal = idx.toLong() * repTemplate.duration
                                val expanded = expandDashTemplate(repTemplate.media, id, bw, num, tVal)
                                segmentUrls += resolveUrl(effectiveBase, expanded)
                            }
                        }
                    }

                    val kind = when {
                        contentType == "audio" || mime.startsWith("audio/") -> MediaKind.AUDIO
                        contentType == "text" || mime.contains("vtt") || mime.contains("ttml") -> MediaKind.SUBTITLE
                        else -> MediaKind.VIDEO
                    }
                    val repDrmDetail = findDirectProtectionDetail(rep) ?: setDrmDetail
                    val repIsDrm = !repDrmDetail.isNullOrBlank()
                    if (repIsDrm) {
                        drmStatus = DrmStatus.MANIFEST_ENCRYPTED
                        if (drmDetail.isBlank()) drmDetail = repDrmDetail
                    }

                    tracks += DashRepresentation(
                        id = id,
                        mime = mime,
                        codecs = codecs,
                        bandwidth = bw,
                        width = w,
                        height = h,
                        lang = lang,
                        kind = kind,
                        baseUrl = effectiveBase,
                        initUrl = initUrl,
                        segmentUrls = segmentUrls,
                        durationSec = repDurSec,
                        isDrm = repIsDrm,
                        drmDetail = repDrmDetail.orEmpty(),
                    )
                }
            }
        }
        return DashParseResult(
            drmStatus = drmStatus,
            drmDetail = drmDetail,
            tracks = tracks.sortedWith(compareBy<DashRepresentation> { it.kind }.thenByDescending { it.height }.thenByDescending { it.bandwidth }),
            durationSec = mpdDurationSec,
        )
    }
}
