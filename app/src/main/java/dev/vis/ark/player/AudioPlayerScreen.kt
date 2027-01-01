@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.player

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import dev.vis.ark.ui.ArkDropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.abs
import kotlinx.coroutines.launch
import androidx.compose.foundation.BorderStroke
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import dev.vis.ark.ui.MIcon
import dev.vis.ark.ui.Sym
import dev.vis.ark.ui.arcSheetContainerColor
import dev.vis.ark.ui.computePopupGlassContainerAlpha
import dev.vis.ark.ui.glassOn
import dev.vis.ark.ui.isAppDark

/**
 * Full-screen Material 3 Expressive Audio Player matching the scalloped artwork mockup.
 * Uses [ArkAudioHub] + [ArkAudioService] for seamless background playback, notification controls,
 * lock-screen metadata, equalizer, sleep timer, pitch/speed, and reorderable queue.
 */
@Composable
fun AudioPlayerScreen(
    request: MediaViewerRequest,
    onCollapse: () -> Unit,
    isActive: Boolean = true,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val dark = isAppDark()
    val state by ArkAudioHub.state.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        (ctx as? dev.vis.ark.MainActivity)?.askNotificationsOnce()
    }
    LaunchedEffect(request) {
        ArkAudioHub.playQueue(
            ctx,
            request.items,
            request.safeStartIndex,
            autoPlay = request.autoPlay,
            origin = request.audioOrigin,
        )
    }

    val currentItem = state.currentItem ?: request.items.getOrNull(request.safeStartIndex)
    val isFavorite = state.isFavorite

    var showMoreMenu by remember { mutableStateOf(false) }
    var showSpeedSheet by remember { mutableStateOf(false) }
    var showSleepSheet by remember { mutableStateOf(false) }
    var showQueueSheet by remember { mutableStateOf(false) }
    var showEqSheet by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val deleteScope = rememberCoroutineScope()

    val addLocalAudioPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            val newItems = uris.map { uri ->
                ArkMediaViewer.persistReadPermission(ctx, uri)
                ArkMediaViewer.buildPlayerItemFromUri(ctx, uri, hintMime = "audio/*", isLocalPicked = true)
            }
            ArkAudioHub.appendToQueue(ctx, newItems)
        }
    }

    var activeSeekWarning by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.seekWarningNonce) {
        val msg = state.seekWarningMessage
        if (state.seekWarningNonce > 0 && !msg.isNullOrBlank()) {
            activeSeekWarning = msg
            kotlinx.coroutines.delay(3_000L)
            activeSeekWarning = null
        }
    }
    LaunchedEffect(currentItem?.uri) {
        activeSeekWarning = null
    }

    val spinAngle = if (state.isPlaying) {
        val spinTransition = rememberInfiniteTransition(label = "artSpin")
        spinTransition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 36_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "angle",
        ).value
    } else {
        0f
    }

    BackHandler(enabled = isActive, onBack = onCollapse)

    val screenBg = if (dark && Prefs.oled) Color.Black else cs.background
    val playerGlass = glassOn()
    val topBtnBase = if (dark && Prefs.oled) Color(0xE60D0C0B) else arcSheetContainerColor(cs, dark)
    val topBtnBg = if (playerGlass) {
        topBtnBase.copy(alpha = computePopupGlassContainerAlpha(Prefs.glassStrength, Prefs.glassFade, blurActive = false))
    } else if (dark) {
        Color.Black.copy(alpha = 0.55f)
    } else {
        cs.surfaceContainerHigh.copy(alpha = 0.90f)
    }
    val topBtnBorder = if (dark) {
        BorderStroke(1.dp, Color.White.copy(alpha = if (playerGlass) 0.16f else 0.10f))
    } else {
        BorderStroke(1.dp, cs.outlineVariant.copy(alpha = if (playerGlass) 0.45f else 0.55f))
    }
    val topBtnTint = if (dark) Color.White else cs.onSurface

    val expressiveGlow = dev.vis.ark.ui.isExpressivePalette()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(screenBg)
            .background(
                Brush.radialGradient(
                    colors = when {
                        dark && expressiveGlow -> listOf(
                            cs.primary.copy(alpha = 0.38f),
                            cs.tertiary.copy(alpha = 0.18f),
                            screenBg,
                        )
                        dark -> listOf(
                            cs.primary.copy(alpha = 0.36f),
                            cs.primary.copy(alpha = 0.14f),
                            screenBg,
                        )
                        expressiveGlow -> listOf(
                            cs.primaryContainer.copy(alpha = 0.62f),
                            cs.tertiaryContainer.copy(alpha = 0.26f),
                            screenBg,
                        )
                        else -> listOf(
                            cs.primaryContainer.copy(alpha = 0.65f),
                            cs.primary.copy(alpha = 0.12f),
                            screenBg,
                        )
                    },
                    radius = 950f,
                ),
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 22.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Top bar
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Surface(
                    onClick = onCollapse,
                    shape = CircleShape,
                    color = topBtnBg,
                    border = topBtnBorder,
                    modifier = Modifier.size(48.dp).testTag("audio_collapse_button"),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        MIcon(Sym.KeyboardArrowDown, "Minimize".t, tint = topBtnTint)
                    }
                }
                Text(
                    text = "NOW PLAYING".t,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.6.sp,
                    color = cs.onBackground.copy(alpha = if (dark) 0.90f else 0.78f),
                    modifier = Modifier.weight(1f),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                Box {
                    Surface(
                        onClick = { showMoreMenu = true },
                        shape = CircleShape,
                        color = topBtnBg,
                        border = topBtnBorder,
                        modifier = Modifier.size(48.dp).testTag("audio_more_button"),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            MIcon(Sym.MoreVert, "More options".t, tint = topBtnTint)
                        }
                    }
                    val audioMenuColors = androidx.compose.material3.MenuDefaults.itemColors(
                        textColor = cs.onSurface,
                        leadingIconColor = cs.onSurfaceVariant,
                        trailingIconColor = cs.primary,
                    )
                    ArkDropdownMenu(
                        expanded = showMoreMenu,
                        onDismissRequest = { showMoreMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Add local audio".t) },
                            colors = audioMenuColors,
                            onClick = {
                                showMoreMenu = false
                                addLocalAudioPicker.launch(arrayOf("audio/*"))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Equalizer".t) },
                            colors = audioMenuColors,
                            onClick = {
                                showMoreMenu = false
                                showEqSheet = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Share audio".t) },
                            colors = audioMenuColors,
                            onClick = {
                                showMoreMenu = false
                                currentItem?.let { ArkMediaViewer.shareItem(ctx, it) }
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Open externally".t) },
                            colors = audioMenuColors,
                            onClick = {
                                showMoreMenu = false
                                currentItem?.let { ArkMediaViewer.openExternally(ctx, it) }
                            },
                        )
                        if (currentItem != null && LocalMediaActions.canAttemptDelete(ctx, currentItem)) {
                            DropdownMenuItem(
                                text = { Text("Delete".t, color = cs.error) },
                                colors = audioMenuColors,
                                onClick = {
                                    showMoreMenu = false
                                    confirmDelete = true
                                },
                                modifier = Modifier.testTag("audio_delete_menu_item"),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.weight(0.9f))

            // Scalloped Cookie Album Art Frame in Expressive mode; clean rounded frame otherwise.
            val artShape = if (expressiveGlow) {
                MaterialShapes.Cookie12Sided.toShape()
            } else {
                RoundedCornerShape(dev.vis.ark.ui.rd(32.dp))
            }
            val artRotation = if (expressiveGlow && state.isPlaying) spinAngle * 0.25f else 0f
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth(0.76f)
                    .aspectRatio(1f),
            ) {
                // Outer ring behind artwork
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .rotate(artRotation)
                        .clip(artShape)
                        .background(if (dark) Color.Black else cs.surfaceContainerHighest),
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxSize(0.93f)
                        .rotate(artRotation)
                        .clip(artShape)
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    cs.primaryContainer.copy(alpha = 0.95f),
                                    cs.primary.copy(alpha = 0.65f),
                                    cs.surfaceContainerHighest,
                                ),
                            ),
                        ),
                ) {
                    val bmp = state.artwork
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = state.extractedTitle.ifBlank { currentItem?.name ?: "Album art".t },
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(
                            imageVector = PlayerIcons.MusicNote,
                            contentDescription = null,
                            tint = cs.onPrimaryContainer.copy(alpha = 0.85f),
                            modifier = Modifier.size(92.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.weight(0.9f))

            // Track Title + Subtitle + Heart
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.weight(1f)) {
                    val title = state.extractedTitle.ifBlank { currentItem?.name?.substringBeforeLast('.') ?: "Audio".t }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = cs.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    val subParts = listOfNotNull(
                        state.extractedArtist.takeIf { it.isNotBlank() }
                            ?: if (currentItem?.isLocalPicked == true) "Local Audio".t else "Downloaded Audio".t,
                        currentItem?.extension?.takeIf { it.isNotBlank() },
                        currentItem?.size?.let { PlayerUtils.formatFileSize(it) }?.takeIf { it.isNotBlank() },
                    )
                    Text(
                        text = subParts.joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = {
                        if (currentItem != null) {
                            ArkAudioHub.toggleCurrentFavorite(ctx)
                        }
                    },
                    modifier = Modifier.testTag("audio_favorite_button"),
                ) {
                    Icon(
                        imageVector = if (isFavorite) PlayerIcons.Favorite else PlayerIcons.FavoriteBorder,
                        contentDescription = "Favorite".t,
                        tint = cs.primary,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }

            state.errorMessage?.let { err ->
                Spacer(Modifier.height(6.dp))
                Text(err, style = MaterialTheme.typography.bodySmall, color = cs.error, maxLines = 2)
            }
            if (state.errorMessage == null) {
                activeSeekWarning?.let { warn ->
                    Spacer(Modifier.height(6.dp))
                    Text(warn, style = MaterialTheme.typography.bodySmall, color = cs.primary, maxLines = 2)
                }
            }

            Spacer(Modifier.height(14.dp))

            // Animated Wavy Seek Slider
            WavySeekSlider(
                positionMs = state.positionMs,
                durationMs = state.durationMs,
                bufferedMs = state.bufferedMs,
                isPlaying = state.isPlaying,
                accentColor = cs.primary,
                trackColor = cs.onSurface.copy(alpha = if (dark) 0.22f else 0.16f),
                bufferedColor = cs.onSurface.copy(alpha = if (dark) 0.36f else 0.28f),
                onSeek = { ArkAudioHub.seekTo(it) },
            )
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            ) {
                Text(PlayerUtils.formatTimeMs(state.positionMs), style = MaterialTheme.typography.labelLarge, color = cs.onBackground)
                Text(PlayerUtils.formatTimeMs(state.durationMs), style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
            }

            Spacer(Modifier.height(18.dp))

            // Main Transport Row (Shuffle · Prev · Squircle Play/Pause · Next · Repeat)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            ) {
                IconButton(
                    onClick = { ArkAudioHub.toggleShuffle(ctx) },
                    modifier = Modifier.testTag("audio_shuffle_button"),
                ) {
                    Icon(
                        imageVector = PlayerIcons.Shuffle,
                        contentDescription = "Shuffle".t,
                        tint = if (state.shuffleEnabled) cs.primary else cs.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = { ArkAudioHub.previous() },
                    modifier = Modifier.testTag("audio_prev_button"),
                ) {
                    MIcon(Sym.SkipPrevious, "Previous".t, Modifier.size(32.dp), tint = cs.primary)
                }
                SquirclePlayButton(
                    isPlaying = state.isPlaying,
                    onClick = { ArkAudioHub.togglePlayPause() },
                    size = 82.dp,
                    cornerRadius = 28.dp,
                    containerColor = cs.primary,
                    contentColor = cs.onPrimary,
                    testTag = "audio_play_pause_button",
                )
                IconButton(
                    onClick = { ArkAudioHub.next() },
                    modifier = Modifier.testTag("audio_next_button"),
                ) {
                    MIcon(Sym.SkipNext, "Next".t, Modifier.size(32.dp), tint = cs.primary)
                }
                IconButton(
                    onClick = { ArkAudioHub.cycleRepeatMode(ctx) },
                    modifier = Modifier.testTag("audio_repeat_button"),
                ) {
                    Icon(
                        imageVector = if (state.repeatMode == AudioRepeatMode.ONE) PlayerIcons.RepeatOne else PlayerIcons.Repeat,
                        contentDescription = "Repeat: %s".t(state.repeatMode.label.t),
                        tint = if (state.repeatMode != AudioRepeatMode.OFF) cs.primary else cs.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(22.dp))

            // Bottom Floating Pill Dock (Speed · Sleep Timer · Queue · EQ · Open externally)
            val dockGlass = glassOn()
            val dockBase = arcSheetContainerColor(cs, dark)
            val dockColor = if (dockGlass) {
                dockBase.copy(alpha = computePopupGlassContainerAlpha(Prefs.glassStrength, Prefs.glassFade, blurActive = false))
            } else {
                dockBase.copy(alpha = if (dark) 0.90f else 0.94f)
            }
            val dockBorder = if (dark) {
                Color.White.copy(alpha = if (dockGlass) 0.16f else 0.10f)
            } else {
                cs.outlineVariant.copy(alpha = 0.55f)
            }
            Surface(
                shape = RoundedCornerShape(32.dp),
                color = dockColor,
                contentColor = cs.onSurface,
                border = BorderStroke(1.dp, dockBorder),
                shadowElevation = 4.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 4.dp),
                ) {
                    AudioDockItem(
                        label = "Speed".t,
                        topText = PlayerUtils.formatSpeedLabel(state.speed),
                        icon = null,
                        active = kotlin.math.abs(state.speed - 1f) > 0.02f || kotlin.math.abs(state.pitch - 1f) > 0.02f,
                        accent = cs.primary,
                        onClick = { showSpeedSheet = true },
                        testTag = "audio_speed_button",
                    )
                    AudioDockItem(
                        label = if (state.sleepTimerRemainingSec > 0) {
                            PlayerUtils.formatTimeMs(state.sleepTimerRemainingSec * 1000L)
                        } else "Sleep Timer".t,
                        icon = PlayerIcons.Timer,
                        active = state.sleepTimerRemainingSec > 0 || state.sleepAtEndOfTrack,
                        accent = cs.primary,
                        onClick = { showSleepSheet = true },
                        testTag = "audio_sleep_button",
                    )
                    AudioDockItem(
                        label = "Queue".t,
                        icon = PlayerIcons.QueueMusic,
                        active = false,
                        accent = cs.primary,
                        onClick = { showQueueSheet = true },
                        testTag = "audio_queue_button",
                    )
                    AudioDockItem(
                        label = "EQ".t,
                        icon = PlayerIcons.Equalizer,
                        active = state.eqEnabled,
                        accent = cs.primary,
                        onClick = { showEqSheet = true },
                        testTag = "audio_eq_button",
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }

    if (showSpeedSheet) {
        AudioSpeedPitchSheet(
            speed = state.speed,
            pitch = state.pitch,
            onChange = { s, p -> ArkAudioHub.setSpeedAndPitch(ctx, s, p) },
            onDismiss = { showSpeedSheet = false },
        )
    }
    if (showSleepSheet) {
        AudioSleepTimerSheet(
            remainingSec = state.sleepTimerRemainingSec,
            endOfTrack = state.sleepAtEndOfTrack,
            onSelectMinutes = { ArkAudioHub.setSleepTimerMinutes(it) },
            onSelectEndOfTrack = { ArkAudioHub.setSleepEndOfTrack(it) },
            onDismiss = { showSleepSheet = false },
        )
    }
    if (showQueueSheet) {
        AudioQueueSheet(
            state = state,
            onSelectIndex = { ArkAudioHub.jumpToQueueIndex(it) },
            onRemoveIndex = { ArkAudioHub.removeFromQueue(it) },
            onMoveItem = { from, to -> ArkAudioHub.moveQueueItem(from, to) },
            onAddLocalAudio = { addLocalAudioPicker.launch(arrayOf("audio/*")) },
            onDismiss = { showQueueSheet = false },
        )
    }
    if (showEqSheet) {
        AudioEqualizerSheet(
            state = state,
            onToggleEnabled = { ArkAudioHub.setEqEnabled(ctx, it) },
            onSelectPreset = { ArkAudioHub.applyEqPreset(ctx, it) },
            onBandChange = { idx, lvl -> ArkAudioHub.setEqBandLevel(ctx, idx, lvl) },
            onBassBoostChange = { ArkAudioHub.setBassBoost(ctx, it) },
            onDismiss = { showEqSheet = false },
        )
    }
    if (confirmDelete && currentItem != null) {
        val target = currentItem
        DeleteMediaConfirmDialog(
            fileName = target.name,
            kind = MediaViewerKind.AUDIO,
            onDismiss = { confirmDelete = false },
            onConfirm = {
                confirmDelete = false
                val isDl = LocalMediaActions.isDownloadItem(target)
                deleteScope.launch {
                    val deleted = LocalMediaActions.deleteItem(ctx, target)
                    if (deleted) {
                        val empty = ArkAudioHub.removeUriFromQueue(target.uri)
                        dev.vis.ark.browser.Browser.host?.snack("File deleted".t)
                        if (empty) onCollapse()
                    } else {
                        dev.vis.ark.browser.Browser.host?.snack(LocalMediaActions.deleteFailureMessage(isDl).t)
                    }
                }
            },
        )
    }
}

@Composable
private fun AudioDockItem(
    label: String,
    icon: ImageVector?,
    active: Boolean,
    accent: Color,
    onClick: () -> Unit,
    testTag: String,
    topText: String? = null,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .heightIn(min = 48.dp)
            .testTag(testTag),
    ) {
        if (topText != null) {
            Text(
                text = topText,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = if (active) accent else cs.onSurface,
            )
        } else if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (active) accent else cs.onSurface.copy(alpha = 0.90f),
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (active) accent else cs.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/** Floating mini audio bar displayed when audio is minimized/playing in the background. */
@Composable
fun MiniAudioPlayerBar(
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by ArkAudioHub.state.collectAsStateWithLifecycle()
    val item = state.currentItem ?: return
    if (!state.isActive) return
    val cs = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val progress = if (state.durationMs > 0L) (state.positionMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f) else 0f

    val offsetX = remember { Animatable(0f) }
    val offsetY = remember { Animatable(0f) }
    var isDismissing by remember { mutableStateOf(false) }

    val horizontalThresholdPx = with(density) { 64.dp.toPx() }
    val dismissThresholdPx = with(density) { 56.dp.toPx() }
    val maxHorizontalDragPx = with(density) { 120.dp.toPx() }
    val dismissTargetPx = with(density) { 180.dp.toPx() }

    val closeActionLabel = "Close player".t
    val currentOnNext by rememberUpdatedState { ArkAudioHub.next() }
    val currentOnPrev by rememberUpdatedState { ArkAudioHub.previous() }
    val currentOnClose by rememberUpdatedState { ArkAudioHub.stopAndClear() }

    val dark = isAppDark()
    val glass = glassOn()
    val miniBase = if (dark && Prefs.oled) Color(0xF20D0C0B) else arcSheetContainerColor(cs, dark)
    val miniColor = if (glass) {
        miniBase.copy(alpha = computePopupGlassContainerAlpha(Prefs.glassStrength, Prefs.glassFade, blurActive = false))
    } else {
        if (dark && Prefs.oled) miniBase else cs.surfaceContainerHighest
    }
    val miniBorder = if (dark) {
        BorderStroke(1.dp, Color.White.copy(alpha = if (glass) 0.16f else 0.08f))
    } else {
        BorderStroke(1.dp, cs.outlineVariant.copy(alpha = if (glass) 0.45f else 0.35f))
    }

    Surface(
        onClick = { if (!isDismissing) onExpand() },
        shape = RoundedCornerShape(24.dp),
        color = miniColor,
        contentColor = cs.onSurface,
        border = miniBorder,
        shadowElevation = if (glass) 4.dp else 8.dp,
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                translationX = offsetX.value
                translationY = offsetY.value
                val downFraction = (offsetY.value / dismissTargetPx).coerceIn(0f, 1f)
                val sideFraction = (abs(offsetX.value) / maxHorizontalDragPx).coerceIn(0f, 1f)
                alpha = (1f - downFraction * 0.75f) * (1f - sideFraction * 0.22f)
            }
            .semantics {
                customActions = listOf(
                    CustomAccessibilityAction(closeActionLabel) {
                        currentOnClose()
                        true
                    },
                )
            }
            .pointerInput(Unit) {
                var axis = 0 // 0 = undecided, 1 = horizontal, 2 = vertical
                var rawX = 0f
                var rawY = 0f
                var crossedHaptic = false
                detectDragGestures(
                    onDragStart = {
                        axis = 0
                        rawX = 0f
                        rawY = 0f
                        crossedHaptic = false
                    },
                    onDragCancel = {
                        axis = 0
                        scope.launch {
                            launch { offsetX.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 500f)) }
                            launch { offsetY.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 500f)) }
                        }
                    },
                    onDragEnd = {
                        val finalAxis = axis
                        val x = offsetX.value
                        val y = offsetY.value
                        axis = 0
                        when {
                            finalAxis == 2 && y >= dismissThresholdPx && !isDismissing -> {
                                isDismissing = true
                                scope.launch {
                                    offsetY.animateTo(dismissTargetPx, tween(durationMillis = 180))
                                    currentOnClose()
                                    offsetX.snapTo(0f)
                                    offsetY.snapTo(0f)
                                    isDismissing = false
                                }
                            }
                            finalAxis == 1 && x <= -horizontalThresholdPx -> {
                                currentOnNext()
                                scope.launch {
                                    offsetX.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 500f))
                                }
                            }
                            finalAxis == 1 && x >= horizontalThresholdPx -> {
                                currentOnPrev()
                                scope.launch {
                                    offsetX.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 500f))
                                }
                            }
                            else -> {
                                scope.launch {
                                    launch { offsetX.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 500f)) }
                                    launch { offsetY.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 500f)) }
                                }
                            }
                        }
                    },
                    onDrag = { change, dragAmount ->
                        if (isDismissing) return@detectDragGestures
                        rawX += dragAmount.x
                        rawY += dragAmount.y
                        if (axis == 0) {
                            axis = if (abs(rawX) >= abs(rawY)) 1 else 2
                        }
                        change.consume()
                        if (axis == 1) {
                            val clamped = rawX.coerceIn(-maxHorizontalDragPx, maxHorizontalDragPx)
                            val crossedNow = abs(clamped) >= horizontalThresholdPx
                            if (crossedNow && !crossedHaptic) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            crossedHaptic = crossedNow
                            scope.launch { offsetX.snapTo(clamped) }
                        } else if (axis == 2) {
                            val clamped = rawY.coerceIn(0f, dismissTargetPx)
                            val crossedNow = clamped >= dismissThresholdPx
                            if (crossedNow && !crossedHaptic) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            crossedHaptic = crossedNow
                            scope.launch { offsetY.snapTo(clamped) }
                        }
                    },
                )
            }
            .testTag("mini_audio_player_bar"),
    ) {
        Column {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .width(28.dp)
                        .height(3.dp)
                        .clip(CircleShape)
                        .background(cs.onSurfaceVariant.copy(alpha = 0.28f)),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 6.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(cs.primaryContainer),
                ) {
                    val bmp = state.artwork
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(PlayerIcons.MusicNote, contentDescription = null, tint = cs.onPrimaryContainer)
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = state.extractedTitle.ifBlank { item.name.substringBeforeLast('.') },
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = state.extractedArtist.ifBlank { "${PlayerUtils.formatTimeMs(state.positionMs)} / ${PlayerUtils.formatTimeMs(state.durationMs)}" },
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = { ArkAudioHub.previous() },
                    modifier = Modifier.testTag("mini_audio_prev_button"),
                ) {
                    MIcon(Sym.SkipPrevious, "Previous".t, Modifier.size(22.dp))
                }
                IconButton(
                    onClick = { ArkAudioHub.togglePlayPause() },
                    modifier = Modifier.testTag("mini_audio_play_pause_button"),
                ) {
                    MIcon(
                        if (state.isPlaying) Sym.Pause else Sym.PlayArrow,
                        if (state.isPlaying) "Pause".t else "Play".t,
                        Modifier.size(24.dp),
                        tint = cs.primary,
                    )
                }
                IconButton(
                    onClick = { ArkAudioHub.next() },
                    modifier = Modifier.testTag("mini_audio_next_button"),
                ) {
                    MIcon(Sym.SkipNext, "Next".t, Modifier.size(22.dp))
                }
            }
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(3.dp),
                color = cs.primary,
                trackColor = cs.primary.copy(alpha = 0.16f),
            )
        }
    }
}
