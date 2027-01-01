package dev.vis.ark.player

import android.app.Activity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** Root-level overlay host rendering Video Player, Audio Player, or Image Viewer when open. */
@Composable
fun ArkMediaViewerHost(
    inPip: Boolean,
) {
    val req = ArkMediaViewer.current
    var lastReq by remember { mutableStateOf<MediaViewerRequest?>(null) }
    val visibleState = remember { MutableTransitionState(false) }

    if (req != null) {
        lastReq = req
    }
    LaunchedEffect(req) {
        visibleState.targetState = req != null
    }
    LaunchedEffect(visibleState.currentState, visibleState.targetState, req) {
        if (req == null && !visibleState.currentState && !visibleState.targetState) {
            lastReq = null
        }
    }

    val ctx = LocalContext.current
    val activity = ctx as? Activity
    val view = LocalView.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val lifecycleOwner = LocalLifecycleOwner.current

    fun dismissKeyboardAndFocus() {
        runCatching { focusManager.clearFocus(force = true) }
        runCatching { keyboard?.hide() }
        val act = activity ?: return
        runCatching {
            WindowCompat.getInsetsController(act.window, view).hide(WindowInsetsCompat.Type.ime())
        }
    }

    // Dismiss any lingering IME from Search, Downloads, or Local Media whenever a media viewer opens.
    LaunchedEffect(req != null, req?.kind) {
        if (req != null) {
            dismissKeyboardAndFocus()
        }
    }

    // Also keep IME hidden on unlock / return from Home while Video, Audio, or Photo viewer is active.
    DisposableEffect(lifecycleOwner, req != null) {
        if (req == null) {
            return@DisposableEffect onDispose {}
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START || event == Lifecycle.Event.ON_RESUME) {
                dismissKeyboardAndFocus()
                view.post {
                    if (ArkMediaViewer.current != null) {
                        dismissKeyboardAndFocus()
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val active = req ?: lastReq
    AnimatedVisibility(
        visibleState = visibleState,
        enter = fadeIn() + slideInVertically { it / 12 },
        exit = fadeOut() + slideOutVertically { it / 10 },
    ) {
        active?.let { current ->
            val isViewerActive = req != null
            when (current.kind) {
                MediaViewerKind.VIDEO -> VideoPlayerScreen(
                    request = current,
                    inPip = inPip,
                    onClose = { ArkMediaViewer.close() },
                    isActive = isViewerActive,
                )
                MediaViewerKind.AUDIO -> AudioPlayerScreen(
                    request = current,
                    onCollapse = { ArkMediaViewer.close() },
                    isActive = isViewerActive,
                )
                MediaViewerKind.IMAGE -> ImageViewerScreen(
                    request = current,
                    onClose = { ArkMediaViewer.close() },
                    isActive = isViewerActive,
                )
            }
        }
    }
}
