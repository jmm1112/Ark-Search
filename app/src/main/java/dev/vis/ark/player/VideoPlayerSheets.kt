@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package dev.vis.ark.player

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.CompositionLocalProvider
import dev.vis.ark.data.Prefs
import dev.vis.ark.ui.ArkModalBottomSheet
import dev.vis.ark.ui.FitText
import dev.vis.ark.ui.LocalInGlass
import dev.vis.ark.ui.glassOn
import dev.vis.ark.ui.glassPopupBackdrop
import dev.vis.ark.ui.rd
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.BorderStroke
import dev.vis.ark.t
import dev.vis.ark.ui.MIcon
import dev.vis.ark.ui.Sym
import dev.vis.ark.ui.arcSheetContainerColor
import dev.vis.ark.ui.arkGlassToggleButtonColors
import dev.vis.ark.ui.isAppDark
import kotlin.math.abs

@Composable
internal fun VideoSpeedSheet(
    speed: Float,
    onSpeedChange: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val presets = listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)
    ArkModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Playback speed".t, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(PlayerUtils.formatSpeedLabel(speed), style = MaterialTheme.typography.titleMedium, color = cs.primary, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(12.dp))
            Slider(
                value = speed,
                onValueChange = { onSpeedChange(((it * 20).toInt() / 20f).coerceIn(0.25f, 3f)) },
                valueRange = 0.25f..3f,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                presets.chunked(4).forEach { rowPresets ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                    ) {
                        rowPresets.forEachIndexed { i, preset ->
                            ToggleButton(
                                checked = abs(speed - preset) < 0.02f,
                                onCheckedChange = { onSpeedChange(preset) },
                                colors = arkGlassToggleButtonColors(),
                                shapes = when (i) {
                                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                    rowPresets.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                },
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            ) {
                                FitText(PlayerUtils.formatSpeedLabel(preset))
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { onSpeedChange(1.0f) }) { Text("Reset".t) }
                Spacer(Modifier.width(8.dp))
                FilledTonalButton(onClick = onDismiss) { Text("Done".t) }
            }
        }
    }
}

@Composable
internal fun VideoTracksSheet(
    title: String,
    tracks: List<TrackOption>,
    offLabel: String,
    onSelectOff: () -> Unit,
    onSelectTrack: (TrackOption) -> Unit,
    onLoadExternal: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    ArkModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(12.dp))
            val noneSelected = tracks.none { it.selected }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable {
                        onSelectOff()
                        onDismiss()
                    }
                    .padding(horizontal = 4.dp),
            ) {
                RadioButton(selected = noneSelected, onClick = null)
                Spacer(Modifier.width(10.dp))
                Text(offLabel, style = MaterialTheme.typography.bodyLarge)
            }
            tracks.forEach { track ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable {
                            onSelectTrack(track)
                            onDismiss()
                        }
                        .padding(horizontal = 4.dp),
                ) {
                    RadioButton(selected = track.selected, onClick = null)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(track.label, style = MaterialTheme.typography.bodyLarge)
                        if (track.language.isNotBlank()) {
                            Text(track.language, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        }
                    }
                }
            }
            if (onLoadExternal != null) {
                Spacer(Modifier.height(12.dp))
                FilledTonalButton(
                    onClick = {
                        onDismiss()
                        onLoadExternal()
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Icon(PlayerIcons.Subtitles, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Load subtitle file (.srt, .vtt, .ass)".t)
                }
            }
        }
    }
}

/**
 * Right-side slide-in drawer for the video player three-dot menu.
 * Surfaces any controls hidden from the overlay, quick aspect ratio selection,
 * playback/media actions, and overlay visibility customization.
 */
