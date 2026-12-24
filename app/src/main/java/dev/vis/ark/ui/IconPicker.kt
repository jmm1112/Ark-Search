package dev.vis.ark.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import dev.vis.ark.data.Prefs
import dev.vis.ark.t

/** An app icon drawn at the system launcher's adaptive icon mask shape. */
@Composable
fun IconArt(res: Int, size: Dp, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val config = LocalConfiguration.current
    val px = with(LocalDensity.current) { size.roundToPx().coerceAtLeast(1) }
    val image = remember(res, config, px) {
        runCatching { ctx.getDrawable(res)?.toBitmap(px, px)?.asImageBitmap() }.getOrNull()
    }
    if (image != null) {
        Image(image, null, modifier.size(size))
    } else {
        Spacer(modifier.size(size))
    }
}

/** The nine app icon styles arranged three per row in Settings › Appearance › App icon. */
@Composable
internal fun IconPicker(onPick: (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val picked = Prefs.appIcon.coerceIn(0, AppIcons.STYLE_COUNT - 1)
    val accentForIcons = currentAccentForIcons()
    val dynamicForIcons = currentDynamicForIcons()
    val primaryArgb = cs.primary.toArgb()
    val themeMode = Prefs.themeMode

    LookSurface(0, 1) {
        Column(Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 14.dp)) {
            (0 until AppIcons.STYLE_COUNT).chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth()) {
                    row.forEach { i ->
                        val selected = i == picked
                        val bg by animateColorAsState(
                            if (selected) cs.primaryContainer else Color.Transparent,
                            label = "iconPickBg",
                        )
                        val iconRes = AppIcons.styleMipmapRes(
                            style = i,
                            accent = accentForIcons,
                            dynamicColor = dynamicForIcons,
                            themeMode = themeMode,
                            primaryArgb = primaryArgb,
                        )
                        Column(
                            Modifier
                                .weight(1f)
                                .padding(2.dp)
                                .clip(RoundedCornerShape(rd(22.dp)))
                                .background(bg)
                                .selectable(selected, role = Role.RadioButton) { if (!selected) onPick(i) }
                                .padding(vertical = 12.dp, horizontal = 4.dp)
                                .testTag("icon_picker_option_$i"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            IconArt(iconRes, 60.dp)
                            Spacer(Modifier.height(8.dp))
                            FitText(
                                AppIcons.styleName(i),
                                min = 8.sp,
                                style = MaterialTheme.typography.labelLarge.copy(
                                    color = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                ),
                            )
                        }
                    }
                }
            }
            Text(
                "Theme follows Ark's colours. Restart Ark to update the app icon on your home screen.".t,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp),
            )
        }
    }
}
