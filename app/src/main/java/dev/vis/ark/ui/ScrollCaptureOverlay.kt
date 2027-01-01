@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.vis.ark.browser.ScrollCaptureSession
import dev.vis.ark.t
import kotlinx.coroutines.delay
import org.mozilla.geckoview.GeckoView

/**
 * Floating mobile-device-style scrolling screenshot bar shown over the live webpage.
 * Displays a growing bottom-anchored thumbnail preview, manual step-scroll, smooth auto-scroll
 * with Stop-and-Keep, Undo last slice, Crop (zoomable editor), Share, and Save.
 */
@Composable
fun ScrollCaptureOverlay(
    geckoView: GeckoView?,
    bottomInsetDp: Dp,
    onOpenEditor: (tabId: Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val active = ScrollCaptureSession.active
    val flashPulse = ScrollCaptureSession.flashPulse
    var flashAlphaTarget by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(flashPulse) {
        if (flashPulse > 0 && active) {
            flashAlphaTarget = 0.34f
            delay(75L)
            flashAlphaTarget = 0f
        }
    }
    val flashAlpha by animateFloatAsState(
        targetValue = flashAlphaTarget,
        animationSpec = tween(durationMillis = 150),
        label = "captureShutterFlash",
    )

    Box(modifier = modifier.fillMaxSize()) {
        // Subtle camera shutter flash feedback when each slice is captured.
        if (flashAlpha > 0.01f) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.White.copy(alpha = flashAlpha)),
            )
        }

        // Top subtle progress strip while auto-scrolling.
        AnimatedVisibility(
            visible = active && ScrollCaptureSession.autoScrolling,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(200)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth(),
        ) {
            LinearProgressIndicator(
                progress = { ScrollCaptureSession.progress.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(3.dp),
            )
        }

        // Bottom floating preview + control dock.
        AnimatedVisibility(
            visible = active,
            enter = fadeIn(tween(180)) + slideInVertically(spring(dampingRatio = 0.85f)) { it / 2 },
            exit = fadeOut(tween(150)) + slideOutVertically(tween(180)) { it / 2 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 12.dp, end = 12.dp, bottom = bottomInsetDp + 12.dp)
                .widthIn(max = 520.dp)
                .fillMaxWidth(),
        ) {
            ScrollCaptureDock(
                geckoView = geckoView,
                onOpenEditor = onOpenEditor,
            )
        }
    }
}

