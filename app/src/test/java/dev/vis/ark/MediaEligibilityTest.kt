package dev.vis.ark

import dev.vis.ark.media.DrmStatus
import dev.vis.ark.media.MediaAnalyzer
import dev.vis.ark.media.MediaKind
import dev.vis.ark.media.MediaOption
import dev.vis.ark.media.PlaylistParser
import dev.vis.ark.media.SourceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaEligibilityTest {

    @Test
    fun dashMixedClearAndWidevineAdaptationSetsDetermineEligibilityPerStream() {
        val mpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD type="static" mediaPresentationDuration="PT120S">
              <Period>
                <AdaptationSet contentType="video" mimeType="video/mp4">
                  <Representation id="clear_720p" bandwidth="2500000" width="1280" height="720" codecs="avc1.4d401f">
                    <BaseURL>https://cdn.example/clear_720p.mp4</BaseURL>
                  </Representation>
                </AdaptationSet>
                <AdaptationSet contentType="video" mimeType="video/mp4">
                  <ContentProtection schemeIdUri="urn:mpeg:dash:mp4protection:2011" value="cenc"/>
                  <ContentProtection schemeIdUri="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"/>
                  <Representation id="drm_1080p" bandwidth="5000000" width="1920" height="1080" codecs="avc1.640028">
                    <BaseURL>https://cdn.example/drm_1080p.mp4</BaseURL>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val result = PlaylistParser.parseDashMpd("https://cdn.example/manifest.mpd", mpd)
        assertEquals(DrmStatus.MANIFEST_ENCRYPTED, result.drmStatus)
        assertEquals("Widevine DRM", result.drmDetail)
        assertEquals(2, result.tracks.size)

        val clearTrack = result.tracks.first { it.id == "clear_720p" }
        val drmTrack = result.tracks.first { it.id == "drm_1080p" }

        assertFalse(clearTrack.isDrm)
        assertEquals("", clearTrack.drmDetail)
        assertTrue(drmTrack.isDrm)
        assertEquals("Widevine DRM", drmTrack.drmDetail)

        val clearOption = MediaOption(
            id = "clear_720p",
            url = clearTrack.baseUrl,
            kind = MediaKind.VIDEO,
            sourceKind = SourceKind.DASH,
            title = "Fixture Video",
            qualityLabel = "720p DASH",
            qualityHeight = 720,
            isDrm = clearTrack.isDrm,
            eligibilityNote = clearTrack.drmDetail,
        )
        val drmOption = MediaOption(
            id = "drm_1080p",
            url = drmTrack.baseUrl,
            kind = MediaKind.VIDEO,
            sourceKind = SourceKind.DASH,
            title = "Fixture Video",
            qualityLabel = "1080p DASH",
            qualityHeight = 1080,
            isDrm = drmTrack.isDrm,
            eligibilityNote = drmTrack.drmDetail,
        )

        assertTrue(clearOption.isDownloadEligible)
        assertEquals("", clearOption.eligibilityReason())
        assertFalse(drmOption.isDownloadEligible)
        assertTrue(drmOption.eligibilityReason().contains("Widevine DRM"))
        assertTrue(drmOption.eligibilityReason().contains("provider-issued persistent license"))
    }

    @Test
    fun dashRepresentationLevelProtectionMarksOnlyProtectedRepresentation() {
        val mpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD type="static" mediaPresentationDuration="PT60S">
              <Period>
                <AdaptationSet contentType="video" mimeType="video/mp4">
                  <Representation id="clear_480p" bandwidth="1200000" width="854" height="480">
                    <BaseURL>https://cdn.example/clear_480p.mp4</BaseURL>
                  </Representation>
                  <Representation id="playready_720p" bandwidth="2800000" width="1280" height="720">
                    <ContentProtection schemeIdUri="urn:uuid:9a04f079-9840-4286-ab92-e65be0885f95"/>
                    <BaseURL>https://cdn.example/pr_720p.mp4</BaseURL>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val result = PlaylistParser.parseDashMpd("https://cdn.example/rep.mpd", mpd)
        assertEquals(DrmStatus.MANIFEST_ENCRYPTED, result.drmStatus)

        val clearTrack = result.tracks.first { it.id == "clear_480p" }
        val protectedTrack = result.tracks.first { it.id == "playready_720p" }

        assertFalse(clearTrack.isDrm)
        assertTrue(protectedTrack.isDrm)
        assertEquals("PlayReady DRM", protectedTrack.drmDetail)
    }

    @Test
    fun dashUnknownContentProtectionSchemeDoesNotTriggerFalsePositiveDrm() {
        val mpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD type="static" mediaPresentationDuration="PT90S">
              <Period>
                <AdaptationSet contentType="video" mimeType="video/mp4">
                  <ContentProtection schemeIdUri="urn:example:noop"/>
                  <ContentProtection schemeIdUri="urn:mpeg:dash:mp4protection:2011" value="none"/>
                  <Representation id="plain_720p" bandwidth="2200000" width="1280" height="720">
                    <BaseURL>https://cdn.example/plain_720p.mp4</BaseURL>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val result = PlaylistParser.parseDashMpd("https://cdn.example/noop.mpd", mpd)
        assertEquals(DrmStatus.NONE, result.drmStatus)
        assertEquals("", result.drmDetail)
        assertEquals(1, result.tracks.size)
        assertFalse(result.tracks[0].isDrm)
    }

    @Test
    fun hlsClassifiesClearMethodNoneAes128VsSampleAesAndWidevine() {
        val clearPlaylist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:6.0,
            seg_0.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val clearParsed = PlaylistParser.parseHlsMediaPlaylist("https://cdn.example/clear.m3u8", clearPlaylist)
        assertEquals(DrmStatus.NONE, clearParsed.drmStatus)

        val aes128Playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-KEY:METHOD=AES-128,URI="https://cdn.example/key.bin"
            #EXTINF:6.0,
            seg_0.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val aesParsed = PlaylistParser.parseHlsMediaPlaylist("https://cdn.example/aes.m3u8", aes128Playlist)
        assertEquals(DrmStatus.NONE, aesParsed.drmStatus)

        val sampleAesPlaylist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-KEY:METHOD=SAMPLE-AES,KEYFORMAT="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed",URI="data:text/plain;base64,AAA="
            #EXTINF:6.0,
            seg_0.m4s
            #EXT-X-ENDLIST
        """.trimIndent()
        val sampleAesParsed = PlaylistParser.parseHlsMediaPlaylist("https://cdn.example/drm.m3u8", sampleAesPlaylist)
        assertEquals(DrmStatus.MANIFEST_ENCRYPTED, sampleAesParsed.drmStatus)
        assertTrue(sampleAesParsed.drmDetail.isNotBlank())
    }

    @Test
    fun adaptiveChunkUrlDetectorFlagsFragmentsAndPreservesStandaloneFiles() {
        assertTrue(MediaAnalyzer.isAdaptiveChunkUrl("https://cdn.example/video/seg_1.mp4"))
        assertTrue(MediaAnalyzer.isAdaptiveChunkUrl("https://cdn.example/video/chunk-003.mp4"))
        assertTrue(MediaAnalyzer.isAdaptiveChunkUrl("https://cdn.example/video/init.mp4"))
        assertTrue(MediaAnalyzer.isAdaptiveChunkUrl("https://cdn.example/video/frag_12.m4s"))
        assertTrue(MediaAnalyzer.isAdaptiveChunkUrl("https://cdn.example/video/stream.mp4?bytestart=0&byteend=999"))
        assertFalse(MediaAnalyzer.isAdaptiveChunkUrl("https://cdn.example/video/movie.mp4"))
        assertFalse(MediaAnalyzer.isAdaptiveChunkUrl("https://cdn.example/video/lecture_part_final.mp4"))
    }

    @Test
    fun deduplicateVideoOptionsCollapsesTinyDirectFragmentsUnderParentDashStream() {
        val parentDash = MediaOption(
            id = "dash_720p",
            url = "https://cdn.example/manifest.mpd",
            kind = MediaKind.VIDEO,
            sourceKind = SourceKind.DASH,
            title = "Long Lecture",
            qualityLabel = "720p DASH",
            qualityHeight = 720,
            durationSec = 4740,
            segmentCount = 0,
        )
        val tinySizes = listOf(33_000L, 48_500L, 72_100L, 110_400L, 150_000L)
        val fragments = tinySizes.mapIndexed { idx, bytes ->
            MediaOption(
                id = "frag_$idx",
                url = "https://cdn.example/media/v${idx + 100}.mp4",
                kind = MediaKind.VIDEO,
                sourceKind = SourceKind.DIRECT,
                title = "Long Lecture",
                qualityLabel = "MP4",
                ext = "mp4",
                sizeBytes = bytes,
                durationSec = 4740,
            )
        }

        val deduplicated = MediaAnalyzer.deduplicateVideoOptions(listOf(parentDash) + fragments)
        assertEquals(1, deduplicated.size)
        assertEquals(SourceKind.DASH, deduplicated[0].sourceKind)
        assertEquals("720p DASH", deduplicated[0].qualityLabel)
        assertEquals(5, deduplicated[0].segmentCount)
    }

    @Test
    fun deduplicateVideoOptionsPreservesStandaloneSmallDirectMp4WithoutAdaptiveParent() {
        val standalone = MediaOption(
            id = "standalone_mp4",
            url = "https://cdn.example/clip/movie.mp4",
            kind = MediaKind.VIDEO,
            sourceKind = SourceKind.DIRECT,
            title = "Short Clip",
            qualityLabel = "MP4",
            ext = "mp4",
            sizeBytes = 120_000L,
            durationSec = 10,
        )

        val deduplicated = MediaAnalyzer.deduplicateVideoOptions(listOf(standalone))
        assertEquals(1, deduplicated.size)
        assertEquals(standalone.url, deduplicated[0].url)
    }
}
