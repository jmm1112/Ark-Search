package dev.vis.ark.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.TabErrorState
import dev.vis.ark.data.Prefs
import dev.vis.ark.t

/**
 * Live-themed error and retry page rendered directly in Compose over GeckoView so theme
 * changes (Light, Dark, System, OLED, accent, palette style, private theme) reflect
 * immediately without reloading the page.
 *
 * Bypassable bad-certificate errors (`ERROR_SECURITY_BAD_CERT`) stay on Gecko's own error
 * document so `document.addCertException(true)` remains available.
 */
@Composable
internal fun ErrorPageOverlay(
    state: TabErrorState,
    privateTab: Boolean,
    bottomPaddingDp: androidx.compose.ui.unit.Dp,
    onEditAddress: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val baseScheme = MaterialTheme.colorScheme
    val scheme = if (privateTab) resolvePrivateScheme(baseScheme, Prefs.privateTheme) else baseScheme
    val blockClicks = remember { MutableInteractionSource() }

    Surface(
        color = scheme.background,
        contentColor = scheme.onBackground,
        modifier = modifier
            .fillMaxSize()
            .clickable(interactionSource = blockClicks, indication = null, onClick = {})
            .glassSource()
            .testTag("error_page_overlay"),
    ) {
        if (state.isRetry) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = bottomPaddingDp + 56.dp, start = 32.dp, end = 32.dp),
            ) {
                Text(
                    text = "Connecting to %s…".t(Browser.errorHostLabel(state.uri)),
                    style = MaterialTheme.typography.bodyLarge,
                    color = scheme.onSurfaceVariant,
                )
            }
            return@Surface
        }

        val copy = remember(state.uri, state.code, state.category, Prefs.doh, Prefs.dohCustom, Prefs.language) {
            Browser.resolveErrorPageCopy(state.uri, state.code, state.category)
        }
        val errorLabel = "error %s".t(state.code)

        BoxWithConstraints(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(top = 24.dp, bottom = bottomPaddingDp + 56.dp),
        ) {
            val sidePad = if (maxWidth < 380.dp) 24.dp else 32.dp
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp)
                    .padding(horizontal = sidePad),
                horizontalAlignment = Alignment.Start,
            ) {
                ErrorSadFaceBlob(
                    containerColor = scheme.primaryContainer,
                    contentColor = scheme.onPrimaryContainer,
                    modifier = Modifier.size(96.dp),
                )
                Spacer(Modifier.height(28.dp))
                Text(
                    text = copy.title,
                    style = MaterialTheme.typography.headlineLarge.copy(
                        fontSize = 34.sp,
                        lineHeight = 37.4.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-0.5).sp,
                    ),
                    color = scheme.onBackground,
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    text = copy.desc,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontSize = 17.sp,
                        lineHeight = 25.5.sp,
                    ),
                    color = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(18.dp))
                Text(
                    text = "${state.uri} · $errorLabel",
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        fontFamily = FontFamily.Monospace,
                    ),
                    color = scheme.onSurfaceVariant.copy(alpha = 0.8f),
                )
                Spacer(Modifier.height(28.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Button(
                        onClick = onEditAddress,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = scheme.primaryContainer,
                            contentColor = scheme.onPrimaryContainer,
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("error_page_edit_button"),
                    ) {
                        FitText(
                            text = "Edit address".t,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            min = 9.sp,
                        )
                    }
                    Button(
                        onClick = onRetry,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = scheme.primary,
                            contentColor = scheme.onPrimary,
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("error_page_retry_button"),
                    ) {
                        FitText(
                            text = "Try again".t,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            min = 9.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ErrorSadFaceBlob(
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        // Soft organic blob approximating border-radius: 42% 58% 63% 37% / 40% 45% 55% 60%.
        val blob = Path().apply {
            moveTo(w * 0.44f, 0f)
            cubicTo(w * 0.78f, 0f, w, h * 0.16f, w, h * 0.45f)
            cubicTo(w, h * 0.76f, w * 0.80f, h, w * 0.56f, h)
            cubicTo(w * 0.24f, h, 0f, h * 0.82f, 0f, h * 0.55f)
            cubicTo(0f, h * 0.24f, w * 0.16f, 0f, w * 0.44f, 0f)
            close()
        }
        drawPath(blob, color = containerColor)

        val faceSize = minOf(w, h) * (54f / 96f)
        val ox = (w - faceSize) / 2f
        val oy = (h - faceSize) / 2f
        val unit = faceSize / 96f
        val faceColor = contentColor.copy(alpha = 0.88f)

        drawLine(
            color = faceColor,
            start = Offset(ox + 35f * unit, oy + 25f * unit),
            end = Offset(ox + 35f * unit, oy + 42f * unit),
            strokeWidth = 10f * unit,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = faceColor,
            start = Offset(ox + 61f * unit, oy + 25f * unit),
            end = Offset(ox + 61f * unit, oy + 42f * unit),
            strokeWidth = 10f * unit,
            cap = StrokeCap.Round,
        )
        val mouth = Path().apply {
            moveTo(ox + 27f * unit, oy + 66f * unit)
            quadraticTo(
                ox + 48f * unit, oy + 51f * unit,
                ox + 69f * unit, oy + 66f * unit,
            )
        }
        drawPath(
            path = mouth,
            color = faceColor,
            style = Stroke(width = 8f * unit, cap = StrokeCap.Round),
        )
    }
}
