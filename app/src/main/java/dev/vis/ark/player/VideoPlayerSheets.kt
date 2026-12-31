@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package dev.vis.ark.player

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import dev.vis.ark.ui.ApplyDialogWindowGlass
import dev.vis.ark.ui.ArkModalBottomSheet
import dev.vis.ark.ui.FitText
import dev.vis.ark.ui.LocalInGlass
import dev.vis.ark.ui.MIcon
import dev.vis.ark.ui.Sym
import dev.vis.ark.ui.arcSheetContainerColor
import dev.vis.ark.ui.arkDialogProperties
import dev.vis.ark.ui.arkGlassToggleButtonColors
import dev.vis.ark.ui.glassOn
import dev.vis.ark.ui.glassPopupBackdrop
import dev.vis.ark.ui.glassPopupBorder
import dev.vis.ark.ui.glassy
import dev.vis.ark.ui.isAppDark
import dev.vis.ark.ui.rd
import dev.vis.ark.ui.rememberCrossWindowBlurAvailable
import dev.vis.ark.ui.segmentShape
import kotlin.math.abs

/**
 * Shows an [ArkModalBottomSheet] in portrait or a compact floating Ark card anchored near the
 * bottom in horizontal fullscreen so controls never cover the screen or hide action buttons.
 * Respects Ark's opaque/OLED surfaces by default and Frosted/Gradient glass when enabled.
 */
@Composable
internal fun AdaptivePlayerPopup(
    onDismiss: () -> Unit,
    content: @Composable (isCompactHeight: Boolean) -> Unit,
) {
    val configuration = LocalConfiguration.current
    val isCompactHeight = configuration.screenHeightDp < 520
    if (!isCompactHeight) {
        ArkModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            content(false)
        }
        return
    }

    val cs = MaterialTheme.colorScheme
    val dark = isAppDark()
    val glass = glassOn()
    val blurActive = if (glass) rememberCrossWindowBlurAvailable() else false
    val baseColor = if (dark && Prefs.oled) Color(0xF20D0C0B) else arcSheetContainerColor(cs, dark)
    val resolvedContentColor = contentColorFor(baseColor).takeIf { it != Color.Unspecified } ?: cs.onSurface
    val cardShape = RoundedCornerShape(rd(24.dp))
    val border = glassPopupBorder(dark = dark) ?: BorderStroke(
        1.dp,
        if (dark) Color.White.copy(alpha = 0.12f) else cs.outlineVariant.copy(alpha = 0.55f),
    )

    Dialog(
        onDismissRequest = onDismiss,
        properties = arkDialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        if (glass) ApplyDialogWindowGlass(blurRadiusDp = 16f, blurBehindScreen = true)
        Box(
            contentAlignment = Alignment.BottomCenter,
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .navigationBarsPadding()
                .displayCutoutPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Surface(
                shape = cardShape,
                color = if (glass) Color.Transparent else baseColor,
                contentColor = resolvedContentColor,
                border = border,
                shadowElevation = if (glass) 0.dp else 8.dp,
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .fillMaxWidth()
                    .glassPopupBackdrop(
                        base = baseColor,
                        shape = cardShape,
                        strength = Prefs.glassStrength,
                        gradientFade = Prefs.glassFade,
                        enabled = glass,
                        dark = dark,
                        blurActive = blurActive,
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                CompositionLocalProvider(
                    LocalInGlass provides (glass && blurActive),
                    LocalContentColor provides resolvedContentColor,
                ) {
                    content(true)
                }
            }
        }
    }
}

