package dev.vis.ark

import dev.vis.ark.media.MediaOutputValidator
import dev.vis.ark.media.buildRemuxAttemptArgs
import dev.vis.ark.media.buildYtdlpMergerPostprocessorArgs
import dev.vis.ark.media.isHevcVideo
import dev.vis.ark.player.ArkAudioState
import dev.vis.ark.player.AudioPlaybackOrigin
import dev.vis.ark.player.AudioRepeatMode
import dev.vis.ark.player.MediaViewerKind
import dev.vis.ark.player.PlayerItem
import dev.vis.ark.player.PlayerUtils
import dev.vis.ark.player.VideoScaleMode
import dev.vis.ark.player.shouldShowMiniAudioInDownloads
import dev.vis.ark.player.shouldShowMiniAudioInLocalMedia
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaPlayerUtilsTest {
    @Test
    fun classifyViewerKindDetectsVideoAudioAndImagesAndSkipsSvgOrDocs() {
        assertEquals(MediaViewerKind.VIDEO, PlayerUtils.classifyViewerKind("clip.mp4", "video/mp4"))
        assertEquals(MediaViewerKind.VIDEO, PlayerUtils.classifyViewerKind("movie.mkv", "application/octet-stream"))
        assertEquals(MediaViewerKind.VIDEO, PlayerUtils.classifyViewerKind("stream.m3u8", ""))
        assertEquals(MediaViewerKind.AUDIO, PlayerUtils.classifyViewerKind("song.flac", "audio/flac"))
        assertEquals(MediaViewerKind.AUDIO, PlayerUtils.classifyViewerKind("podcast.opus", "application/octet-stream"))
        assertEquals(MediaViewerKind.IMAGE, PlayerUtils.classifyViewerKind("photo.jpg", "image/jpeg"))
        assertEquals(MediaViewerKind.IMAGE, PlayerUtils.classifyViewerKind("shot.heic", ""))
        assertNull(PlayerUtils.classifyViewerKind("vector.svg", "image/svg+xml"))
        assertNull(PlayerUtils.classifyViewerKind("report.pdf", "application/pdf"))
        assertNull(PlayerUtils.classifyViewerKind("app.apk", "application/vnd.android.package-archive"))
    }

    @Test
    fun formatTimeAndDeltaHandleSecondsMinutesHoursAndNegatives() {
        assertEquals("00:00", PlayerUtils.formatTimeMs(0L))
        assertEquals("00:00", PlayerUtils.formatTimeMs(-5_000L))
        assertEquals("01:38", PlayerUtils.formatTimeMs(98_000L))
        assertEquals("1:05:09", PlayerUtils.formatTimeMs(3_909_000L))
        assertEquals("+00:10", PlayerUtils.formatSignedDeltaMs(10_000L))
        assertEquals("−00:25", PlayerUtils.formatSignedDeltaMs(-25_000L))
    }

    @Test
    fun doubleTapSeekClampsToMediaBounds() {
        assertEquals(15_000L, PlayerUtils.computeDoubleTapSeek(5_000L, 60_000L, 10_000L, forward = true))
        assertEquals(60_000L, PlayerUtils.computeDoubleTapSeek(55_000L, 60_000L, 10_000L, forward = true))
        assertEquals(0L, PlayerUtils.computeDoubleTapSeek(4_000L, 60_000L, 10_000L, forward = false))
        assertEquals(20_000L, PlayerUtils.computeDoubleTapSeek(30_000L, 60_000L, 10_000L, forward = false))
    }

    @Test
    fun swipeLevelAndHorizontalSeekRespondSmoothlyAndClamp() {
        val up = PlayerUtils.computeSwipeLevel(0.5f, dragDeltaPx = -200f, screenHeightPx = 1000f)
        assertTrue(up > 0.5f && up <= 1f)
        assertEquals(1f, PlayerUtils.computeSwipeLevel(0.95f, dragDeltaPx = -500f, screenHeightPx = 1000f), 0.001f)
        assertEquals(0f, PlayerUtils.computeSwipeLevel(0.05f, dragDeltaPx = 500f, screenHeightPx = 1000f), 0.001f)

        val seekForward = PlayerUtils.computeHorizontalSeekTarget(
            startPosMs = 60_000L,
            durationMs = 300_000L,
            dragDeltaPx = 500f,
            screenWidthPx = 1000f,
        )
        assertEquals(150_000L, seekForward)
        assertEquals(0L, PlayerUtils.computeHorizontalSeekTarget(10_000L, 60_000L, -1000f, 1000f))
        assertEquals(60_000L, PlayerUtils.computeHorizontalSeekTarget(50_000L, 60_000L, 1000f, 1000f))
    }

    @Test
    fun computeTargetVolumeStepMapsContinuousLevelsSymmetricallyWithoutTruncationFlutter() {
        val maxVol = 15
        assertEquals(0, PlayerUtils.computeTargetVolumeStep(0f, maxVol))
        assertEquals(0, PlayerUtils.computeTargetVolumeStep(0.004f, maxVol))
        assertEquals(0, PlayerUtils.computeTargetVolumeStep(-0.1f, maxVol))
        assertEquals(15, PlayerUtils.computeTargetVolumeStep(1f, maxVol))
        assertEquals(15, PlayerUtils.computeTargetVolumeStep(1.5f, maxVol))
        assertEquals(8, PlayerUtils.computeTargetVolumeStep(0.5333f, maxVol))
        assertEquals(8, PlayerUtils.computeTargetVolumeStep(0.50f, maxVol))
        assertEquals(7, PlayerUtils.computeTargetVolumeStep(0.48f, maxVol))
        assertEquals(1, PlayerUtils.computeTargetVolumeStep(0.067f, maxVol))
        assertEquals(1, PlayerUtils.computeTargetVolumeStep(0.03f, maxVol))
        assertEquals(1, PlayerUtils.computeTargetVolumeStep(0.02f, maxVol))
        assertEquals(1, PlayerUtils.computeTargetVolumeStep(0.01f, maxVol))
        assertTrue(PlayerUtils.isVolumeMuted(0f, 0))
        assertTrue(PlayerUtils.isVolumeMuted(0.004f, 0))
        assertFalse(PlayerUtils.isVolumeMuted(0.01f, 1))
        assertFalse(PlayerUtils.isVolumeMuted(0.02f, 1))
        assertFalse(PlayerUtils.isVolumeMuted(0.03f, 1))
        // Verify edge case when maxVolume is 0 or negative
        assertEquals(0, PlayerUtils.computeTargetVolumeStep(0.5f, 0))
    }

    @Test
    fun continuousVolumeSwipeDownDecreasesPredictablyAndDoesNotDropToZeroSuddenly() {
        val maxVol = 15
        val screenHeight = 1000f
        var level = 8f / maxVol.toFloat()
        var intVol = PlayerUtils.computeTargetVolumeStep(level, maxVol)
        assertEquals(8, intVol)

        // Small swipe down (e.g. 5px total across small drag events)
        for (i in 1..5) {
            level = PlayerUtils.computeSwipeLevel(level, dragDeltaPx = 1f, screenHeightPx = screenHeight)
            intVol = PlayerUtils.computeTargetVolumeStep(level, maxVol)
        }
        // Small 5px swipe must NOT drop volume to 0 (unlike the previous truncation bug!)
        assertEquals(8, intVol)

        // Moderate swipe down (e.g. 35px drag)
        for (i in 1..35) {
            level = PlayerUtils.computeSwipeLevel(level, dragDeltaPx = 1f, screenHeightPx = screenHeight)
        }
        intVol = PlayerUtils.computeTargetVolumeStep(level, maxVol)
        assertEquals(7, intVol)
        assertTrue("Volume level should decrease smoothly but remain positive", level > 0.45f)
    }

    @Test
    fun zoomRotationResolutionAndSpeedFormattingWorkCorrectly() {
        assertEquals(1f, PlayerUtils.clampZoom(0.2f), 0.001f)
        assertEquals(8f, PlayerUtils.clampZoom(15f), 0.001f)
        assertEquals(0f, PlayerUtils.wrapRotationDegrees(360f), 0.001f)
        assertEquals(270f, PlayerUtils.wrapRotationDegrees(-90f), 0.001f)
        assertEquals("4K", PlayerUtils.formatResolutionBadge(3840, 2160))
        assertEquals("1080p", PlayerUtils.formatResolutionBadge(1920, 1080))
        assertEquals("720p", PlayerUtils.formatResolutionBadge(720, 1280))
        assertEquals("12.0 MP", PlayerUtils.formatMegapixels(4000, 3000))
        assertEquals("1.0×", PlayerUtils.formatSpeedLabel(1.0f))
        assertEquals("1.25×", PlayerUtils.formatSpeedLabel(1.25f))
        assertEquals("2.0×", PlayerUtils.formatSpeedLabel(2.0f))
    }

    @Test
    fun resumeEqAndCyclingHelpersBehavePredictably() {
        assertFalse(PlayerUtils.shouldResumeSavedPosition(2_000L, 120_000L))
        assertTrue(PlayerUtils.shouldResumeSavedPosition(45_000L, 120_000L))
        assertFalse(PlayerUtils.shouldResumeSavedPosition(118_000L, 120_000L))

        assertEquals((-1500).toShort(), PlayerUtils.clampEqBandLevel(-5000, -1500, 1500))
        assertEquals(1500.toShort(), PlayerUtils.clampEqBandLevel(3000, -1500, 1500))

        assertEquals(AudioRepeatMode.ALL, PlayerUtils.nextRepeatMode(AudioRepeatMode.OFF))
        assertEquals(AudioRepeatMode.ONE, PlayerUtils.nextRepeatMode(AudioRepeatMode.ALL))
        assertEquals(AudioRepeatMode.OFF, PlayerUtils.nextRepeatMode(AudioRepeatMode.ONE))

        assertEquals(VideoScaleMode.FILL, PlayerUtils.nextScaleMode(VideoScaleMode.FIT))
        assertEquals(VideoScaleMode.FIT, PlayerUtils.nextScaleMode(VideoScaleMode.RATIO_4_3))
    }

    @Test
    fun videoNextAndPreviousResolutionHandleSingleMultiAndThresholdCases() {
        // Single item queue restarts at 0ms (returns null index)
        assertNull(PlayerUtils.resolveNextVideoIndex(0, queueSize = 1))
        assertNull(PlayerUtils.resolvePreviousVideoIndex(0, positionMs = 1_000L, queueSize = 1))

        // Multi-item Next advances and wraps cleanly
        assertEquals(1, PlayerUtils.resolveNextVideoIndex(0, queueSize = 3))
        assertEquals(2, PlayerUtils.resolveNextVideoIndex(1, queueSize = 3))
        assertEquals(0, PlayerUtils.resolveNextVideoIndex(2, queueSize = 3))

        // Multi-item Previous goes back near start (<=4s), or restarts current track past 4s
        assertNull(PlayerUtils.resolvePreviousVideoIndex(0, positionMs = 1_000L, queueSize = 3))
        assertNull(PlayerUtils.resolvePreviousVideoIndex(2, positionMs = 4_500L, queueSize = 3))
        assertEquals(1, PlayerUtils.resolvePreviousVideoIndex(2, positionMs = 3_999L, queueSize = 3))
    }

    @Test
    fun miniAudioPlayerVisibilityFollowsPlaybackOrigin() {
        val sampleItem = PlayerItem(uri = "content://audio/1", name = "Track 1", mime = "audio/mpeg")

        val inactive = ArkAudioState(isActive = false, currentItem = sampleItem, origin = AudioPlaybackOrigin.DOWNLOADS)
        assertFalse(shouldShowMiniAudioInDownloads(inactive))
        assertFalse(shouldShowMiniAudioInLocalMedia(inactive))

        val missingItem = ArkAudioState(isActive = true, currentItem = null, origin = AudioPlaybackOrigin.DOWNLOADS)
        assertFalse(shouldShowMiniAudioInDownloads(missingItem))
        assertFalse(shouldShowMiniAudioInLocalMedia(missingItem))

        val localOrigin = ArkAudioState(isActive = true, currentItem = sampleItem, origin = AudioPlaybackOrigin.LOCAL_MEDIA)
        assertFalse(shouldShowMiniAudioInDownloads(localOrigin))
        assertTrue(shouldShowMiniAudioInLocalMedia(localOrigin))

        val downloadsOrigin = ArkAudioState(isActive = true, currentItem = sampleItem, origin = AudioPlaybackOrigin.DOWNLOADS)
        assertTrue(shouldShowMiniAudioInDownloads(downloadsOrigin))
        assertTrue(shouldShowMiniAudioInLocalMedia(downloadsOrigin))
    }

    @Test
    fun safeSeekAndRapidAccumulatedSkipChainWithoutResetting() {
        assertEquals(0L, PlayerUtils.computeSafeSeekTarget(-2_000L, 60_000L))
        assertEquals(60_000L, PlayerUtils.computeSafeSeekTarget(90_000L, 60_000L))
        assertEquals(25_000L, PlayerUtils.computeSafeSeekTarget(25_000L, 0L))

        // Rapid double-tap forward while decoder still reports 0ms chains from last pending seek target
        val first = PlayerUtils.resolveAccumulatedSkipTarget(
            currentPosMs = 0L,
            lastSeekTargetMs = 0L,
            lastSeekAtMs = 0L,
            nowMs = 1_000L,
            durationMs = 120_000L,
            stepMs = 10_000L,
            forward = true,
        )
        assertEquals(10_000L, first)
        val second = PlayerUtils.resolveAccumulatedSkipTarget(
            currentPosMs = 0L,
            lastSeekTargetMs = first,
            lastSeekAtMs = 1_000L,
            nowMs = 1_400L,
            durationMs = 120_000L,
            stepMs = 10_000L,
            forward = true,
        )
        assertEquals(20_000L, second)
        val thirdBack = PlayerUtils.resolveAccumulatedSkipTarget(
            currentPosMs = 0L,
            lastSeekTargetMs = second,
            lastSeekAtMs = 1_400L,
            nowMs = 1_700L,
            durationMs = 120_000L,
            stepMs = 10_000L,
            forward = false,
        )
        assertEquals(10_000L, thirdBack)

        // Once the accumulation window expires, skip uses the real player position again
        val afterWindow = PlayerUtils.resolveAccumulatedSkipTarget(
            currentPosMs = 42_000L,
            lastSeekTargetMs = 20_000L,
            lastSeekAtMs = 1_400L,
            nowMs = 5_000L,
            durationMs = 120_000L,
            stepMs = 10_000L,
            forward = true,
        )
        assertEquals(52_000L, afterWindow)
    }

    @Test
    fun seekSnapBackResumeGuardAndPositionAcceptanceBehaveCorrectly() {
        assertTrue(PlayerUtils.isSeekSnapBack(requestedMs = 10_000L, actualMs = 0L))
        assertTrue(PlayerUtils.isSeekSnapBack(requestedMs = 45_000L, actualMs = 800L))
        assertFalse(PlayerUtils.isSeekSnapBack(requestedMs = 3_000L, actualMs = 0L))
        assertFalse(PlayerUtils.isSeekSnapBack(requestedMs = 30_000L, actualMs = 28_500L))

        assertTrue(PlayerUtils.shouldApplyResumeSeek("", "content://v/1", ""))
        assertFalse(PlayerUtils.shouldApplyResumeSeek("content://v/1", "content://v/1", ""))
        // Manual seek before STATE_READY must block saved resume seek from overwriting it
        assertFalse(PlayerUtils.shouldApplyResumeSeek("", "content://v/1", "content://v/1"))
        assertFalse(PlayerUtils.shouldApplyResumeSeek("", "", ""))

        // Suppress stale pre-seek 0ms poll inside grace window, but accept real position after window
        assertFalse(
            PlayerUtils.shouldAcceptPositionUpdate(
                nowMs = 1_200L,
                lastSeekAtMs = 1_000L,
                lastSeekTargetMs = 30_000L,
                reportedPosMs = 0L,
            ),
        )
        assertTrue(
            PlayerUtils.shouldAcceptPositionUpdate(
                nowMs = 1_200L,
                lastSeekAtMs = 1_000L,
                lastSeekTargetMs = 30_000L,
                reportedPosMs = 29_500L,
            ),
        )
        assertTrue(
            PlayerUtils.shouldAcceptPositionUpdate(
                nowMs = 1_800L,
                lastSeekAtMs = 1_000L,
                lastSeekTargetMs = 30_000L,
                reportedPosMs = 0L,
            ),
        )
    }

    @Test
    fun hevcDetectionAndSeekSafeRemuxArgsCoverAllFallbackVariants() {
        assertTrue(isHevcVideo("hev1.1.6.L120.90"))
        assertTrue(isHevcVideo("hvc1.1.6.L93.B0"))
        assertTrue(isHevcVideo("h265"))
        assertTrue(isHevcVideo("", "Movie.2026.1080p.HEVC.mp4"))
        assertTrue(isHevcVideo("", "clip_x265.mp4"))
        assertTrue(isHevcVideo("", "sample-h.265.mkv"))
        assertFalse(isHevcVideo("avc1.640028", "clip_1080p.mp4"))
        assertFalse(isHevcVideo("vp09.00.40.08", "sample.webm"))
        assertFalse(isHevcVideo("av01.0.05M.08", "video.mp4"))

        val hevcArgs = buildRemuxAttemptArgs("/v.mp4", "/a.m4a", "/out.mp4", isHevc = true)
        assertEquals(6, hevcArgs.size)
        // First three attempts tag HEVC as hvc1 for Android MediaCodec seeking
        for (i in 0..2) {
            assertTrue(hevcArgs[i].contains("-tag:v"))
            assertTrue(hevcArgs[i].contains("hvc1"))
            assertTrue(hevcArgs[i].contains("-avoid_negative_ts"))
            assertTrue(hevcArgs[i].contains("make_zero"))
            assertTrue(hevcArgs[i].contains("+faststart"))
            assertTrue(hevcArgs[i].contains("0:v:0"))
            assertTrue(hevcArgs[i].contains("1:a:0"))
        }
        // Last three attempts fall back cleanly without -tag:v hvc1
        for (i in 3..5) {
            assertFalse(hevcArgs[i].contains("-tag:v"))
            assertTrue(hevcArgs[i].contains("-avoid_negative_ts"))
            assertTrue(hevcArgs[i].contains("+faststart"))
        }

        val h264Args = buildRemuxAttemptArgs("/v.mp4", null, "/out.mp4", isHevc = false)
        assertEquals(3, h264Args.size)
        assertTrue(h264Args.none { it.contains("-tag:v") })
        assertTrue(h264Args.none { it.contains("1:a:0") })
        assertTrue(h264Args.all { it.contains("-avoid_negative_ts") && it.contains("+faststart") })

        assertTrue(buildYtdlpMergerPostprocessorArgs(isHevc = true).contains("-tag:v hvc1"))
        assertFalse(buildYtdlpMergerPostprocessorArgs(isHevc = false).contains("-tag:v"))
        assertTrue(buildYtdlpMergerPostprocessorArgs(isHevc = false).contains("-avoid_negative_ts make_zero"))
    }

    @Test
    fun fragmentedMp4BoxParserDetectsUnindexedFmp4WithoutFalsePositives() {
        fun box(type: String, payload: ByteArray): ByteArray {
            val total = 8 + payload.size
            val out = ByteArray(total)
            out[0] = ((total ushr 24) and 0xFF).toByte()
            out[1] = ((total ushr 16) and 0xFF).toByte()
            out[2] = ((total ushr 8) and 0xFF).toByte()
            out[3] = (total and 0xFF).toByte()
            type.toByteArray(Charsets.ISO_8859_1).copyInto(out, 4)
            payload.copyInto(out, 8)
            return out
        }

        val ftyp = box("ftyp", "isom\u0000\u0000\u0002\u0000isom".toByteArray(Charsets.ISO_8859_1))

        // Progressive MP4 with "moof" bytes inside mdat payload must NOT be flagged
        val progressiveWithMoofBytes = ftyp +
            box("moov", box("mvhd", ByteArray(16))) +
            box("mdat", "random moof mvex payload".toByteArray(Charsets.ISO_8859_1))
        assertFalse(MediaOutputValidator.isFragmentedMp4Bytes(progressiveWithMoofBytes))

        // Fragmented MP4 with moov/mvex and no sidx MUST be flagged
        val fmp4Mvex = ftyp +
            box("moov", box("mvhd", ByteArray(16)) + box("mvex", ByteArray(8))) +
            box("mdat", ByteArray(32))
        assertTrue(MediaOutputValidator.isFragmentedMp4Bytes(fmp4Mvex))

        // Fragmented MP4 with moof and no sidx MUST be flagged
        val fmp4Moof = ftyp +
            box("moov", box("mvhd", ByteArray(16))) +
            box("moof", ByteArray(24))
        assertTrue(MediaOutputValidator.isFragmentedMp4Bytes(fmp4Moof))

        // Indexed fragmented MP4 (has sidx) is seekable -> false
        val indexedFmp4 = ftyp +
            box("moov", box("mvhd", ByteArray(16)) + box("mvex", ByteArray(8))) +
            box("sidx", ByteArray(24)) +
            box("moof", ByteArray(24))
        assertFalse(MediaOutputValidator.isFragmentedMp4Bytes(indexedFmp4))

        // Non-MP4 bytes -> false
        assertFalse(MediaOutputValidator.isFragmentedMp4Bytes(ByteArray(32)))
    }

    @Test
    fun audioQueueReuseAndEqFrequencyFormattingWorkAccurately() {
        val q1 = listOf("content://a/1", "content://a/2", "content://a/3")
        val q2 = listOf("content://a/1", "content://a/9", "content://a/3")

        assertTrue(PlayerUtils.shouldReuseAudioQueue(true, q1, q1, currentIndex = 0, requestedIndex = 0))
        assertFalse(PlayerUtils.shouldReuseAudioQueue(false, q1, q1, currentIndex = 0, requestedIndex = 0))
        // Different track in same queue must reload
        assertFalse(PlayerUtils.shouldReuseAudioQueue(true, q1, q1, currentIndex = 0, requestedIndex = 2))
        // Different queue of same size sharing same current URI must NOT reuse stale queue
        assertFalse(PlayerUtils.shouldReuseAudioQueue(true, q1, q2, currentIndex = 0, requestedIndex = 0))

        assertEquals("0 Hz", PlayerUtils.formatEqFrequency(-100))
        assertEquals("60 Hz", PlayerUtils.formatEqFrequency(60))
        assertEquals("230 Hz", PlayerUtils.formatEqFrequency(230))
        assertEquals("910 Hz", PlayerUtils.formatEqFrequency(910))
        assertEquals("1 kHz", PlayerUtils.formatEqFrequency(1_000))
        assertEquals("1.5 kHz", PlayerUtils.formatEqFrequency(1_500))
        assertEquals("3.6 kHz", PlayerUtils.formatEqFrequency(3_600))
        assertEquals("14 kHz", PlayerUtils.formatEqFrequency(14_000))
    }

    @Test
    fun videoDeepAuditHelpersWorkAccurately() {
        // Rapid +10s, +10s, -10s while decoder still reports 0ms must detect backward direction on -10s
        assertTrue(
            PlayerUtils.resolveSeekDirection(
                targetMs = 20_000L,
                currentPosMs = 0L,
                lastSeekTargetMs = 10_000L,
                lastSeekAtMs = 1_000L,
                nowMs = 1_300L,
            ),
        )
        assertFalse(
            PlayerUtils.resolveSeekDirection(
                targetMs = 10_000L,
                currentPosMs = 0L,
                lastSeekTargetMs = 20_000L,
                lastSeekAtMs = 1_300L,
                nowMs = 1_600L,
            ),
        )
        // After window expires, compare against real player position
        assertFalse(
            PlayerUtils.resolveSeekDirection(
                targetMs = 25_000L,
                currentPosMs = 40_000L,
                lastSeekTargetMs = 10_000L,
                lastSeekAtMs = 1_000L,
                nowMs = 4_000L,
            ),
        )

        // Video speed snapping must round instead of truncating downward
        assertEquals(1.0f, PlayerUtils.snapVideoSpeed(0.99f), 0.001f)
        assertEquals(1.5f, PlayerUtils.snapVideoSpeed(1.48f), 0.001f)
        assertEquals(0.25f, PlayerUtils.snapVideoSpeed(0.10f), 0.001f)
        assertEquals(3.0f, PlayerUtils.snapVideoSpeed(3.50f), 0.001f)

        // Subtitle MIME detection handles display filenames and content types (opaque SAF URIs)
        assertEquals("text/vtt", PlayerUtils.guessSubtitleMime("movie.VTT", ""))
        assertEquals("text/vtt", PlayerUtils.guessSubtitleMime("content://docs/1234", "text/vtt"))
        assertEquals("text/x-ssa", PlayerUtils.guessSubtitleMime("anime.ass", "application/octet-stream"))
        assertEquals("text/x-ssa", PlayerUtils.guessSubtitleMime("anime.ssa", ""))
        assertEquals("application/ttml+xml", PlayerUtils.guessSubtitleMime("caption.ttml", ""))
        assertEquals("application/x-subrip", PlayerUtils.guessSubtitleMime("subtitles.srt", ""))
        assertEquals("application/x-subrip", PlayerUtils.guessSubtitleMime("content://docs/999", ""))
    }
}
