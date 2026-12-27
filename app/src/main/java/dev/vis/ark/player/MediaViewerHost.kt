package dev.vis.ark.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.Composable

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
