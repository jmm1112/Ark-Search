@file:OptIn(ExperimentalMaterial3Api::class)

package dev.vis.ark.player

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.vis.ark.t
import dev.vis.ark.ui.MIcon
import dev.vis.ark.ui.Sym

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

/** Zero-permission sheet letting users pick local videos, audio tracks (multi-select), or photos. */
@Composable
fun OpenLocalMediaSheet(
    onPickVideos: () -> Unit,
    onPickAudio: () -> Unit,
    onPickImages: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Open local media".t, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(
                "Play videos, audio, or photos directly from your device without extra permissions.".t,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            LocalMediaChoiceRow(
                title = "Open video".t,
                subtitle = "MP4, MKV, WebM, MOV & more — gestures, subtitles, PiP".t,
                icon = PlayerIcons.Movie,
                testTag = "open_local_video_button",
                onClick = { onDismiss(); onPickVideos() },
            )
            LocalMediaChoiceRow(
                title = "Open audio / playlist".t,
                subtitle = "MP3, M4A, FLAC, WAV, OPUS — EQ, sleep timer, queue".t,
                icon = PlayerIcons.MusicNote,
                testTag = "open_local_audio_button",
                onClick = { onDismiss(); onPickAudio() },
            )
            LocalMediaChoiceRow(
                title = "Open photos".t,
                subtitle = "Zoom, pan, rotate, swipe gallery & EXIF inspector".t,
                icon = null,
                symIcon = Sym.Image,
                testTag = "open_local_images_button",
                onClick = { onDismiss(); onPickImages() },
            )
        }
    }
}

@Composable
private fun LocalMediaChoiceRow(
    title: String,
    subtitle: String,
    icon: ImageVector?,
    symIcon: String? = null,
    testTag: String,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = cs.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag(testTag),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(cs.primaryContainer),
            ) {
                if (icon != null) {
                    Icon(icon, contentDescription = null, tint = cs.onPrimaryContainer)
                } else if (symIcon != null) {
                    MIcon(symIcon, null, tint = cs.onPrimaryContainer)
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            MIcon(Sym.ArrowForward, null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
        }
    }
}
