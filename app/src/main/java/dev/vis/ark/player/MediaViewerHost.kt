@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.player

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.vis.ark.t
import dev.vis.ark.ui.FullScreen
import dev.vis.ark.ui.MIcon
import dev.vis.ark.ui.Sym
import dev.vis.ark.ui.segmentShape

/** Root-level overlay host rendering Video Player, Audio Player, or Image Viewer when open. */
@Composable
fun ArkMediaViewerHost(
    inPip: Boolean,
) {
    val req = ArkMediaViewer.current
    AnimatedVisibility(
        visible = req != null,
        enter = fadeIn() + slideInVertically { it / 12 },
        exit = fadeOut() + slideOutVertically { it / 10 },
    ) {
        req?.let { active ->
            when (active.kind) {
                MediaViewerKind.VIDEO -> VideoPlayerScreen(
                    request = active,
                    inPip = inPip,
                    onClose = { ArkMediaViewer.close() },
                )
                MediaViewerKind.AUDIO -> AudioPlayerScreen(
                    request = active,
                    onCollapse = { ArkMediaViewer.close() },
                )
                MediaViewerKind.IMAGE -> ImageViewerScreen(
                    request = active,
                    onClose = { ArkMediaViewer.close() },
                )
            }
        }
    }
}

/** Zero-permission full screen letting users pick local videos, audio tracks (multi-select), or photos. */
@Composable
fun OpenLocalMediaScreen(
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val audioState by ArkAudioHub.state.collectAsStateWithLifecycle()

    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            ArkMediaViewer.openLocalUris(ctx, uris, MediaViewerKind.VIDEO)
        }
    }
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            ArkMediaViewer.openLocalUris(ctx, uris, MediaViewerKind.AUDIO)
        }
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) {
            ArkMediaViewer.openLocalUris(ctx, uris, MediaViewerKind.IMAGE)
        }
    }

    FullScreen(
        title = "Local media".t,
        onBack = onBack,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp),
        ) {
            Text(
                "Play videos, audio, or photos directly from your device without extra permissions.".t,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))

            LocalMediaChoiceRow(
                title = "Open video".t,
                subtitle = "MP4, MKV, WebM, MOV & more — gestures, subtitles, PiP".t,
                icon = PlayerIcons.Movie,
                iconShape = MaterialShapes.Cookie9Sided.toShape(),
                badgeColor = cs.primaryContainer,
                badgeTint = cs.onPrimaryContainer,
                cardShape = segmentShape(0, 3),
                testTag = "open_local_video_button",
                onClick = { videoPicker.launch(arrayOf("video/*")) },
            )
            Spacer(Modifier.height(2.dp))
            LocalMediaChoiceRow(
                title = "Open audio / playlist".t,
                subtitle = "MP3, M4A, FLAC, WAV, OPUS — EQ, sleep timer, queue".t,
                icon = PlayerIcons.MusicNote,
                iconShape = MaterialShapes.Clover4Leaf.toShape(),
                badgeColor = cs.secondaryContainer,
                badgeTint = cs.onSecondaryContainer,
                cardShape = segmentShape(1, 3),
                testTag = "open_local_audio_button",
                onClick = { audioPicker.launch(arrayOf("audio/*")) },
            )
            Spacer(Modifier.height(2.dp))
            LocalMediaChoiceRow(
                title = "Open photos".t,
                subtitle = "Zoom, pan, rotate, swipe gallery & EXIF inspector".t,
                icon = null,
                symIcon = Sym.Image,
                iconShape = MaterialShapes.Sunny.toShape(),
                badgeColor = cs.tertiaryContainer,
                badgeTint = cs.onTertiaryContainer,
                cardShape = segmentShape(2, 3),
                testTag = "open_local_images_button",
                onClick = {
                    imagePicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                    )
                },
            )

            val activeAudio = audioState.currentItem
            if (audioState.isActive && activeAudio != null) {
                Spacer(Modifier.height(20.dp))
                Text(
                    "Now playing".t,
                    style = MaterialTheme.typography.labelLarge,
                    color = cs.primary,
                    modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
                )
                LocalMediaChoiceRow(
                    title = audioState.extractedTitle.ifBlank { activeAudio.name },
                    subtitle = if (audioState.isPlaying) "Tap to open player".t else "Paused — tap to resume".t,
                    icon = PlayerIcons.MusicNote,
                    iconShape = MaterialShapes.Cookie12Sided.toShape(),
                    badgeColor = cs.primaryContainer,
                    badgeTint = cs.onPrimaryContainer,
                    cardShape = segmentShape(0, 1),
                    testTag = "local_media_now_playing_card",
                    onClick = {
                        ArkMediaViewer.open(
                            MediaViewerRequest(
                                kind = MediaViewerKind.AUDIO,
                                items = audioState.queue.ifEmpty { listOf(activeAudio) },
                                startIndex = audioState.currentIndex,
                                autoPlay = false,
                            ),
                        )
                    },
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun LocalMediaChoiceRow(
    title: String,
    subtitle: String,
    icon: ImageVector?,
    symIcon: String? = null,
    iconShape: Shape,
    badgeColor: Color,
    badgeTint: Color,
    cardShape: Shape,
    testTag: String,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = cardShape,
        color = cs.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().heightIn(min = 74.dp).testTag(testTag),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .clip(iconShape)
                    .background(badgeColor),
            ) {
                if (icon != null) {
                    Icon(icon, contentDescription = null, tint = badgeTint, modifier = Modifier.size(22.dp))
                } else if (symIcon != null) {
                    MIcon(symIcon, null, Modifier.size(22.dp), tint = badgeTint)
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(8.dp))
            MIcon(Sym.ArrowForward, null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
        }
    }
}