@Composable
internal fun VideoOptionsDrawer(
    visible: Boolean,
    item: PlayerItem,
    videoWidth: Int,
    videoHeight: Int,
    speed: Float,
    scaleMode: VideoScaleMode,
    loopEnabled: Boolean,
    isMuted: Boolean,
    isLandscape: Boolean,
    subtitlesActive: Boolean,
    backgroundAudio: Boolean,
    isFavorite: Boolean = false,
    visibleControls: Set<VideoPlayerControl>,
    prevNextAsSkip: Boolean,
    onScaleModeChange: (VideoScaleMode) -> Unit,
    onBackgroundAudioChange: (Boolean) -> Unit,
    onToggleFavorite: () -> Unit = {},
    onToggleControlVisible: (VideoPlayerControl, Boolean) -> Unit,
    onPrevNextAsSkipChange: (Boolean) -> Unit,
    onResetLayout: () -> Unit,
    onOpenSpeed: () -> Unit,
    onOpenAudioTracks: () -> Unit,
    onOpenSubtitles: () -> Unit,
    onToggleLoop: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleRotate: () -> Unit,
    onEnterPip: () -> Unit,
    onLockScreen: () -> Unit,
    onOpenLocalVideo: () -> Unit,
    onShare: () -> Unit,
    onOpenExternally: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val dark = isAppDark()
    if (visible) {
        BackHandler { onDismiss() }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(160)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = if (dark) 0.50f else 0.32f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
        }

        AnimatedVisibility(
            visible = visible,
            enter = slideInHorizontally(tween(240)) { it } + fadeIn(tween(180)),
            exit = slideOutHorizontally(tween(200)) { it } + fadeOut(tween(150)),
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            val drawerShape = RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp)
            val drawerGlass = glassOn()
            val drawerBaseColor = if (dark && Prefs.oled) Color(0xF20D0C0B) else arcSheetContainerColor(cs, dark)
            val drawerBorderTint = if (dark) {
                Color.White.copy(alpha = if (drawerGlass) 0.16f else 0.10f)
            } else {
                cs.outlineVariant.copy(alpha = if (drawerGlass) 0.45f else 0.55f)
            }
            val configuration = LocalConfiguration.current
            val isWideScreen = isLandscape || configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            Surface(
                shape = drawerShape,
                color = if (drawerGlass) Color.Transparent else drawerBaseColor,
                contentColor = cs.onSurface,
                border = BorderStroke(1.dp, drawerBorderTint),
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(if (isWideScreen) 0.50f else 0.60f)
                    .widthIn(min = if (isWideScreen) 0.dp else 280.dp)
                    .glassPopupBackdrop(
                        base = drawerBaseColor,
                        shape = drawerShape,
                        strength = Prefs.glassStrength,
                        gradientFade = Prefs.glassFade,
                        enabled = drawerGlass,
                        dark = dark,
                        blurActive = false,
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .testTag("video_options_drawer"),
            ) {
                CompositionLocalProvider(LocalInGlass provides drawerGlass) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .displayCutoutPadding()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // Header
                    Row(
                        verticalAlignment = Alignment.Top,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.weight(1f).padding(top = 6.dp)) {
                            Text(
                                text = item.name,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val metaParts = listOfNotNull(
                                item.extension.takeIf { it.isNotBlank() },
                                if (videoWidth > 0 && videoHeight > 0) "${videoWidth}×${videoHeight}" else null,
                                PlayerUtils.formatFileSize(item.size).takeIf { it.isNotBlank() },
                                if (item.isLocalPicked) "Local".t else "Downloaded".t,
                            )
                            if (metaParts.isNotEmpty()) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = metaParts.joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }
                        IconButton(
                            onClick = onToggleFavorite,
                            modifier = Modifier.testTag("video_favorite_button"),
                        ) {
                            Icon(
                                imageVector = if (isFavorite) PlayerIcons.Favorite else PlayerIcons.FavoriteBorder,
                                contentDescription = if (isFavorite) "Unlike".t else "Like".t,
                                tint = if (isFavorite) cs.primary else cs.onSurface,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("video_drawer_close_button"),
                        ) {
                            Icon(PlayerIcons.Close, contentDescription = "Close".t, tint = cs.onSurface)
                        }
                    }

                    // Hidden controls surfaced here so users always keep full functionality
                    val hiddenControls = VideoPlayerControl.entries.filter { it !in visibleControls }
                    if (hiddenControls.isNotEmpty()) {
                        DrawerSectionLabel("Hidden controls".t, cs.primary)
                        hiddenControls.forEach { ctrl ->
                            when (ctrl) {
                                VideoPlayerControl.SPEED -> DrawerActionRow(
                                    icon = PlayerIcons.Speed,
                                    label = "Playback speed".t,
                                    value = PlayerUtils.formatSpeedLabel(speed),
                                    active = abs(speed - 1f) > 0.02f,
                                    onClick = { onDismiss(); onOpenSpeed() },
                                )
                                VideoPlayerControl.SUBTITLES -> DrawerActionRow(
                                    icon = PlayerIcons.Subtitles,
                                    label = "Subtitles".t,
                                    value = if (subtitlesActive) "On".t else null,
                                    active = subtitlesActive,
                                    onClick = { onDismiss(); onOpenSubtitles() },
                                )
                                VideoPlayerControl.AUDIO_TRACK -> DrawerActionRow(
                                    icon = PlayerIcons.AudioTrack,
                                    label = "Audio tracks".t,
                                    onClick = { onDismiss(); onOpenAudioTracks() },
                                )
                                VideoPlayerControl.ASPECT_RATIO -> DrawerActionRow(
                                    icon = PlayerIcons.forScaleMode(scaleMode),
                                    label = "Aspect ratio".t,
                                    value = scaleMode.label.t,
                                    active = scaleMode != VideoScaleMode.FIT,
                                    onClick = { onScaleModeChange(PlayerUtils.nextScaleMode(scaleMode)) },
                                )
                                VideoPlayerControl.LOOP -> DrawerActionRow(
                                    icon = PlayerIcons.Repeat,
                                    label = "Loop".t,
                                    value = if (loopEnabled) "On".t else "Off".t,
                                    active = loopEnabled,
                                    onClick = onToggleLoop,
                                )
                                VideoPlayerControl.PIP -> DrawerActionRow(
                                    icon = PlayerIcons.PictureInPicture,
                                    label = "PiP".t,
                                    onClick = { onDismiss(); onEnterPip() },
                                )
                                VideoPlayerControl.ROTATE -> DrawerActionRow(
                                    icon = if (isLandscape) PlayerIcons.FullscreenExit else PlayerIcons.Fullscreen,
                                    label = if (isLandscape) "Exit".t else "Rotate".t,
                                    active = isLandscape,
                                    onClick = { onDismiss(); onToggleRotate() },
                                )
                                VideoPlayerControl.LOCK -> DrawerActionRow(
                                    icon = null,
                                    useLockSym = true,
                                    label = "Lock screen".t,
                                    onClick = { onDismiss(); onLockScreen() },
                                )
                                VideoPlayerControl.MUTE -> DrawerActionRow(
                                    icon = if (isMuted) PlayerIcons.VolumeOff else PlayerIcons.VolumeUp,
                                    label = "Mute audio".t,
                                    value = if (isMuted) "On".t else "Off".t,
                                    active = isMuted,
                                    onClick = onToggleMute,
                                )
                            }
                        }
                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = if (dark) 0.35f else 0.65f), modifier = Modifier.padding(vertical = 4.dp))
                    }

                    // Aspect Ratio direct picker
                    DrawerSectionLabel("Aspect ratio".t, cs.primary)
                    val scaleModes = VideoScaleMode.entries
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        scaleModes.chunked(3).forEach { rowModes ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                            ) {
                                rowModes.forEachIndexed { i, mode ->
                                    ToggleButton(
                                        checked = scaleMode == mode,
                                        onCheckedChange = { onScaleModeChange(mode) },
                                        colors = arkGlassToggleButtonColors(),
                                        shapes = when (i) {
                                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                            rowModes.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                        },
                                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                    ) {
                                        FitText(mode.label.t)
                                    }
                                }
                            }
                        }
                    }

                    // Quick playback switch
                    Spacer(Modifier.height(2.dp))
                    DrawerSwitchRow(
                        label = "Play audio in background".t,
                        subtitle = "Keep listening when switching apps".t,
                        checked = backgroundAudio,
                        onCheckedChange = onBackgroundAudioChange,
                    )

                    // Direct media actions
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = if (dark) 0.35f else 0.65f), modifier = Modifier.padding(vertical = 4.dp))
                    DrawerSectionLabel("Actions".t, cs.primary)
                    if (VideoPlayerControl.SPEED in visibleControls) {
                        DrawerActionRow(
                            icon = PlayerIcons.Speed,
                            label = "Playback speed".t,
                            value = PlayerUtils.formatSpeedLabel(speed),
                            active = abs(speed - 1f) > 0.02f,
                            onClick = { onDismiss(); onOpenSpeed() },
                        )
                    }
                    if (VideoPlayerControl.AUDIO_TRACK in visibleControls) {
                        DrawerActionRow(
                            icon = PlayerIcons.AudioTrack,
                            label = "Audio tracks".t,
                            onClick = { onDismiss(); onOpenAudioTracks() },
                        )
                    }
                    if (VideoPlayerControl.SUBTITLES in visibleControls) {
                        DrawerActionRow(
                            icon = PlayerIcons.Subtitles,
                            label = "Subtitles".t,
                            value = if (subtitlesActive) "On".t else null,
                            active = subtitlesActive,
                            onClick = { onDismiss(); onOpenSubtitles() },
                        )
                    }
                    DrawerActionRow(
                        icon = PlayerIcons.Movie,
                        label = "Open another local video".t,
                        onClick = { onDismiss(); onOpenLocalVideo() },
                    )
                    DrawerActionRow(
                        icon = null,
                        useShareSym = true,
                        label = "Share video".t,
                        onClick = { onDismiss(); onShare() },
                    )
                    DrawerActionRow(
                        icon = null,
                        useExternalSym = true,
                        label = "Open externally".t,
                        onClick = { onDismiss(); onOpenExternally() },
                    )

                    // Overlay customization
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = if (dark) 0.35f else 0.65f), modifier = Modifier.padding(vertical = 4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        DrawerSectionLabel("Player controls".t, cs.primary, modifier = Modifier.weight(1f))
                        if (visibleControls != VideoPlayerControl.defaultVisible || prevNextAsSkip) {
                            TextButton(
                                onClick = onResetLayout,
                                modifier = Modifier.testTag("video_reset_layout_button"),
                            ) {
                                Text("Reset".t, color = cs.primary)
                            }
                        }
                    }

                    DrawerSwitchRow(
                        label = "Use 10s skip instead of Previous / Next".t,
                        subtitle = "Replaces Previous / Next buttons in the center".t,
                        checked = prevNextAsSkip,
                        onCheckedChange = onPrevNextAsSkipChange,
                        testTag = "video_toggle_skip_prev_next",
                    )

                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "Show on player screen".t,
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                    VideoPlayerControl.entries.forEach { ctrl ->
                        val isShown = ctrl in visibleControls
                        val rowIcon = when (ctrl) {
                            VideoPlayerControl.ASPECT_RATIO -> PlayerIcons.forScaleMode(scaleMode)
                            VideoPlayerControl.MUTE -> PlayerIcons.VolumeOff
                            VideoPlayerControl.LOCK -> null
                            VideoPlayerControl.LOOP -> PlayerIcons.Repeat
                            VideoPlayerControl.ROTATE -> PlayerIcons.Fullscreen
                            VideoPlayerControl.PIP -> PlayerIcons.PictureInPicture
                            VideoPlayerControl.AUDIO_TRACK -> PlayerIcons.AudioTrack
                            VideoPlayerControl.SUBTITLES -> PlayerIcons.Subtitles
                            VideoPlayerControl.SPEED -> PlayerIcons.Speed
                        }
                        DrawerSwitchRow(
                            label = ctrl.label.t,
                            icon = rowIcon,
                            useLockSym = ctrl == VideoPlayerControl.LOCK,
                            checked = isShown,
                            onCheckedChange = { onToggleControlVisible(ctrl, it) },
                            testTag = "video_vis_${ctrl.id}",
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                }
                }
            }
        }
    }
}

