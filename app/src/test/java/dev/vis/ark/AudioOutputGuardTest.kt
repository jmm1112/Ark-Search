package dev.vis.ark

import android.media.AudioDeviceInfo
import android.view.KeyEvent
import dev.vis.ark.player.MediaButtonTarget
import dev.vis.ark.player.MediaKeyAction
import dev.vis.ark.player.MediaKeyDeduper
import dev.vis.ark.player.isHeadsetOrEarbudDeviceType
import dev.vis.ark.player.resolveMediaKeyAction
import dev.vis.ark.player.selectMediaButtonTarget
import dev.vis.ark.player.shouldPauseForRemovedAudioTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioOutputGuardTest {

    @Test
    fun resolveMediaKeyAction_mapsExpectedDownEventsAndIgnoresUpOrRepeat() {
        assertEquals(
            MediaKeyAction.PAUSE,
            resolveMediaKeyAction(KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.ACTION_DOWN, 0),
        )
        assertEquals(
            MediaKeyAction.PLAY,
            resolveMediaKeyAction(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.ACTION_DOWN, 0),
        )
        assertEquals(
            MediaKeyAction.TOGGLE_PLAY_PAUSE,
            resolveMediaKeyAction(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.ACTION_DOWN, 0),
        )
        assertEquals(
            MediaKeyAction.TOGGLE_PLAY_PAUSE,
            resolveMediaKeyAction(KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.ACTION_DOWN, 0),
        )
        assertEquals(
            MediaKeyAction.STOP,
            resolveMediaKeyAction(KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.ACTION_DOWN, 0),
        )
        assertEquals(
            MediaKeyAction.NEXT,
            resolveMediaKeyAction(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_DOWN, 0),
        )
        assertEquals(
            MediaKeyAction.PREVIOUS,
            resolveMediaKeyAction(KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.ACTION_DOWN, 0),
        )
        assertEquals(
            MediaKeyAction.NONE,
            resolveMediaKeyAction(KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.ACTION_UP, 0),
        )
        assertEquals(
            MediaKeyAction.NONE,
            resolveMediaKeyAction(KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.ACTION_DOWN, 1),
        )
        assertEquals(
            MediaKeyAction.NONE,
            resolveMediaKeyAction(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_DOWN, 0),
        )
    }

    @Test
    fun headsetDeviceTypes_pauseOnRemovalAndIgnoreSpeakerOrScoOnlyTeardown() {
        assertTrue(isHeadsetOrEarbudDeviceType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertTrue(isHeadsetOrEarbudDeviceType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertTrue(isHeadsetOrEarbudDeviceType(AudioDeviceInfo.TYPE_WIRED_HEADSET))
        assertTrue(isHeadsetOrEarbudDeviceType(AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        assertTrue(isHeadsetOrEarbudDeviceType(AudioDeviceInfo.TYPE_USB_HEADSET))
        assertFalse(isHeadsetOrEarbudDeviceType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))

        assertTrue(
            shouldPauseForRemovedAudioTypes(
                removedTypes = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
                remainingOutputTypes = listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER),
            ),
        )
        assertTrue(
            shouldPauseForRemovedAudioTypes(
                removedTypes = listOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES),
                remainingOutputTypes = listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER),
            ),
        )
        assertFalse(
            shouldPauseForRemovedAudioTypes(
                removedTypes = listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER),
                remainingOutputTypes = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
            ),
        )
        // SCO teardown after a phone call should NOT pause music while A2DP earbuds remain connected.
        assertFalse(
            shouldPauseForRemovedAudioTypes(
                removedTypes = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO),
                remainingOutputTypes = listOf(
                    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                ),
            ),
        )
        // SCO removal with no remaining headset output should still pause safely.
        assertTrue(
            shouldPauseForRemovedAudioTypes(
                removedTypes = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO),
                remainingOutputTypes = listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER),
            ),
        )
    }

    @Test
    fun selectMediaButtonTarget_prefersCurrentlyPlayingPlayerOverPausedActivePlayer() {
        assertEquals(
            MediaButtonTarget.WEB_MEDIA,
            selectMediaButtonTarget(
                videoPlaying = false,
                audioPlaying = false,
                webPlaying = true,
                listenPlaying = false,
                videoActive = true,
                audioActive = true,
                webActive = true,
                listenActive = false,
            ),
        )
        assertEquals(
            MediaButtonTarget.AUDIO,
            selectMediaButtonTarget(
                videoPlaying = false,
                audioPlaying = true,
                webPlaying = true,
                listenPlaying = false,
                videoActive = true,
                audioActive = true,
                webActive = true,
                listenActive = false,
            ),
        )
        assertEquals(
            MediaButtonTarget.VIDEO,
            selectMediaButtonTarget(
                videoPlaying = false,
                audioPlaying = false,
                webPlaying = false,
                listenPlaying = false,
                videoActive = true,
                audioActive = true,
                webActive = false,
                listenActive = false,
            ),
        )
        assertNull(
            selectMediaButtonTarget(
                videoPlaying = false,
                audioPlaying = false,
                webPlaying = false,
                listenPlaying = false,
                videoActive = false,
                audioActive = false,
                webActive = false,
                listenActive = false,
            ),
        )
    }

    @Test
    fun mediaKeyDeduper_preventsDoubleToggleWhileAllowingIdempotentPauseAndDoubleTapPassthrough() {
        val deduper = MediaKeyDeduper()

        // Pause is idempotent and always allowed immediately.
        assertTrue(deduper.shouldProcess(MediaKeyAction.PAUSE, KeyEvent.KEYCODE_MEDIA_PAUSE, 100L, 1000L))
        assertTrue(deduper.shouldProcess(MediaKeyAction.PAUSE, KeyEvent.KEYCODE_MEDIA_PAUSE, 100L, 1010L))

        // Same toggle event from two dispatchers is deduplicated.
        assertTrue(deduper.shouldProcess(MediaKeyAction.TOGGLE_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 200L, 2000L))
        assertFalse(deduper.shouldProcess(MediaKeyAction.TOGGLE_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 200L, 2020L))
        assertTrue(deduper.wasExactEventHandled(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 200L, 2020L))

        // Distinct quick tap (double-tap) is NOT flagged as an exact duplicate, preserving Media3 double-tap-to-skip.
        assertFalse(deduper.wasExactEventHandled(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 380L, 2180L))

        // Rapid duplicate toggle within 250ms is rejected when executed via router.
        assertFalse(deduper.shouldProcess(MediaKeyAction.TOGGLE_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 380L, 2180L))

        // After 250ms, toggle is accepted again.
        assertTrue(deduper.shouldProcess(MediaKeyAction.TOGGLE_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 600L, 2400L))
    }
}
