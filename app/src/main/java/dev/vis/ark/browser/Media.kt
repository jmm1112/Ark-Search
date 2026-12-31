package dev.vis.ark.browser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.vis.ark.data.Prefs
import dev.vis.ark.player.ArkMediaButtonRouter
import dev.vis.ark.player.AudioOutputGuard
import dev.vis.ark.player.MediaButtonTarget
import dev.vis.ark.t
import org.json.JSONObject
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.MediaSession as GeckoMedia

/** Returns true only when web media belongs to a background tab and no blocking UI overlay is visible. */
internal fun shouldShowBackgroundMediaPill(
    mediaTabId: Long?,
    currentTabId: Long?,
    hasOverlay: Boolean,
): Boolean = mediaTabId != null && mediaTabId != currentTabId && !hasOverlay

internal data class SiteMediaControls(
    val canPrev: Boolean = false,
    val canNext: Boolean = false,
    val canLike: Boolean = false,
    val liked: Boolean = false,
)

internal data class MediaControlCapabilities(
    val showPrev: Boolean,
    val showNext: Boolean,
    val showLike: Boolean,
    val liked: Boolean,
)

internal fun resolveMediaCapabilities(
    geckoFeatures: Long,
    siteControls: SiteMediaControls,
): MediaControlCapabilities = MediaControlCapabilities(
    showPrev = (geckoFeatures and GeckoMedia.Feature.PREVIOUS_TRACK) != 0L || siteControls.canPrev,
    showNext = (geckoFeatures and GeckoMedia.Feature.NEXT_TRACK) != 0L || siteControls.canNext,
    showLike = siteControls.canLike,
    liked = siteControls.canLike && siteControls.liked,
)

internal fun buildMediaPlaybackActions(
    geckoFeatures: Long,
    caps: MediaControlCapabilities,
    durationMs: Long,
): Long {
    var actions = PlaybackState.ACTION_PLAY or
        PlaybackState.ACTION_PAUSE or
        PlaybackState.ACTION_PLAY_PAUSE or
        PlaybackState.ACTION_STOP
    if (caps.showNext) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
    if (caps.showPrev) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
    if ((geckoFeatures and GeckoMedia.Feature.SEEK_TO) != 0L || durationMs > 0) actions = actions or PlaybackState.ACTION_SEEK_TO
    if ((geckoFeatures and GeckoMedia.Feature.SEEK_FORWARD) != 0L) actions = actions or PlaybackState.ACTION_FAST_FORWARD
    if ((geckoFeatures and GeckoMedia.Feature.SEEK_BACKWARD) != 0L) actions = actions or PlaybackState.ACTION_REWIND
    return actions
}

/**
 * Web media (the Media Session API, plus any playing <audio>/<video>) on Android's media controls:
 * the notification, the lock screen, Bluetooth headset buttons, Android Auto and smart watches.
 * While something plays, a foreground service keeps it going with the screen off or Ark in the background.
 */
object Media {
    private const val TAG = "ArkMedia"
    const val CHANNEL = "media"
    const val NOTIFICATION_ID = 7_007
    internal const val CUSTOM_ACTION_LIKE = "dev.vis.ark.media.ACTION_LIKE"

    private lateinit var ctx: Context
    private var session: android.media.session.MediaSession? = null

    private var tab: Tab? = null
    private var gecko: GeckoMedia? = null
    private var features = 0L
    private val siteControlsByTab = HashMap<Long, SiteMediaControls>()
    private var title = ""
    private var artist = ""
    private var album = ""
    private var art: Bitmap? = null
    private var playing = false
    private var position = PlaybackState.PLAYBACK_POSITION_UNKNOWN
    private var duration = -1L
    private var rate = 1f
    /** The foreground service is up (started once per playback, then only its notification is updated). */
    private var serviceUp = false
    private var outputGuard: AudioOutputGuard? = null

    val hasActiveSession get() = gecko != null

