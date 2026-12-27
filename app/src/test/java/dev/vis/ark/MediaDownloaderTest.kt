package dev.vis.ark

import dev.vis.ark.browser.Downloads
import dev.vis.ark.media.DrmStatus
import dev.vis.ark.media.MediaAnalyzer
import dev.vis.ark.media.MediaCollection
import dev.vis.ark.media.MediaKind
import dev.vis.ark.media.MediaOption
import dev.vis.ark.media.MediaOutputValidator
import dev.vis.ark.media.MediaRegistry
import dev.vis.ark.media.NetworkSniffEvent
import dev.vis.ark.media.PlaylistParser
import dev.vis.ark.media.SourceKind
import dev.vis.ark.media.YtdlpEngine
import dev.vis.ark.media.collectionFor
import dev.vis.ark.media.estimateMediaSizeBytes
import dev.vis.ark.media.formatMediaDuration
import dev.vis.ark.media.inferMimeFromName
import dev.vis.ark.media.sanitizeMediaFilename
import dev.vis.ark.media.shortCodecLabel
import dev.vis.ark.ui.MenuLayout
import dev.vis.ark.ui.downloadItemLocalDate
import dev.vis.ark.ui.formatDownloadDayHeader
import dev.vis.ark.ui.formatDownloadItemMeta
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaDownloaderTest {

    @Test
    fun hlsMasterParsesVariantsRenditionsAndDrm() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="English",LANGUAGE="en",URI="audio/en.m3u8"
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="English CC",LANGUAGE="en",URI="subs/en.vtt"
            #EXT-X-STREAM-INF:BANDWIDTH=2800000,RESOLUTION=1920x1080,CODECS="avc1.640028",AUDIO="aud"
            1080p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=854x480,AUDIO="aud"
            480p/index.m3u8
        """.trimIndent()

        val parsed = PlaylistParser.parseHlsMaster("https://cdn.example.com/v/master.m3u8", m3u8)
        assertEquals(DrmStatus.NONE, parsed.drmStatus)
        assertEquals(2, parsed.variants.size)
        assertEquals(1080, parsed.variants[0].height)
        assertEquals("https://cdn.example.com/v/1080p/index.m3u8", parsed.variants[0].url)
        assertEquals(480, parsed.variants[1].height)
        assertEquals(2, parsed.renditions.size)
        assertEquals("https://cdn.example.com/v/audio/en.m3u8", parsed.renditions[0].url)
        assertEquals("https://cdn.example.com/v/subs/en.vtt", parsed.renditions[1].url)
    }

    @Test
    fun hlsMediaParsesAes128MediaSequenceByteRangeAndSampleAesDrm() {
        val aesPlaylist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-MEDIA-SEQUENCE:42
            #EXT-X-KEY:METHOD=AES-128,URI="https://cdn.example.com/key.bin",IV=0x00000000000000000000000000000001
            #EXTINF:6.0,
            #EXT-X-BYTERANGE:1024@512
            seg1.ts
            #EXTINF:5.5,
            seg2.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val clear = PlaylistParser.parseHlsMediaPlaylist("https://cdn.example.com/hls/720p.m3u8", aesPlaylist)
        assertEquals(DrmStatus.NONE, clear.drmStatus)
        assertEquals(42L, clear.mediaSequence)
        assertEquals(2, clear.segments.size)
        assertEquals("https://cdn.example.com/key.bin", clear.segments[0].keyUri)
        assertEquals("0x00000000000000000000000000000001", clear.segments[0].keyIv)
        assertEquals("bytes=512-1535", clear.segments[0].byteRange)
        assertEquals("https://cdn.example.com/hls/seg2.ts", clear.segments[1].url)
        assertEquals(11.5, clear.totalDurationSec, 0.01)

        val drmPlaylist = """
            #EXTM3U
            #EXT-X-KEY:METHOD=SAMPLE-AES,KEYFORMAT="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed",URI="skd://key"
            #EXTINF:6.0,
            enc.ts
        """.trimIndent()
        val drm = PlaylistParser.parseHlsMediaPlaylist("https://cdn.example.com/hls/drm.m3u8", drmPlaylist)
        assertEquals(DrmStatus.MANIFEST_ENCRYPTED, drm.drmStatus)
        assertTrue(drm.drmDetail.contains("Widevine", ignoreCase = true) || drm.drmDetail.contains("SAMPLE-AES"))
    }

    @Test
    fun dashMpdParsesTracksSegmentTemplateAndDetectsWidevineDrm() {
        val clearMpd = """
            <?xml version="1.0" encoding="utf-8"?>
            <MPD mediaPresentationDuration="PT3H5M10S">
              <Period>
                <AdaptationSet mimeType="video/mp4" lang="en">
                  <Representation id="v1080" bandwidth="4500000" width="1920" height="1080">
                    <BaseURL>video_1080.mp4</BaseURL>
                  </Representation>
                </AdaptationSet>
                <AdaptationSet contentType="audio" mimeType="audio/mp4" lang="en">
                  <Representation id="a128" bandwidth="128000">
                    <BaseURL>audio_128.m4a</BaseURL>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val parsed = PlaylistParser.parseDashMpd("https://cdn.example.com/stream/manifest.mpd", clearMpd)
        assertEquals(DrmStatus.NONE, parsed.drmStatus)
        assertEquals(11110, parsed.durationSec)
        assertEquals(2, parsed.tracks.size)
        assertEquals(MediaKind.VIDEO, parsed.tracks[0].kind)
        assertEquals(1080, parsed.tracks[0].height)
        assertEquals("https://cdn.example.com/stream/video_1080.mp4", parsed.tracks[0].baseUrl)
        assertEquals(MediaKind.AUDIO, parsed.tracks[1].kind)

        val templatedMpd = """
            <?xml version="1.0" encoding="utf-8"?>
            <MPD mediaPresentationDuration="PT12S">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <SegmentTemplate timescale="1000" initialization="${'$'}RepresentationID${'$'}/init.mp4" media="${'$'}RepresentationID${'$'}/seg-${'$'}Number%05d${'$'}-${'$'}Time${'$'}.m4s" startNumber="1">
                    <SegmentTimeline>
                      <S t="0" d="4000" r="2"/>
                    </SegmentTimeline>
                  </SegmentTemplate>
                  <Representation id="hd720" bandwidth="2200000" width="1280" height="720"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val tmpl = PlaylistParser.parseDashMpd("https://cdn.example.com/vod/dash.mpd", templatedMpd)
        assertEquals(1, tmpl.tracks.size)
        val tr = tmpl.tracks[0]
        assertEquals("https://cdn.example.com/vod/hd720/init.mp4", tr.initUrl)
        assertEquals(3, tr.segmentUrls.size)
        assertEquals("https://cdn.example.com/vod/hd720/seg-00001-0.m4s", tr.segmentUrls[0])
        assertEquals("https://cdn.example.com/vod/hd720/seg-00002-4000.m4s", tr.segmentUrls[1])
        assertEquals("https://cdn.example.com/vod/hd720/seg-00003-8000.m4s", tr.segmentUrls[2])

        val drmMpd = """
            <MPD>
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <ContentProtection schemeIdUri="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"/>
                  <Representation id="v1" bandwidth="1000000" height="720"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val drm = PlaylistParser.parseDashMpd("https://cdn.example.com/drm.mpd", drmMpd)
        assertEquals(DrmStatus.MANIFEST_ENCRYPTED, drm.drmStatus)
        assertEquals("Widevine DRM", drm.drmDetail)
    }

    @Test
    fun durationFormattingHandlesMultiHourStreams() {
        assertEquals("", formatMediaDuration(0))
        assertEquals("45s", formatMediaDuration(45))
        assertEquals("2m 5s", formatMediaDuration(125))
        assertEquals("3h 12m", formatMediaDuration(11525))
    }

    @Test
    fun ytdlpProbeParsesFormatsAudioOptionsSubtitlesAndDrmErrors() {
        val sampleJson = """
            {
              "title": "Demo Clip",
              "duration": 125,
              "thumbnail": "https://cdn.example.com/thumb.jpg",
              "formats": [
                {"format_id": "137", "height": 1080, "width": 1920, "vcodec": "avc1", "acodec": "none", "tbr": 3200.0},
                {"format_id": "22", "height": 720, "width": 1280, "vcodec": "avc1", "acodec": "mp4a", "tbr": 1500.0},
                {"format_id": "140", "vcodec": "none", "acodec": "mp4a", "abr": 128.0}
              ],
              "subtitles": {
                "en": [{"ext": "vtt", "url": "https://cdn.example.com/en.vtt"}]
              }
            }
        """.trimIndent()

        val probe = YtdlpEngine.parseProbeJson("https://example.com/watch?v=1", JSONObject(sampleJson))
        assertNotNull(probe)
        assertEquals("Demo Clip", probe.title)
        assertEquals(2, probe.videos.size) // Original (1080p) + 720p (no duplicate 1080p row)
        assertTrue(probe.videos.any { it.qualityHeight == 1080 && it.needsMux && it.videoCodec == "H.264" })
        assertTrue(probe.videos.any { it.qualityHeight == 720 && !it.needsMux })
        assertTrue(listOf("m4a", "mp3", "opus").all { fmt -> probe.audios.any { it.audioConvertFormat == fmt } })
        assertEquals(1, probe.subtitles.size)
        assertEquals("en", probe.subtitles[0].subtitleLang)

        assertTrue(YtdlpEngine.isDrmErrorText("ERROR: This video is DRM protected"))
        assertFalse(YtdlpEngine.isDrmErrorText("HTTP Error 404: Not Found"))
    }

    @Test
    fun mediaCollectionRoutingAndFilenameSanitizationWorkCleanly() {
        assertEquals(MediaCollection.MOVIES, collectionFor(MediaKind.VIDEO, "video/mp4", "clip.mp4"))
        assertEquals(MediaCollection.MUSIC, collectionFor(MediaKind.AUDIO, "audio/mpeg", "song.mp3"))
        assertEquals(MediaCollection.PICTURES, collectionFor(MediaKind.IMAGE, "image/webp", "photo.webp"))
        assertEquals(MediaCollection.DOWNLOADS, collectionFor(MediaKind.SUBTITLE, "text/vtt", "captions.vtt"))
        assertEquals(MediaCollection.MOVIES, collectionFor(null, null, "movie.mkv"))
        assertEquals(MediaCollection.MUSIC, collectionFor(null, "audio/opus", "voice"))

        assertEquals("My Video Clip.mp4", sanitizeMediaFilename("My: Video/Clip?*", "mp4"))
        assertEquals("track.mp3", sanitizeMediaFilename("track.mp3", "mp3"))
        assertEquals("audio/mpeg", inferMimeFromName("song.mp3"))
        assertEquals("text/vtt", inferMimeFromName("subs.vtt"))
    }

    @Test
    fun mediaRegistryIsolatesAndClearsPerTabAndMenuUsesMediaTile() {
        MediaRegistry.clearAll()
        val normalEvt = NetworkSniffEvent("https://site.test/watch", false, "https://cdn.test/v.mp4", "video/mp4", 1024L, "https://site.test/watch", "media")
        val privEvt = NetworkSniffEvent("https://priv.test/watch", true, "https://cdn.test/p.mp4", "video/mp4", 2048L, "https://priv.test/watch", "media")
        MediaRegistry.recordSniff(101L, normalEvt)
        MediaRegistry.recordSniff(102L, privEvt)

        assertEquals(1, MediaRegistry.eventsFor(101L).size)
        assertEquals(1, MediaRegistry.eventsFor(102L).size)

        MediaRegistry.clearTab(102L)
        assertTrue(MediaRegistry.eventsFor(102L).isEmpty())
        assertEquals(1, MediaRegistry.eventsFor(101L).size)

        MediaRegistry.clearAll()
        assertTrue(MediaRegistry.eventsFor(101L).isEmpty())

        assertTrue("media" in MenuLayout.GRID)
        assertTrue("duplicate" in MenuLayout.GRID)
        assertEquals("Ark Downloader", MenuLayout.label("media"))
        assertEquals(dev.vis.ark.ui.Sym.DownloadForOffline, MenuLayout.icon("media"))
    }

    @Test
    fun downloadDateHeadersAndMetaKeepDatesVisible() {
        val today = LocalDate.of(2026, 12, 25)
        val utc = ZoneOffset.UTC
        val dec19Ms = LocalDate.of(2026, 12, 19).atTime(17, 17).toInstant(utc).toEpochMilli()

        assertEquals(LocalDate.of(2026, 12, 19), downloadItemLocalDate(dec19Ms, utc))
        assertEquals("Today", formatDownloadDayHeader(today, today, utc, Locale.US))
        assertEquals("Yesterday", formatDownloadDayHeader(today.minusDays(1), today, utc, Locale.US))

        val olderHeader = formatDownloadDayHeader(LocalDate.of(2026, 12, 19), today, utc, Locale.US)
        assertTrue(olderHeader.contains("Dec") && olderHeader.contains("19") && olderHeader.contains("2026"))

        val withDate = formatDownloadItemMeta("112 MB", "release-assets.githubusercontent.com", dec19Ms, includeDate = true, Locale.US)
        val partsWithDate = withDate.split(" · ")
        assertEquals(3, partsWithDate.size)
        assertEquals("112 MB", partsWithDate[0])
        assertTrue(partsWithDate[1].contains("2026"))
        assertEquals("release-assets.githubusercontent.com", partsWithDate[2])

        val withTime = formatDownloadItemMeta("4.6 GB", "store5.gofile.io", dec19Ms, includeDate = false, Locale.US)
        val partsWithTime = withTime.split(" · ")
        assertEquals(3, partsWithTime.size)
        assertEquals("4.6 GB", partsWithTime[0])
        assertEquals("store5.gofile.io", partsWithTime[2])
    }

    @Test
    fun validatorRejectsManifestsErrorsAndEmptyMuxedMp4Outputs() {
        assertEquals(
            MediaOutputValidator.DetectedKind.HLS_MANIFEST,
            MediaOutputValidator.inspectHeader("#EXTM3U\n#EXT-X-VERSION:3\n".toByteArray()),
        )
        assertEquals(
            MediaOutputValidator.DetectedKind.DASH_MANIFEST,
            MediaOutputValidator.inspectHeader("<?xml version=\"1.0\"?><MPD></MPD>".toByteArray()),
        )
        assertEquals(
            MediaOutputValidator.DetectedKind.HTML_ERROR,
            MediaOutputValidator.inspectHeader("<!DOCTYPE html><html>403 Forbidden</html>".toByteArray()),
        )
        assertEquals(
            MediaOutputValidator.DetectedKind.JSON_ERROR,
            MediaOutputValidator.inspectHeader("{\"error\":\"expired token\"}".toByteArray()),
        )
        assertEquals(
            MediaOutputValidator.DetectedKind.MEDIA,
            MediaOutputValidator.inspectHeader(byteArrayOf(0, 0, 0, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())),
        )

        // Guard against Android MediaMuxer truncating a multi-GB fMP4 video to a ~2.4 KB moov header
        assertFalse(MediaOutputValidator.isPlausibleMuxedOutput(videoInputBytes = 4_000_000_000L, muxedOutputBytes = 2_450L))
        assertTrue(MediaOutputValidator.isPlausibleMuxedOutput(videoInputBytes = 50_000_000L, muxedOutputBytes = 49_500_000L))
    }

    @Test
    fun hlsDeduplicationHidesCoveredAndDuplicateSubPlaylistsAndEstimatesSizes() {
        val rawMasterVariants = listOf(
            MediaOption(
                id = "v800",
                url = "https://cdn.test/v/800/index.m3u8?tok=1",
                kind = MediaKind.VIDEO,
                sourceKind = SourceKind.HLS,
                title = "Movie",
                qualityLabel = "800p",
                qualityHeight = 800,
                bitrateKbps = 2500,
                durationSec = 3600,
            ),
            MediaOption(
                id = "v534",
                url = "https://cdn.test/v/534/index.m3u8?tok=1",
                kind = MediaKind.VIDEO,
                sourceKind = SourceKind.HLS,
                title = "Movie",
                qualityLabel = "534p",
                qualityHeight = 534,
                bitrateKbps = 1200,
                durationSec = 3600,
            ),
            MediaOption(
                id = "raw1",
                url = "https://cdn.test/v/800/index.m3u8?tok=2",
                kind = MediaKind.VIDEO,
                sourceKind = SourceKind.HLS,
                title = "Movie",
                qualityLabel = "HLS Stream",
                qualityHeight = 0,
            ),
            MediaOption(
                id = "raw2",
                url = "https://cdn.test/v/backup/playlist.m3u8",
                kind = MediaKind.VIDEO,
                sourceKind = SourceKind.HLS,
                title = "Movie",
                qualityLabel = "HLS Stream",
                qualityHeight = 0,
            ),
        )
        val deduped = MediaAnalyzer.deduplicateVideoOptions(
            rawMasterVariants,
            coveredHlsUrls = setOf("https://cdn.test/v/800/index.m3u8?tok=1", "https://cdn.test/v/534/index.m3u8?tok=1"),
        )
        assertEquals(2, deduped.size)
        assertEquals(listOf("800p", "534p"), deduped.map { it.qualityLabel })

        // Verify codec labels & bitrate-based size estimates
        assertEquals("H.264", shortCodecLabel("avc1.640028"))
        assertEquals("AV1", shortCodecLabel("av01.0.08M.08"))
        assertEquals("AAC", shortCodecLabel("mp4a.40.2"))
        assertEquals(3_600_000_000L / 8L, estimateMediaSizeBytes(bitrateKbps = 1000, durationSec = 3600))
    }

    @Test
    fun segmentedStatusAndHlsAudioLabelsAndContentRangeParsingWork() {
        val status = Downloads.formatSegmentedStatus(
            bytesDone = "272 MB",
            estTotal = "4.2 GB",
            segDone = 144,
            segTotal = 2411,
            speedAndEta = "18 MB/s · 3 min left",
        )
        assertEquals("272 MB / ~4.2 GB · 144 / 2411 segs · 18 MB/s · 3 min left", status)
        assertFalse(status.contains("144 B"))
        assertFalse(status.contains("2.4 kB"))

        val withPhase = Downloads.formatSegmentedStatus(
            bytesDone = "12 MB",
            estTotal = null,
            segDone = 8,
            segTotal = 40,
            phase = "Downloading audio track…",
        )
        assertEquals("Downloading audio track… · 12 MB · 8 / 40 segs", withPhase)

        assertEquals("Hindi · M4A", MediaAnalyzer.formatHlsAudioLabel("Hindi", "hi"))
        assertEquals("English · M4A", MediaAnalyzer.formatHlsAudioLabel("English", "english"))
        assertEquals("EN · M4A", MediaAnalyzer.formatHlsAudioLabel("", "en"))
        assertEquals("Default · M4A", MediaAnalyzer.formatHlsAudioLabel("", ""))
        assertEquals(
            (128L * 1000L / 8L) * (3 * 3600 + 14 * 60).toLong(),
            MediaAnalyzer.estimateHlsAudioSizeBytes(durationSec = 3 * 3600 + 14 * 60),
        )
        assertEquals(4_613_734_400L, MediaAnalyzer.parseContentRangeTotal("bytes 0-0/4613734400"))
        assertEquals(-1L, MediaAnalyzer.parseContentRangeTotal("bytes 0-0/*"))
        assertEquals(-1L, MediaAnalyzer.parseContentRangeTotal(null))
    }

    @Test
    fun youtubeNormalizationTitleCleanupAndCombinedSizesWork() {
        assertTrue(YtdlpEngine.isYouTubeUrl("https://m.youtube.com/watch?v=abc123"))
        assertTrue(YtdlpEngine.isYouTubeUrl("https://youtu.be/abc123"))
        assertFalse(YtdlpEngine.isYouTubeUrl("https://vimeo.com/123456"))

        assertEquals(
            "https://www.youtube.com/watch?v=abc123",
            YtdlpEngine.normalizeExtractorUrl("https://m.youtube.com/watch?v=abc123"),
        )
        assertEquals(
            "https://www.youtube.com/watch?v=xyz",
            YtdlpEngine.normalizeExtractorUrl("https://music.youtube.com/watch?v=xyz"),
        )
        assertEquals(
            "https://vimeo.com/123456",
            YtdlpEngine.normalizeExtractorUrl("https://vimeo.com/123456"),
        )

        assertEquals("Epic Documentary", YtdlpEngine.cleanMediaTitle("(3) Epic Documentary - YouTube"))
        assertEquals("Live Session", YtdlpEngine.cleanMediaTitle("Live Session | YouTube"))
        assertEquals("Plain Title", YtdlpEngine.cleanMediaTitle("Plain Title"))

        val splitJson = JSONObject(
            """
            {
              "title": "Split Stream Video",
              "duration": 100,
              "formats": [
                {"format_id": "137", "height": 1080, "width": 1920, "vcodec": "avc1", "acodec": "none", "filesize": 20000000},
                {"format_id": "140", "vcodec": "none", "acodec": "mp4a", "abr": 128.0, "filesize": 1600000},
                {"format_id": "18", "height": 360, "width": 640, "vcodec": "avc1", "acodec": "mp4a", "filesize": 5000000}
              ]
            }
            """.trimIndent(),
        )
        val probe = YtdlpEngine.parseProbeJson("https://www.youtube.com/watch?v=test", splitJson)
        assertNotNull(probe)
        val v1080 = probe.videos.first { it.qualityHeight == 1080 }
        assertTrue(v1080.needsMux)
        assertEquals(21_600_000L, v1080.sizeBytes)
        val v360 = probe.videos.first { it.qualityHeight == 360 }
        assertFalse(v360.needsMux)
        assertEquals(5_000_000L, v360.sizeBytes)
        assertTrue(probe.audios.all { it.sizeBytes > 0L })
    }

    @Test
    fun adaptiveChunkFilteringGenericTitleFallbackAndExtractorDedupWorkAcrossSites() {
        // YouTube adaptive chunks
        assertTrue(MediaAnalyzer.isAdaptiveChunkUrl("https://rr2---sn-abc.googlevideo.com/videoplayback?expire=1&itag=137&rn=4&rbuf=12000"))
        // Generic byte-range / adaptive chunks from other sites
        assertTrue(MediaAnalyzer.isAdaptiveChunkUrl("https://cdn.example.com/v/chunk.mp4?bytestart=0&byteend=65535"))
        assertTrue(MediaAnalyzer.isAdaptiveChunkUrl("https://cdn.example.com/v/video.mp4?range=0-1048575"))
        assertTrue(MediaAnalyzer.isAdaptiveChunkUrl("https://cdn.example.com/hls/seg001.m4s"))
        assertTrue(MediaAnalyzer.isAdaptiveChunkUrl("https://cdn.example.com/hls/seg001.ts"))
        // Real standalone direct video stays allowed
        assertFalse(MediaAnalyzer.isAdaptiveChunkUrl("https://cdn.example.com/movies/sample_720p.mp4?token=abc"))

        // Generic CDN filenames fall back to the clean page title
        assertEquals("Actual Video Title", MediaAnalyzer.guessTitleFromUrl("https://rr1.googlevideo.com/videoplayback?id=1", "Actual Video Title"))
        assertEquals("Actual Video Title", MediaAnalyzer.guessTitleFromUrl("https://cdn.example.com/v/index.m3u8", "Actual Video Title"))
        assertEquals("Actual Video Title", MediaAnalyzer.guessTitleFromUrl("https://cdn.example.com/v/master.m3u8", "Actual Video Title"))
        assertEquals("Actual Video Title", MediaAnalyzer.guessTitleFromUrl("https://cdn.example.com/v/a1b2c3d4e5f6g7h8i9j0.mp4", "Actual Video Title"))
        assertEquals("holiday trip", MediaAnalyzer.guessTitleFromUrl("https://cdn.example.com/videos/holiday_trip.mp4", "Fallback"))

        // Rotating-token DIRECT duplicates collapse; adaptive chunks drop; YTDLP hides DIRECT/MSE noise
        val directDupes = listOf(
            MediaOption(
                id = "c1",
                url = "https://rr1.googlevideo.com/videoplayback?rn=1&rbuf=100",
                kind = MediaKind.VIDEO,
                sourceKind = SourceKind.DIRECT,
                title = "videoplayback",
                qualityLabel = "MP4 · Original",
            ),
            MediaOption(
                id = "d1",
                url = "https://cdn.example.com/clip.mp4?tok=1",
                kind = MediaKind.VIDEO,
                sourceKind = SourceKind.DIRECT,
                title = "Clip",
                qualityLabel = "720p",
                qualityHeight = 720,
            ),
            MediaOption(
                id = "d2",
                url = "https://cdn.example.com/clip.mp4?tok=2",
                kind = MediaKind.VIDEO,
                sourceKind = SourceKind.DIRECT,
                title = "Clip",
                qualityLabel = "720p",
                qualityHeight = 720,
            ),
        )
        val dedupDirect = MediaAnalyzer.deduplicateVideoOptions(directDupes)
        assertEquals(1, dedupDirect.size)
        assertEquals("d1", dedupDirect[0].id)

        val withYtdlp = directDupes + listOf(
            MediaOption(
                id = "mse1",
                url = "ark-mse://1",
                kind = MediaKind.VIDEO,
                sourceKind = SourceKind.MSE,
                title = "Buffered",
                qualityLabel = "Buffered · MP4",
                isPartialBuffer = true,
            ),
            MediaOption(
                id = "yt1080",
                url = "https://www.youtube.com/watch?v=abc",
                kind = MediaKind.VIDEO,
                sourceKind = SourceKind.YTDLP,
                title = "Real Title",
                qualityLabel = "Original (1080p)",
                qualityHeight = 1080,
                ytdlpFormatSpec = "137+bestaudio",
            ),
        )
        val dedupYtdlp = MediaAnalyzer.deduplicateVideoOptions(withYtdlp)
        assertEquals(listOf("yt1080"), dedupYtdlp.map { it.id })
    }

    @Test
    fun ytdlpInitFailureReasonUnwrapsRootCauseCleanly() {
        val root = RuntimeException("ExtraFieldUtils registration failed")
        val wrapped = IllegalStateException("failed to initialize", root)
        assertEquals("RuntimeException: ExtraFieldUtils registration failed", YtdlpEngine.formatThrowableReason(wrapped))

        val bare = UnsatisfiedLinkError()
        assertEquals("UnsatisfiedLinkError", YtdlpEngine.formatThrowableReason(bare))
    }

    @Test
    fun ytdlpProgressDetailFallbackFormatAndErrorSummaryWorkCleanly() {
        assertEquals(
            "4.52MiB/s · ETA 02:34",
            YtdlpEngine.parseYtdlpDetailLine("[download]  12.3% of  824.00MiB at    4.52MiB/s ETA 02:34"),
        )
        assertEquals(
            "Merging audio & video…",
            YtdlpEngine.parseYtdlpDetailLine("[Merger] Merging formats into \"out.mp4\""),
        )
        assertEquals(
            "Fetching video info…",
            YtdlpEngine.parseYtdlpDetailLine("[youtube] Downloading android player API JSON"),
        )

        val opt1080 = MediaOption(
            id = "yt1080",
            url = "https://www.youtube.com/watch?v=abc",
            kind = MediaKind.VIDEO,
            sourceKind = SourceKind.YTDLP,
            title = "Demo",
            qualityLabel = "Original (1080p)",
            qualityHeight = 1080,
        )
        assertEquals(
            "bv*[ext=mp4][height<=1080]+ba[ext=m4a]/bv*[height<=1080]+ba/b[height<=1080]/bv*+ba/b",
            YtdlpEngine.buildFallbackFormatSpec(opt1080),
        )

        val ex = IllegalStateException("Process exited with code 1")
        assertEquals(
            "HTTP Error 403: Forbidden",
            YtdlpEngine.extractErrorSummary(ex, "ERROR: [youtube] abc123: HTTP Error 403: Forbidden"),
        )
    }

    @Test
    fun nonYouTubeShortVideoResolutionAndBitrateInferenceWork() {
        assertEquals(1080, YtdlpEngine.inferHeightFromHint("1920x1080"))
        assertEquals(720, YtdlpEngine.inferHeightFromHint("720x1280"))
        assertEquals(480, YtdlpEngine.inferHeightFromHint("https://cdn.example.com/clips/480p/video.mp4"))
        assertEquals(2160, YtdlpEngine.inferHeightFromHint("4K"))
        assertEquals(0, YtdlpEngine.inferHeightFromHint("https://cdn.example.com/clip.mp4"))

        val f = JSONObject("""{"vbr": 1800.0, "abr": 128.0}""")
        assertEquals(1928, YtdlpEngine.effectiveFormatBitrateKbps(f))

        // Generic short-video payload missing vcodec & tbr, using resolution + vbr + filesize_approx
        val shortJson = JSONObject(
            """
            {
              "title": "Short Clip",
              "duration": 20,
              "formats": [
                {"format_id": "hd", "ext": "mp4", "resolution": "720x1280", "vbr": 2000.0, "filesize_approx": 5500000}
              ]
            }
            """.trimIndent(),
        )
        val parsed = YtdlpEngine.parseProbeJson("https://site.example.com/reel/123", shortJson)
        assertEquals(1, parsed.videos.size)
        val v = parsed.videos[0]
        assertEquals(720, v.qualityHeight)
        assertEquals("Original (720p)", v.qualityLabel)
        assertEquals(5_500_000L, v.sizeBytes)
        assertTrue(v.sizeIsEstimate)

        // Root-level single direct format (no formats array)
        val rootOnlyJson = JSONObject(
            """
            {
              "title": "Direct Video",
              "duration": 15,
              "ext": "mp4",
              "filesize": 3200000,
              "url": "https://cdn.example.com/direct_1080p.mp4"
            }
            """.trimIndent(),
        )
        val rootParsed = YtdlpEngine.parseProbeJson("https://site.example.com/v/9", rootOnlyJson)
        assertEquals(1, rootParsed.videos.size)
        assertEquals(3_200_000L, rootParsed.videos[0].sizeBytes)
        assertEquals(1080, rootParsed.videos[0].qualityHeight)
    }

    @Test
    fun ytdlpStructuredProgressParsesMiBGiBKiBSpeedAndEtaWithoutFaking100B() {
        val p = YtdlpEngine.parseYtdlpProgress("[download]  43.0% of  ~614.00MiB at  714.16KiB/s ETA 07:44")
        assertEquals(43.0f, p.percent, 0.01f)
        val expectedTotal = (614.0 * 1024.0 * 1024.0).toLong()
        assertEquals(expectedTotal, p.totalBytes)
        assertEquals((0.43f * expectedTotal).toLong(), p.downloadedBytes)
        assertEquals((714.16 * 1024.0).toLong(), p.speedBytesPerSec)
        assertEquals(7L * 60L + 44L, p.etaSec)
        assertEquals("", p.phaseDetail)

        val giB = YtdlpEngine.parseYtdlpProgress("[download]  50.0% of   1.50GiB at   12.00MiB/s ETA 01:02:03")
        assertEquals((1.5 * 1024.0 * 1024.0 * 1024.0).toLong(), giB.totalBytes)
        assertEquals(12L * 1024L * 1024L, giB.speedBytesPerSec)
        assertEquals(3723L, giB.etaSec)

        // When yt-dlp doesn't provide a size token, Active uses progressPercentOverride instead of total=100L
        val unknownSize = Downloads.Active(
            id = 777L,
            name = "video.mp4",
            url = "https://example.com/watch",
            mime = "video/mp4",
            private = false,
            referrer = null,
            total = -1L,
            written = 0L,
            uri = null,
            state = Downloads.State.Running,
        )
        unknownSize.progressPercentOverride = 43
        unknownSize.etaSecondsOverride = 464L
        assertEquals(-1L, unknownSize.total)
        assertEquals(43, unknownSize.percent)
        assertEquals(0.43f, unknownSize.progress, 0.001f)
        assertEquals(464L, unknownSize.secondsLeft)
    }

    @Test
    fun ytdlpProbePreservesAllAvailableResolutionsAndAudioFormats() {
        val heights = listOf(2160, 1440, 1080, 720, 480, 360, 240, 144, 108, 96)
        val formatsArr = org.json.JSONArray()
        heights.forEachIndexed { i, h ->
            formatsArr.put(
                JSONObject()
                    .put("format_id", "v$h")
                    .put("ext", "mp4")
                    .put("height", h)
                    .put("width", (h * 16) / 9)
                    .put("vcodec", "avc1")
                    .put("acodec", "none")
                    .put("tbr", (10000 - i * 800).toDouble())
                    .put("filesize", (100_000_000L - i * 8_000_000L)),
            )
        }
        listOf(48, 64, 96, 128, 160, 192, 256).forEach { abr ->
            formatsArr.put(
                JSONObject()
                    .put("format_id", "a$abr")
                    .put("url", "https://cdn.example.com/audio_$abr.m4a")
                    .put("ext", "m4a")
                    .put("vcodec", "none")
                    .put("acodec", "mp4a")
                    .put("abr", abr.toDouble())
                    .put("filesize", abr * 10_000L),
            )
        }
        val root = JSONObject()
            .put("title", "Multi Resolution Video")
            .put("duration", 120)
            .put("formats", formatsArr)
        val parsed = YtdlpEngine.parseProbeJson("https://www.youtube.com/watch?v=multi", root)
        assertEquals(heights.size, parsed.videos.size)
        assertEquals(heights, parsed.videos.map { it.qualityHeight })
        // 4 one-tap targets + 7 raw audio bitrates
        assertEquals(11, parsed.audios.size)
    }

    @Test
    fun batchLinkValidationAndErrorMappingWorkCleanly() {
        val good = dev.vis.ark.ui.analyzeBatchLinkInput("https://youtu.be/abc123\nhttps://vimeo.com/456")
        assertEquals(2, good.validUrls.size)
        assertTrue(good.invalidLines.isEmpty())

        val bad = dev.vis.ark.ui.analyzeBatchLinkInput("not a link\nftp://files.example/a.mp4\nhttps://example.com/v.mp4")
        assertEquals(listOf("https://example.com/v.mp4"), bad.validUrls)
        assertEquals(listOf("not a link", "ftp://files.example/a.mp4"), bad.invalidLines)

        assertTrue(dev.vis.ark.ui.isStandalonePlaylistUrl("https://www.youtube.com/playlist?list=PL123"))
        assertFalse(dev.vis.ark.ui.isStandalonePlaylistUrl("https://www.youtube.com/watch?v=abc&list=PL123"))

        assertEquals(
            "This link uses DRM protection and cannot be downloaded.",
            dev.vis.ark.ui.formatBatchProbeError(YtdlpEngine.ProbeOutput(drmDetected = true)),
        )
        assertEquals(
            "This link isn't supported for video or audio download.",
            dev.vis.ark.ui.formatBatchProbeError(YtdlpEngine.ProbeOutput(error = "ERROR: Unsupported URL: https://example.com")),
        )
        assertEquals(
            "This video is unavailable or has been removed.",
            dev.vis.ark.ui.formatBatchProbeError(YtdlpEngine.ProbeOutput(error = "Video unavailable")),
        )
    }
}
