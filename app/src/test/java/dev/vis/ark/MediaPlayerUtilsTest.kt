package dev.vis.ark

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
}