    var activeTabId by mutableStateOf<Long?>(null)
        private set
    var mediaTitle by mutableStateOf("")
        private set
    var mediaArtist by mutableStateOf("")
        private set
    var playingState by mutableStateOf(false)
        private set

    private fun syncUiState() {
        activeTabId = if (gecko != null) tab?.id else null
        mediaTitle = title.ifBlank { tab?.displayTitle.orEmpty() }
        mediaArtist = artist.ifBlank { tab?.host.orEmpty() }
        playingState = playing && gecko != null
    }

    fun togglePlayPause() {
        if (playing) gecko?.pause() else gecko?.play()
    }

    internal fun shouldAllowBackgroundPlayback(prefsReady: Boolean, backgroundPlayPref: Boolean): Boolean =
        !prefsReady || backgroundPlayPref

    private fun bgPlayEnabled(): Boolean =
        shouldAllowBackgroundPlayback(Prefs.isReady, if (Prefs.isReady) Prefs.backgroundPlay else true)

    fun pauseTab(t: Tab) {
        if (tab === t && (playing || pausedForFocus)) {
            pausedForFocus = false
            gecko?.pause()
        }
    }

    fun pauseAll() {
        if (playing || pausedForFocus) {
            pausedForFocus = false
            gecko?.pause()
        }
    }

    fun stopMedia() {
        gecko?.pause()
        release()
    }