@Composable
private fun DrawerSectionLabel(text: String, color: Color, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = color,
        modifier = modifier.padding(horizontal = 4.dp, vertical = 2.dp),
    )
}

@Composable
private fun DrawerActionRow(
    label: String,
    icon: ImageVector?,
    value: String? = null,
    active: Boolean = false,
    useLockSym: Boolean = false,
    useShareSym: Boolean = false,
    useExternalSym: Boolean = false,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val dark = isAppDark()
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(rd(14.dp)),
        color = if (active) cs.primary.copy(alpha = if (dark) 0.16f else 0.12f) else cs.onSurface.copy(alpha = if (dark) 0.06f else 0.05f),
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            when {
                icon != null -> Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (active) cs.primary else cs.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                useLockSym -> MIcon(Sym.Lock, null, Modifier.size(20.dp), tint = if (active) cs.primary else cs.onSurfaceVariant)
                useShareSym -> MIcon(Sym.Share, null, Modifier.size(20.dp), tint = cs.onSurfaceVariant)
                useExternalSym -> MIcon(Sym.OpenInNew, null, Modifier.size(20.dp), tint = cs.onSurfaceVariant)
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (active) cs.primary else cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (!value.isNullOrBlank()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = value,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (active) cs.primary else cs.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DrawerSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
    icon: ImageVector? = null,
    useLockSym: Boolean = false,
    testTag: String? = null,
) {
    val cs = MaterialTheme.colorScheme
    val dark = isAppDark()
    Surface(
        shape = RoundedCornerShape(rd(14.dp)),
        color = cs.onSurface.copy(alpha = if (dark) 0.05f else 0.04f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable { onCheckedChange(!checked) }
                .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (checked) cs.primary else cs.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(12.dp))
            } else if (useLockSym) {
                MIcon(
                    Sym.Lock,
                    null,
                    Modifier.size(20.dp),
                    tint = if (checked) cs.primary else cs.onSurfaceVariant,
                )
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Switch(checked = checked, onCheckedChange = null)
        }
    }
}