@Composable
internal fun VideoSpeedSheet(
    speed: Float,
    onSpeedChange: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val presets = listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)
    AdaptivePlayerPopup(onDismiss = onDismiss) { isCompactHeight ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .then(if (!isCompactHeight) Modifier.navigationBarsPadding() else Modifier)
                .padding(
                    horizontal = if (isCompactHeight) 16.dp else 20.dp,
                    vertical = if (isCompactHeight) 12.dp else 0.dp,
                )
                .padding(bottom = if (isCompactHeight) 2.dp else 20.dp),
        ) {
            // Pinned Header with live speed pill, Reset, and Done so buttons are never clipped in landscape
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Playback speed".t,
                    style = if (isCompactHeight) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(8.dp))
                Surface(
                    shape = CircleShape,
                    color = cs.primary.copy(alpha = 0.16f),
                ) {
                    Text(
                        text = PlayerUtils.formatSpeedLabel(speed),
                        style = MaterialTheme.typography.labelLarge,
                        color = cs.primary,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = { onSpeedChange(1.0f) },
                    contentPadding = PaddingValues(horizontal = 10.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("video_speed_reset_button"),
                ) {
                    Text("Reset".t)
                }
                Spacer(Modifier.width(4.dp))
                FilledTonalButton(
                    onClick = onDismiss,
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("video_speed_done_button"),
                ) {
                    Text("Done".t)
                }
            }

            Spacer(Modifier.height(if (isCompactHeight) 4.dp else 8.dp))

            Slider(
                value = speed,
                onValueChange = { onSpeedChange(PlayerUtils.snapVideoSpeed(it)) },
                valueRange = 0.25f..3f,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = if (isCompactHeight) 36.dp else 44.dp),
            )

            Spacer(Modifier.height(if (isCompactHeight) 6.dp else 10.dp))

            if (isCompactHeight) {
                // Single slim horizontal connected pill strip in horizontal fullscreen
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                ) {
                    presets.forEachIndexed { i, preset ->
                        ToggleButton(
                            checked = abs(speed - preset) < 0.02f,
                            onCheckedChange = { onSpeedChange(preset) },
                            colors = arkGlassToggleButtonColors(),
                            shapes = when (i) {
                                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                presets.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            FitText(PlayerUtils.formatSpeedLabel(preset))
                        }
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    presets.chunked(5).forEach { rowPresets ->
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
                                    contentPadding = PaddingValues(horizontal = 6.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp),
                                ) {
                                    FitText(PlayerUtils.formatSpeedLabel(preset))
                                }
                            }
                        }
                    }
                }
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
    onFindOnline: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val dark = isAppDark()
    AdaptivePlayerPopup(onDismiss = onDismiss) { isCompactHeight ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (!isCompactHeight) Modifier.navigationBarsPadding() else Modifier)
                .padding(
                    horizontal = if (isCompactHeight) 16.dp else 20.dp,
                    vertical = if (isCompactHeight) 12.dp else 0.dp,
                )
                .padding(bottom = if (isCompactHeight) 2.dp else 20.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = title,
                    style = if (isCompactHeight) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                FilledTonalButton(
                    onClick = onDismiss,
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Done".t)
                }
            }

            Spacer(Modifier.height(8.dp))

            val totalRows = 1 + tracks.size
            val noneSelected = tracks.none { it.selected }
            Column(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = if (isCompactHeight) 180.dp else 320.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                TrackSegmentedRow(
                    label = offLabel,
                    language = "",
                    selected = noneSelected,
                    shape = segmentShape(0, totalRows),
                    cs = cs,
                    dark = dark,
                    onClick = {
                        onSelectOff()
                        onDismiss()
                    },
                )
                tracks.forEachIndexed { idx, track ->
                    TrackSegmentedRow(
                        label = track.label,
                        language = track.language,
                        selected = track.selected,
                        shape = segmentShape(idx + 1, totalRows),
                        cs = cs,
                        dark = dark,
                        onClick = {
                            onSelectTrack(track)
                            onDismiss()
                        },
                    )
                }
            }

            if (onLoadExternal != null || onFindOnline != null) {
                Spacer(Modifier.height(10.dp))
                androidx.compose.foundation.layout.BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val stackVertically = onFindOnline != null && onLoadExternal != null && maxWidth < 310.dp
                    val btnPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    if (stackVertically) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    onDismiss()
                                    onFindOnline()
                                },
                                contentPadding = btnPadding,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("video_subtitle_find_online_button"),
                            ) {
                                MIcon(Sym.Search, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Find online".t, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            FilledTonalButton(
                                onClick = {
                                    onDismiss()
                                    onLoadExternal()
                                },
                                contentPadding = btnPadding,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("video_subtitle_load_file_button"),
                            ) {
                                Icon(PlayerIcons.Subtitles, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Load file".t, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    } else {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (onFindOnline != null) {
                                FilledTonalButton(
                                    onClick = {
                                        onDismiss()
                                        onFindOnline()
                                    },
                                    contentPadding = btnPadding,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("video_subtitle_find_online_button"),
                                ) {
                                    MIcon(Sym.Search, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Find online".t, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            if (onLoadExternal != null) {
                                FilledTonalButton(
                                    onClick = {
                                        onDismiss()
                                        onLoadExternal()
                                    },
                                    contentPadding = btnPadding,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("video_subtitle_load_file_button"),
                                ) {
                                    Icon(PlayerIcons.Subtitles, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = if (onFindOnline != null) "Load file".t else "Load subtitle file (.srt, .vtt, .ass)".t,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackSegmentedRow(
    label: String,
    language: String,
    selected: Boolean,
    shape: Shape,
    cs: androidx.compose.material3.ColorScheme,
    dark: Boolean,
    onClick: () -> Unit,
) {
    val bg = if (selected) {
        cs.primary.copy(alpha = if (dark) 0.22f else 0.14f)
    } else {
        cs.surfaceContainerHighest.glassy
    }
    Surface(
        onClick = onClick,
        shape = shape,
        color = bg,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) cs.primary else cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (language.isNotBlank()) {
                Spacer(Modifier.width(8.dp))
                Surface(
                    shape = CircleShape,
                    color = cs.onSurface.copy(alpha = 0.08f),
                ) {
                    Text(
                        text = language,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            if (selected) {
                Spacer(Modifier.width(8.dp))
                Icon(
                    imageVector = PlayerIcons.Check,
                    contentDescription = null,
                    tint = cs.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

private data class DrawerTileSpec(
    val label: String,
    val icon: ImageVector? = null,
    val symIcon: String? = null,
    val active: Boolean = false,
    val onClick: () -> Unit,
)

/**
 * Minimalist icon-first right-side floating menu for the video player three-dot button.
 * Matches Ark's connected squircle tile + segmented row aesthetic and adapts automatically
 * between Ark's opaque/OLED surfaces and Frosted/Gradient glass when enabled.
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
    onDelete: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val dark = isAppDark()
    var customizePage by remember(visible) { mutableStateOf(false) }

    if (visible) {
        BackHandler {
            if (customizePage) customizePage = false else onDismiss()
        }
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
                    .background(Color.Black.copy(alpha = if (dark) 0.46f else 0.28f))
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
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .statusBarsPadding()
                .navigationBarsPadding()
                .displayCutoutPadding()
                .padding(top = 10.dp, bottom = 10.dp, end = 10.dp),
        ) {
            val drawerShape = RoundedCornerShape(rd(26.dp))
            val drawerGlass = glassOn()
            val drawerBaseColor = if (dark && Prefs.oled) Color(0xF20D0C0B) else arcSheetContainerColor(cs, dark)
            val drawerBorderTint = if (dark) {
                Color.White.copy(alpha = if (drawerGlass) 0.18f else 0.11f)
            } else {
                cs.outlineVariant.copy(alpha = if (drawerGlass) 0.45f else 0.55f)
            }
            val configuration = LocalConfiguration.current
            val isWideScreen = isLandscape || configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val isCompactHeight = configuration.screenHeightDp < 520
            val gridTileHeight = if (isCompactHeight) 56.dp else 66.dp
            val utilityTileHeight = if (isCompactHeight) 50.dp else 58.dp

            Surface(
                shape = drawerShape,
                color = if (drawerGlass) Color.Transparent else drawerBaseColor,
                contentColor = cs.onSurface,
                border = BorderStroke(1.dp, drawerBorderTint),
                shadowElevation = if (drawerGlass) 0.dp else 8.dp,
                modifier = Modifier
                    .widthIn(min = 276.dp, max = if (isWideScreen) 336.dp else 328.dp)
                    .fillMaxWidth(if (isWideScreen) 0.44f else 0.84f)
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
                    AnimatedContent(
                        targetState = customizePage,
                        transitionSpec = {
                            fadeIn(tween(150)) togetherWith fadeOut(tween(120))
                        },
                        label = "drawerPage",
                    ) { isCustomize ->
                        if (!isCustomize) {
                            Column(
                                modifier = Modifier
                                    .verticalScroll(rememberScrollState())
                                    .padding(horizontal = 14.dp, vertical = if (isCompactHeight) 10.dp else 12.dp),
                                verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 6.dp else 8.dp),
                            ) {
                                // Minimal Header: 1-line title + compact metadata + Like + Close
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(start = 4.dp),
                                    ) {
                                        Text(
                                            text = item.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = cs.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        val metaParts = listOfNotNull(
                                            item.extension.takeIf { it.isNotBlank() },
                                            if (videoWidth > 0 && videoHeight > 0) PlayerUtils.formatResolutionBadge(videoWidth, videoHeight) else null,
                                            PlayerUtils.formatFileSize(item.size).takeIf { it.isNotBlank() },
                                        )
                                        if (metaParts.isNotEmpty()) {
                                            Text(
                                                text = metaParts.joinToString(" · "),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = cs.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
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
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                    IconButton(
                                        onClick = onDismiss,
                                        modifier = Modifier.testTag("video_drawer_close_button"),
                                    ) {
                                        Icon(
                                            imageVector = PlayerIcons.Close,
                                            contentDescription = "Close".t,
                                            tint = cs.onSurface,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }

                                // 4x2 Connected Squircle Icon Tile Grid (icon-first, short labels)
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    DrawerTileRow(
                                        tiles = listOf(
                                            DrawerTileSpec(
                                                label = if (abs(speed - 1f) > 0.02f) PlayerUtils.formatSpeedLabel(speed) else "Speed".t,
                                                icon = PlayerIcons.Speed,
                                                active = abs(speed - 1f) > 0.02f,
                                                onClick = { onDismiss(); onOpenSpeed() },
                                            ),
                                            DrawerTileSpec(
                                                label = "Audio".t,
                                                icon = PlayerIcons.AudioTrack,
                                                onClick = { onDismiss(); onOpenAudioTracks() },
                                            ),
                                            DrawerTileSpec(
                                                label = "Subtitles".t,
                                                icon = PlayerIcons.Subtitles,
                                                active = subtitlesActive,
                                                onClick = { onDismiss(); onOpenSubtitles() },
                                            ),
                                            DrawerTileSpec(
                                                label = scaleMode.label.t,
                                                icon = PlayerIcons.forScaleMode(scaleMode),
                                                active = scaleMode != VideoScaleMode.FIT,
                                                onClick = { onScaleModeChange(PlayerUtils.nextScaleMode(scaleMode)) },
                                            ),
                                        ),
                                        topRow = true,
                                        bottomRow = false,
                                        height = gridTileHeight,
                                    )
                                    DrawerTileRow(
                                        tiles = listOf(
                                            DrawerTileSpec(
                                                label = "Loop".t,
                                                icon = if (loopEnabled) PlayerIcons.RepeatOne else PlayerIcons.Repeat,
                                                active = loopEnabled,
                                                onClick = onToggleLoop,
                                            ),
                                            DrawerTileSpec(
                                                label = if (isMuted) "Muted".t else "Mute audio".t,
                                                icon = if (isMuted) PlayerIcons.VolumeOff else PlayerIcons.VolumeUp,
                                                active = isMuted,
                                                onClick = onToggleMute,
                                            ),
                                            DrawerTileSpec(
                                                label = "PiP".t,
                                                icon = PlayerIcons.PictureInPicture,
                                                onClick = { onDismiss(); onEnterPip() },
                                            ),
                                            DrawerTileSpec(
                                                label = "Lock".t,
                                                symIcon = Sym.Lock,
                                                onClick = { onDismiss(); onLockScreen() },
                                            ),
                                        ),
                                        topRow = false,
                                        bottomRow = true,
                                        height = gridTileHeight,
                                    )
                                }

                                // Connected 4-icon utility strip (Rotate, Open file, Share, External)
                                DrawerTileRow(
                                    tiles = listOf(
                                        DrawerTileSpec(
                                            label = if (isLandscape) "Exit".t else "Rotate".t,
                                            icon = if (isLandscape) PlayerIcons.FullscreenExit else PlayerIcons.Fullscreen,
                                            active = isLandscape,
                                            onClick = { onDismiss(); onToggleRotate() },
                                        ),
                                        DrawerTileSpec(
                                            label = "Open".t,
                                            icon = PlayerIcons.Movie,
                                            onClick = { onDismiss(); onOpenLocalVideo() },
                                        ),
                                        DrawerTileSpec(
                                            label = "Share".t,
                                            symIcon = Sym.Share,
                                            onClick = { onDismiss(); onShare() },
                                        ),
                                        DrawerTileSpec(
                                            label = "Open externally".t,
                                            symIcon = Sym.OpenInNew,
                                            onClick = { onDismiss(); onOpenExternally() },
                                        ),
                                    ),
                                    topRow = true,
                                    bottomRow = true,
                                    height = utilityTileHeight,
                                )

                                // Compact Segmented Footer (Background audio + Player controls + optional Delete)
                                val footerCount = if (onDelete != null) 3 else 2
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    DrawerSwitchRow(
                                        label = "Play audio in background".t,
                                        symIcon = Sym.Headphones,
                                        checked = backgroundAudio,
                                        onCheckedChange = onBackgroundAudioChange,
                                        shape = segmentShape(0, footerCount),
                                    )
                                    Surface(
                                        onClick = { customizePage = true },
                                        shape = segmentShape(1, footerCount),
                                        color = cs.surfaceContainerHighest.glassy,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("video_customize_controls_button"),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                        ) {
                                            MIcon(
                                                Sym.Widgets,
                                                null,
                                                Modifier.size(20.dp),
                                                tint = cs.onSurfaceVariant,
                                            )
                                            Spacer(Modifier.width(12.dp))
                                            Text(
                                                text = "Player controls".t,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = cs.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            MIcon(
                                                Sym.ArrowForward,
                                                null,
                                                Modifier.size(18.dp),
                                                tint = cs.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    if (onDelete != null) {
                                        Surface(
                                            onClick = { onDismiss(); onDelete() },
                                            shape = segmentShape(2, footerCount),
                                            color = cs.surfaceContainerHighest.glassy,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 48.dp)
                                                .testTag("video_delete_menu_item"),
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                            ) {
                                                MIcon(
                                                    Sym.Delete,
                                                    null,
                                                    Modifier.size(20.dp),
                                                    tint = cs.error,
                                                )
                                                Spacer(Modifier.width(12.dp))
                                                Text(
                                                    text = "Delete".t,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = cs.error,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            // Customize Player Controls Sub-Page
                            Column(
                                modifier = Modifier
                                    .verticalScroll(rememberScrollState())
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    IconButton(
                                        onClick = { customizePage = false },
                                        modifier = Modifier.testTag("video_customize_back_button"),
                                    ) {
                                        MIcon(Sym.ArrowBack, "Back".t, tint = cs.onSurface)
                                    }
                                    Text(
                                        text = "Player controls".t,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = cs.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (visibleControls != VideoPlayerControl.defaultVisible || prevNextAsSkip) {
                                        TextButton(
                                            onClick = onResetLayout,
                                            modifier = Modifier.testTag("video_reset_layout_button"),
                                        ) {
                                            Text("Reset".t, color = cs.primary)
                                        }
                                    }
                                    IconButton(
                                        onClick = onDismiss,
                                        modifier = Modifier.testTag("video_drawer_close_button"),
                                    ) {
                                        Icon(PlayerIcons.Close, contentDescription = "Close".t, tint = cs.onSurface, modifier = Modifier.size(20.dp))
                                    }
                                }

                                DrawerSwitchRow(
                                    label = "Use 10s skip instead of Previous / Next".t,
                                    icon = PlayerIcons.Forward10,
                                    checked = prevNextAsSkip,
                                    onCheckedChange = onPrevNextAsSkipChange,
                                    shape = RoundedCornerShape(rd(18.dp)),
                                    testTag = "video_toggle_skip_prev_next",
                                )

                                HorizontalDivider(
                                    color = cs.outlineVariant.copy(alpha = if (dark) 0.28f else 0.55f),
                                )

                                Text(
                                    text = "Show on player screen".t,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 4.dp),
                                )

                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    val entries = VideoPlayerControl.entries
                                    entries.forEachIndexed { idx, ctrl ->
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
                                            symIcon = if (ctrl == VideoPlayerControl.LOCK) Sym.Lock else null,
                                            checked = isShown,
                                            onCheckedChange = { onToggleControlVisible(ctrl, it) },
                                            shape = segmentShape(idx, entries.size),
                                            testTag = "video_vis_${ctrl.id}",
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerTileRow(
    tiles: List<DrawerTileSpec>,
    topRow: Boolean,
    bottomRow: Boolean,
    height: Dp = 66.dp,
) {
    val cs = MaterialTheme.colorScheme
    val outer = rd(18.dp)
    val inner = rd(6.dp)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        tiles.forEachIndexed { idx, tile ->
            val first = idx == 0
            val last = idx == tiles.lastIndex
            val shape = RoundedCornerShape(
                topStart = if (topRow && first) outer else inner,
                topEnd = if (topRow && last) outer else inner,
                bottomStart = if (bottomRow && first) outer else inner,
                bottomEnd = if (bottomRow && last) outer else inner,
            )
            val bg = if (tile.active) {
                cs.primaryContainer.glassy
            } else {
                cs.surfaceContainerHighest.glassy
            }
            val fg = if (tile.active) cs.onPrimaryContainer else cs.onSurface
            Surface(
                onClick = tile.onClick,
                shape = shape,
                color = bg,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .height(height),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                ) {
                    if (tile.icon != null) {
                        Icon(
                            imageVector = tile.icon,
                            contentDescription = tile.label,
                            tint = if (tile.active) cs.primary else fg,
                            modifier = Modifier.size(21.dp),
                        )
                    } else if (tile.symIcon != null) {
                        MIcon(
                            name = tile.symIcon,
                            contentDescription = tile.label,
                            modifier = Modifier.size(21.dp),
                            tint = if (tile.active) cs.primary else fg,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    FitText(
                        text = tile.label,
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = fg,
                            fontWeight = if (tile.active) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun DrawerSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    shape: Shape,
    icon: ImageVector? = null,
    symIcon: String? = null,
    testTag: String? = null,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = shape,
        color = cs.surfaceContainerHighest.glassy,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable { onCheckedChange(!checked) }
                .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
                .padding(horizontal = 14.dp, vertical = 6.dp),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (checked) cs.primary else cs.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(12.dp))
            } else if (symIcon != null) {
                MIcon(
                    symIcon,
                    null,
                    Modifier.size(20.dp),
                    tint = if (checked) cs.primary else cs.onSurfaceVariant,
                )
                Spacer(Modifier.width(12.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Switch(checked = checked, onCheckedChange = null)
        }
    }
}