    // Audio focus, as every other browser and media app does: pause for calls and other players, duck for
    // navigation prompts, and resume after a short interruption that paused us.
    private var focus: AudioFocusRequest? = null
    private var pausedForFocus = false
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> { pausedForFocus = false; outputGuard?.stop(); if (playing) gecko?.pause(); abandonFocus() }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (playing) { pausedForFocus = true; gecko?.pause() }
            AudioManager.AUDIOFOCUS_GAIN -> if (pausedForFocus) { pausedForFocus = false; gecko?.play() }
        }
    }

    private fun requestFocus() {
        if (focus != null) return
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        if (runCatching { am.requestAudioFocus(req) }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED) != AudioManager.AUDIOFOCUS_REQUEST_FAILED) focus = req
    }

    private fun abandonFocus() {
        val f = focus ?: return
        focus = null
        runCatching { ctx.getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(f) }
    }

    fun init(c: Context) {
        if (::ctx.isInitialized) return
        ctx = c.applicationContext
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Playing media".t, NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        }
        outputGuard = AudioOutputGuard(
            context = ctx,
            isPlaybackActive = { gecko != null && (playing || pausedForFocus) },
            onPauseRequired = {
                pausedForFocus = false
                gecko?.pause()
            },
        )
    }

    private fun activeSiteControls(): SiteMediaControls =
        tab?.let { siteControlsByTab[it.id] } ?: SiteMediaControls()

    private fun currentCapabilities(): MediaControlCapabilities =
        resolveMediaCapabilities(features, activeSiteControls())

    fun onSiteControls(tab: Tab, canPrev: Boolean, canNext: Boolean, canLike: Boolean, liked: Boolean) {
        val next = SiteMediaControls(canPrev = canPrev, canNext = canNext, canLike = canLike, liked = liked)
        if (siteControlsByTab[tab.id] == next) return
        siteControlsByTab[tab.id] = next
        if (this.tab === tab && gecko != null) update()
    }

    private fun triggerPrevious() {
        if (has(GeckoMedia.Feature.PREVIOUS_TRACK)) {
            gecko?.previousTrack()
        } else if (activeSiteControls().canPrev) {
            tab?.send(JSONObject().put("type", "mediaControl").put("op", "prev"))
        }
    }

    private fun triggerNext() {
        if (has(GeckoMedia.Feature.NEXT_TRACK)) {
            gecko?.nextTrack()
        } else if (activeSiteControls().canNext) {
            tab?.send(JSONObject().put("type", "mediaControl").put("op", "next"))
        }
    }

    private fun toggleSiteLike() {
        val t = tab ?: return
        val cur = siteControlsByTab[t.id] ?: SiteMediaControls()
        if (cur.canLike) {
            siteControlsByTab[t.id] = cur.copy(liked = !cur.liked)
            if (gecko != null) update()
        }
        t.send(JSONObject().put("type", "mediaControl").put("op", "like"))
    }

    private fun androidSession(): android.media.session.MediaSession {
        session?.let { return it }
        val s = android.media.session.MediaSession(ctx, "Ark")
        s.setCallback(object : android.media.session.MediaSession.Callback() {
            override fun onPlay() { gecko?.play() }
            override fun onPause() { gecko?.pause() }
            override fun onStop() { gecko?.stop() }
            override fun onSkipToNext() { triggerNext() }
            override fun onSkipToPrevious() { triggerPrevious() }
            override fun onFastForward() { gecko?.seekForward() }
            override fun onRewind() { gecko?.seekBackward() }
            override fun onSeekTo(pos: Long) { gecko?.seekTo(pos / 1000.0, true) }
            override fun onCustomAction(action: String, extras: android.os.Bundle?) {
                if (action == CUSTOM_ACTION_LIKE) toggleSiteLike()
            }
            override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                if (ArkMediaButtonRouter.interceptSessionMediaButton(MediaButtonTarget.WEB_MEDIA, mediaButtonIntent)) {
                    return true
                }
                return super.onMediaButtonEvent(mediaButtonIntent)
            }
        })
        val open = Intent(ctx, dev.vis.ark.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        s.setSessionActivity(PendingIntent.getActivity(ctx, 1, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        session = s
        return s
    }

    fun delegate(t: Tab) = object : GeckoMedia.Delegate {
        override fun onActivated(s: GeckoSession, m: GeckoMedia) {
            tab = t; gecko = m
            title = t.displayTitle; artist = hostOf(t.url); album = ""; art = null
            syncUiState()
            t.send(JSONObject().put("type", "mediaControlQuery"))
        }

        override fun onDeactivated(s: GeckoSession, m: GeckoMedia) { if (gecko === m) release() }

        override fun onMetadata(s: GeckoSession, m: GeckoMedia, meta: GeckoMedia.Metadata) {
            if (gecko !== m) { tab = t; gecko = m }
            title = meta.title?.takeIf { it.isNotBlank() } ?: t.displayTitle
            artist = meta.artist?.takeIf { it.isNotBlank() } ?: hostOf(t.url)
            album = meta.album.orEmpty()
            art = null
            syncUiState()
            update()
            meta.artwork?.getBitmap(512)?.accept({ bmp -> if (gecko === m) { art = bmp; update() } }, { })
        }

        override fun onFeatures(s: GeckoSession, m: GeckoMedia, f: Long) { features = f; update() }

        override fun onPlay(s: GeckoSession, m: GeckoMedia) {
            tab = t; gecko = m; playing = true; pausedForFocus = false
            outputGuard?.start()
            requestFocus()
            if (title.isBlank()) title = t.displayTitle
            if (artist.isBlank()) artist = hostOf(t.url)
            t.send(JSONObject().put("type", "mediaControlQuery"))
            if (bgPlayEnabled() && Browser.isForeground) {
                (Browser.host as? dev.vis.ark.MainActivity)?.askNotificationsOnce()
            }
            syncUiState()
            update()
        }

        override fun onPause(s: GeckoSession, m: GeckoMedia) {
            if (gecko !== m) return
            playing = false
            if (!pausedForFocus) {
                outputGuard?.stop()
                abandonFocus()
                Browser.mediaIdle(t)
            }
            syncUiState()
            update()
        }
        override fun onStop(s: GeckoSession, m: GeckoMedia) {
            if (gecko === m) { release(); Browser.mediaIdle(t) }
        }

        override fun onPositionState(s: GeckoSession, m: GeckoMedia, st: GeckoMedia.PositionState) {
            if (gecko !== m) return
            position = if (st.position.isFinite() && st.position >= 0.0) (st.position * 1000).toLong() else 0L
            duration = if (st.duration.isFinite() && st.duration > 0) (st.duration * 1000).toLong() else -1L
            rate = if (st.playbackRate.isFinite() && st.playbackRate > 0.0) st.playbackRate.toFloat() else 1f
            update()
        }
    }

    /** A tab is closing: drop its controls. */
    fun tabClosed(t: Tab) {
        siteControlsByTab.remove(t.id)
        if (tab === t) release()
    }

    /** Whether [t] is currently playing audio/video (or paused briefly for a call or prompt). */
    fun playsIn(t: Tab): Boolean = tab === t && (playing || pausedForFocus)

    /**
     * Whether [t] must stay alive for its media: always while it plays, and (unless memory is short,
     * [pressure]) while it's paused with something still loaded to resume.
     */
    fun holds(t: Tab, pressure: Boolean): Boolean =
        bgPlayEnabled() && tab === t && (playing || pausedForFocus || (!pressure && gecko != null))

    private fun hostOf(u: String) = runCatching { android.net.Uri.parse(u).host?.removePrefix("www.") }.getOrNull().orEmpty()

    private fun has(f: Long) = features and f != 0L

    private fun update() {
        syncUiState()
        if (!::ctx.isInitialized || gecko == null) return
        val s = androidSession()
        val caps = currentCapabilities()
        val actions = buildMediaPlaybackActions(features, caps, duration)
        val pb = PlaybackState.Builder()
            .setActions(actions)
            .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, position, if (playing) rate else 0f)
        if (caps.showLike) {
            val likeIcon = if (caps.liked) dev.vis.ark.R.drawable.ic_media_like_filled else dev.vis.ark.R.drawable.ic_media_like_outline
            val likeLabel = if (caps.liked) "Unlike".t else "Like".t
            pb.addCustomAction(PlaybackState.CustomAction.Builder(CUSTOM_ACTION_LIKE, likeLabel, likeIcon).build())
        }
        s.setPlaybackState(pb.build())
        val md = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, album)
        if (duration > 0) md.putLong(MediaMetadata.METADATA_KEY_DURATION, duration)
        art?.let { md.putBitmap(MediaMetadata.METADATA_KEY_ART, it) }
        s.setMetadata(md.build())
        s.isActive = true

        // Start the service once when playback begins; after that (position ticks, pause, metadata) just update
        // its notification. Starting a foreground service on every tick risked Android killing Ark when one
        // start came while Ark was in the background.
        val allowService = bgPlayEnabled() || Browser.isForeground
        if (playing && !serviceUp && allowService) {
            runCatching { ctx.startForegroundService(Intent(ctx, MediaService::class.java)) }
                .onSuccess { serviceUp = true }
                .onFailure { Log.w(TAG, "couldn't start media service", it); notifyOnly() }
        } else if ((!playing || !allowService) && serviceUp) {
            // Paused or background play disabled: let the service leave the foreground (the notification stays, and can be swiped away).
            runCatching { ctx.startService(Intent(ctx, MediaService::class.java)) }.onFailure { notifyOnly() }
        } else notifyOnly()
    }

    private fun notifyOnly() {
        if (gecko == null) return
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification()) }
    }

    private fun action(icon: Int, label: String, code: String): Notification.Action {
        val i = Intent(ctx, MediaService::class.java).setAction(code)
        val pi = PendingIntent.getService(ctx, code.hashCode(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(ctx, icon), label, pi).build()
    }

    fun notification(): Notification {
        val s = androidSession()
        val caps = currentCapabilities()
        val acts = mutableListOf<Notification.Action>()
        if (caps.showPrev) acts += action(android.R.drawable.ic_media_previous, "Previous".t, "prev")
        acts += if (playing) action(android.R.drawable.ic_media_pause, "Pause".t, "pause") else action(android.R.drawable.ic_media_play, "Play".t, "play")
        if (caps.showNext) acts += action(android.R.drawable.ic_media_next, "Next".t, "next")
        if (caps.showLike) {
            val likeIcon = if (caps.liked) dev.vis.ark.R.drawable.ic_media_like_filled else dev.vis.ark.R.drawable.ic_media_like_outline
            val likeLabel = if (caps.liked) "Unlike".t else "Like".t
            acts += action(likeIcon, likeLabel, "like")
        }
        val compact = IntArray(acts.size) { it }.take(3).toIntArray()
        val b = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(dev.vis.ark.R.drawable.ic_stat_ark)
            .setContentTitle(title)
            .setContentText(artist)
            .setLargeIcon(art)
            .setOngoing(playing)
            .setVisibility(if (tab?.private == true) Notification.VISIBILITY_PRIVATE else Notification.VISIBILITY_PUBLIC)
            .setContentIntent(s.controller.sessionActivity)
            .setDeleteIntent(PendingIntent.getService(ctx, 9, Intent(ctx, MediaService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE))
            .setStyle(Notification.MediaStyle().setMediaSession(s.sessionToken).setShowActionsInCompactView(*compact))
        acts.forEach { b.addAction(it) }
        return b.build()
    }

    fun handle(action: String?) {
        when (action) {
            "play" -> gecko?.play()
            "pause" -> { pausedForFocus = false; outputGuard?.stop(); gecko?.pause() }
            "next" -> triggerNext()
            "prev" -> triggerPrevious()
            "like" -> toggleSiteLike()
            "stop" -> { gecko?.pause(); release() }
        }
    }

    val isPlaying get() = playing && gecko != null

    /** The service stopped being in the foreground (paused) or was stopped. */
    fun serviceStopped() { serviceUp = false }

    private fun release() {
        outputGuard?.stop()
        abandonFocus(); pausedForFocus = false; serviceUp = false
        playing = false; gecko = null; tab = null; features = 0; art = null; title = ""; artist = ""; album = ""; position = PlaybackState.PLAYBACK_POSITION_UNKNOWN; duration = -1
        syncUiState()
        session?.run { isActive = false; release() }
        session = null
        if (::ctx.isInitialized) {
            runCatching { ctx.stopService(Intent(ctx, MediaService::class.java)) }
            runCatching { ctx.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID) }
        }
    }
}

