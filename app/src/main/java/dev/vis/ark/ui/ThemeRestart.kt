@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.vis.ark.data.Prefs
import dev.vis.ark.t

/**
 * Tracks whether the selected theme colour / mode differs from the active launcher alias and
 * cold-start splash state, deferring the component swap until the user chooses to restart.
 */
object ThemeRestartController {
    @Volatile
    private var baselineAlias: String? = null
    @Volatile
    private var lastDesiredAlias: String? = null

    var restartRequired by mutableStateOf(false)
        private set

    var promptDismissed by mutableStateOf(false)
        private set

    val showFloatingPrompt: Boolean
        get() = restartRequired && !promptDismissed

    val showSettingsReminder: Boolean
        get() = restartRequired && promptDismissed

    fun ensureBaseline(provider: () -> String): String {
        baselineAlias?.let { return it }
        val resolved = provider()
        baselineAlias = resolved
        return resolved
    }

    fun evaluate(desiredAlias: String) {
        val base = baselineAlias ?: desiredAlias.also { baselineAlias = it }
        val isFirst = lastDesiredAlias == null
        val changed = !isFirst && lastDesiredAlias != desiredAlias
        lastDesiredAlias = desiredAlias
        if (desiredAlias == base) {
            restartRequired = false
            promptDismissed = false
            return
        }
        restartRequired = true
        if (isFirst) {
            // Arrived at cold start with an un-applied colour from a previous "Later" choice.
            promptDismissed = true
        } else if (changed) {
            promptDismissed = false
        }
    }

    fun dismissPrompt() {
        if (restartRequired) promptDismissed = true
    }

    internal fun resetForTest(baseline: String? = null) {
        baselineAlias = baseline
        lastDesiredAlias = null
        restartRequired = false
        promptDismissed = false
    }
}

/**
 * Pure restart policy helpers for intentional theme restarts vs normal Fire-mode closing.
 */
internal object RestartPolicy {
    fun shouldBurnOnLaunch(forget: Boolean, hasSavedState: Boolean, isThemeRestart: Boolean): Boolean =
        forget && !hasSavedState && !isThemeRestart

    fun shouldBurnOnDestroy(
        isFinishing: Boolean,
        isChangingConfig: Boolean,
        forget: Boolean,
        isThemeRestarting: Boolean,
    ): Boolean = isFinishing && !isChangingConfig && forget && !isThemeRestarting
}

/** Floating bottom banner shown after changing a theme colour, offering Restart or Later. */
@Composable
fun ThemeRestartPromptCard(
    onLater: () -> Unit,
    onRestart: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val glass = LocalGlass.current != null
    val cardShape = RoundedCornerShape(rd(28.dp))
    val cardBg = cs.surfaceContainerHigh
    Surface(
        shape = cardShape,
        color = if (glass) Color.Transparent else cardBg,
        contentColor = cs.onSurface,
        tonalElevation = if (glass) 0.dp else 6.dp,
        shadowElevation = if (glass) 0.dp else 10.dp,
        border = if (glass) glassPopupBorder(alpha = 0.44f, dark = isAppDark()) else BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
        modifier = modifier
            .widthIn(max = 520.dp)
            .fillMaxWidth()
            .then(
                if (glass) {
                    Modifier.glass(
                        color = cardBg,
                        shape = cardShape,
                        fade = if (Prefs.glassFade) ({ GLASS_FADE_DP }) else null,
                        clipFade = true,
                    )
                } else {
                    Modifier
                },
            )
            .testTag("theme_restart_prompt_card"),
    ) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
            val (dialogBadgeBg, dialogBadgeFg) = primaryBadgeColors(cs)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(MaterialShapes.Cookie9Sided.toShape())
                        .background(dialogBadgeBg),
                    contentAlignment = Alignment.Center,
                ) {
                    MIcon(Sym.Palette, null, Modifier.size(22.dp), tint = dialogBadgeFg)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Restart required".t,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = cs.onSurface,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "Restart Ark to apply the new theme to the app icon and launch screen.".t,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onLater,
                    modifier = Modifier.testTag("theme_restart_later_button"),
                ) {
                    Text("Later".t)
                }
                Button(
                    onClick = onRestart,
                    modifier = Modifier.testTag("theme_restart_button"),
                ) {
                    MIcon(Sym.Refresh, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Restart".t)
                }
            }
        }
    }
}

/** Inline Settings reminder shown once the user defers a pending theme restart with Later. */
@Composable
fun ThemeRestartReminderCard(
    onRestart: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val hi = updateHighlightColors(cs)
    Surface(
        shape = RoundedCornerShape(rd(28.dp)),
        color = hi.cardBg,
        contentColor = hi.cardFg,
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_theme_restart_card"),
    ) {
        Row(
            Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(44.dp)
                    .clip(MaterialShapes.Cookie9Sided.toShape())
                    .background(hi.badgeBg),
                contentAlignment = Alignment.Center,
            ) {
                MIcon(Sym.Palette, null, Modifier.size(22.dp), tint = hi.badgeFg)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Restart required".t,
                    style = MaterialTheme.typography.titleMedium,
                    color = hi.cardFg,
                )
                Text(
                    "Restart Ark to apply the new theme to the app icon and launch screen.".t,
                    style = MaterialTheme.typography.bodySmall,
                    color = hi.cardFg.copy(alpha = 0.85f),
                )
            }
            Spacer(Modifier.width(10.dp))
            Button(
                onClick = onRestart,
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                    containerColor = hi.badgeBg,
                    contentColor = hi.badgeFg,
                ),
                modifier = Modifier.testTag("settings_theme_restart_button"),
            ) {
                Text("Restart".t)
            }
        }
    }
}