@Composable
private fun ScrollCaptureDock(
    geckoView: GeckoView?,
    onOpenEditor: (Long) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val preview: Bitmap? = ScrollCaptureSession.previewBitmap
    val sliceCount = ScrollCaptureSession.sliceCount
    val widthPx = ScrollCaptureSession.widthPx
    val estH = ScrollCaptureSession.estimatedHeightPx
    val busy = ScrollCaptureSession.busy
    val autoScrolling = ScrollCaptureSession.autoScrolling
    val saving = ScrollCaptureSession.saving
    val atBottom = ScrollCaptureSession.atBottom
    val reachedLimit = ScrollCaptureSession.reachedLimit
    val canScrollMore = ScrollCaptureSession.canScrollMore
    val usedPdf = ScrollCaptureSession.usedPdfFallback
    val progress = ScrollCaptureSession.progress
    val showScrollRow = canScrollMore || autoScrolling || sliceCount > 1

    // Thumbnail grows vertically as new slices stitch in, just like a native phone scroll shot.
    val thumbTargetH = (78 + ((sliceCount - 1).coerceAtLeast(0) * 14)).coerceAtMost(132).dp
    val thumbH by animateDpAsState(
        targetValue = thumbTargetH,
        animationSpec = spring(dampingRatio = 0.82f),
        label = "scrollThumbHeight",
    )

    val statusText = when {
        saving -> "Saving…".t
        autoScrolling -> if (widthPx > 0) "${widthPx}×${estH}" else "Capturing full page…".t
        busy -> "Capturing…".t
        usedPdf -> "${widthPx}×${estH} · PDF"
        reachedLimit -> "${widthPx}×${estH} · ${"Trimmed".t}"
        atBottom && sliceCount > 1 -> "${widthPx}×${estH} · ${"End".t}"
        widthPx > 0 -> "${widthPx}×${estH}"
        else -> "Screenshot".t
    }

    Row(
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().testTag("scroll_capture_dock"),
    ) {
        // Growing live preview thumbnail anchored to the bottom edge.
        Surface(
            shape = RoundedCornerShape(rd(14.dp)),
            color = Color(0xFF141416),
            border = BorderStroke(1.5.dp, cs.outlineVariant.copy(alpha = 0.7f)),
            shadowElevation = 10.dp,
            modifier = Modifier
                .width(58.dp)
                .height(thumbH)
                .clip(RoundedCornerShape(rd(14.dp)))
                .clickable(enabled = !saving && preview != null) {
                    ScrollCaptureSession.openInEditor(autoCrop = false, onOpenSheet = onOpenEditor)
                }
                .testTag("scroll_capture_preview"),
        ) {
            Box(Modifier.fillMaxSize()) {
                if (preview != null && !preview.isRecycled) {
                    Image(
                        bitmap = preview.asImageBitmap(),
                        contentDescription = "Screenshot preview".t,
                        contentScale = ContentScale.Crop,
                        alignment = Alignment.BottomCenter,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = cs.primary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                if (sliceCount > 1) {
                    Surface(
                        shape = CircleShape,
                        color = Color.Black.copy(alpha = 0.72f),
                        contentColor = Color.White,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 4.dp),
                    ) {
                        Text(
                            text = "${sliceCount}×",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }

        // Control capsule
        Surface(
            shape = RoundedCornerShape(rd(24.dp)),
            color = cs.surfaceContainerHigh.glassy,
            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
            shadowElevation = 10.dp,
            modifier = Modifier.weight(1f),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 6.dp, top = 2.dp, bottom = 6.dp),
            ) {
                // Status + close row (never wraps vertically).
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    FitText(
                        text = statusText,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Medium,
                            color = cs.onSurfaceVariant,
                        ),
                        min = 9.sp,
                        lines = 1,
                        modifier = Modifier.weight(1f).testTag("scroll_capture_status"),
                    )
                    IconButton(
                        onClick = { ScrollCaptureSession.dismiss(restoreScroll = true) },
                        enabled = !saving,
                        modifier = Modifier.testTag("scroll_capture_close"),
                    ) {
                        MIcon(Sym.Close, "Close".t, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
                    }
                }

                // Slim live scroll progress bar down the page.
                if (showScrollRow && !usedPdf) {
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0.02f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(end = 6.dp, bottom = 8.dp)
                            .height(3.dp)
                            .clip(CircleShape),
                    )
                }

                // Scroll controls row: manual step-down + smooth Auto / Stop-and-Keep.
                if (showScrollRow && !usedPdf && (canScrollMore || autoScrolling)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(end = 6.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FilledTonalButton(
                            onClick = { ScrollCaptureSession.stepDown(ctx, geckoView) },
                            enabled = !busy && !autoScrolling && !saving && !atBottom && !reachedLimit,
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("scroll_capture_step"),
                        ) {
                            MIcon(Sym.KeyboardArrowDown, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            FitText("Scroll".t, min = 9.sp, lines = 1)
                        }

                        if (autoScrolling) {
                            Button(
                                onClick = { ScrollCaptureSession.stopAutoScroll() },
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = cs.error,
                                    contentColor = cs.onError,
                                ),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("scroll_capture_stop"),
                            ) {
                                MIcon(Sym.Pause, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                FitText("Stop".t, min = 9.sp, lines = 1)
                            }
                        } else {
                            FilledTonalButton(
                                onClick = { ScrollCaptureSession.toggleAutoScroll(ctx, geckoView) },
                                enabled = !busy && !saving && !atBottom && !reachedLimit,
                                shape = CircleShape,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("scroll_capture_auto"),
                            ) {
                                MIcon(Sym.PlayArrow, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                FitText("Auto".t, min = 9.sp, lines = 1)
                            }
                        }
                    }
                }

                // Quick action icons row: Undo, Crop, Share, Save (all strictly >= 48dp touch target).
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = { ScrollCaptureSession.undoLastSlice(geckoView) },
                        enabled = sliceCount > 1 && !busy && !saving && !autoScrolling && !usedPdf,
                        modifier = Modifier.testTag("scroll_capture_undo"),
                    ) {
                        MIcon(Sym.Undo, "Undo".t, Modifier.size(20.dp))
                    }
                    IconButton(
                        onClick = {
                            ScrollCaptureSession.openInEditor(autoCrop = true, onOpenSheet = onOpenEditor)
                        },
                        enabled = preview != null && !saving,
                        modifier = Modifier.testTag("scroll_capture_crop"),
                    ) {
                        MIcon(Sym.AspectRatio, "Crop".t, Modifier.size(20.dp))
                    }
                    IconButton(
                        onClick = { ScrollCaptureSession.shareNow(ctx) },
                        enabled = preview != null && !saving,
                        modifier = Modifier.testTag("scroll_capture_share"),
                    ) {
                        MIcon(Sym.Share, "Share".t, Modifier.size(20.dp))
                    }
                    FilledIconButton(
                        onClick = { ScrollCaptureSession.saveNow(ctx) },
                        enabled = preview != null && !saving,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = cs.primary,
                            contentColor = cs.onPrimary,
                        ),
                        modifier = Modifier.testTag("scroll_capture_save"),
                    ) {
                        MIcon(Sym.Download, "Save".t, Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}