/** Keeps web audio/video playing while Ark is in the background, with the media notification on top. */
class MediaService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Media.init(this)
        // Reading mode › Listen shares this service for its lock-screen controls.
        val a = intent?.action
        if (a == "listen" || a?.startsWith("l_") == true) {
            if (!Listen.active) { stopSelf(); return START_NOT_STICKY }
            runCatching {
                if (Build.VERSION.SDK_INT >= 29) startForeground(Listen.NOTIFICATION_ID, Listen.notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
                else startForeground(Listen.NOTIFICATION_ID, Listen.notification())
            }
            if (!Listen.handle(a)) {
                // Web audio still playing keeps the service in the foreground; only Listen's notification changes.
                if (Media.isPlaying) {
                    runCatching { getSystemService(NotificationManager::class.java).notify(Listen.NOTIFICATION_ID, Listen.notification()) }
                    return START_NOT_STICKY
                }
                stopForeground(STOP_FOREGROUND_DETACH)
                if (!Listen.active) { stopSelf(); runCatching { getSystemService(NotificationManager::class.java).cancel(Listen.NOTIFICATION_ID) } }
                else runCatching { getSystemService(NotificationManager::class.java).notify(Listen.NOTIFICATION_ID, Listen.notification()) }
            }
            return START_NOT_STICKY
        }
        val n = Media.notification()
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) startForeground(Media.NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else startForeground(Media.NOTIFICATION_ID, n)
        }
        intent?.action?.let { Media.handle(it) }
        if (!Media.isPlaying || (Prefs.isReady && !Prefs.backgroundPlay && !Browser.isForeground)) {
            Media.serviceStopped()
            if (!Listen.playing) {
                stopForeground(STOP_FOREGROUND_DETACH)
                if (intent?.action == "stop") stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        Media.serviceStopped()
        Listen.serviceStopped()
        super.onDestroy()
    }
}
