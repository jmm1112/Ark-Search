@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.vis.ark.Lang
import dev.vis.ark.MainActivity
import dev.vis.ark.data.Prefs
import dev.vis.ark.t

/**
 * Full-screen Language settings page, matching Ark's other full-screen pickers.
 * Switches the UI language live on selection while keeping System default highlighted at top.
 */
@Composable
fun LanguageScreen(
    activity: MainActivity,
    onBack: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val sysLocale = LocalConfiguration.current.locales[0]
    val resolvedSystemLabel = remember(sysLocale) {
        val resolvedCode = Lang.resolveCode(
            selectedPref = "",
            systemLanguage = sysLocale.language,
            systemScript = sysLocale.script,
            systemCountry = sysLocale.country,
        )
        Lang.NAMES[resolvedCode] ?: "English"
    }
    val languages = remember { Lang.NAMES.entries.map { it.key to it.value } }
    val selectedCode = Prefs.language

    fun selectLanguage(code: String) {
        if (Prefs.language == code) return
        haptics.performHapticFeedback(HapticFeedbackType.ToggleOn)
        Prefs.language = code
        Lang.apply(activity)
    }

    FullScreen("Language".t, onBack = onBack) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 48.dp),
            modifier = Modifier.fillMaxSize().navigationBarsPadding(),
        ) {
            item(key = "lang_system") {
                val active = selectedCode.isEmpty()
                val shape = RoundedCornerShape(rd(28.dp))
                Surface(
                    shape = shape,
                    color = if (active) cs.primaryContainer else cs.surfaceContainerHighest.glassy,
                    contentColor = if (active) cs.onPrimaryContainer else cs.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .selectable(selected = active, role = Role.RadioButton) { selectLanguage("") }
                        .testTag("language_option_system"),
                ) {
                    Row(
                        Modifier.heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = active,
                            onClick = null,
                            colors = RadioButtonDefaults.colors(
                                selectedColor = cs.onPrimaryContainer,
                                unselectedColor = cs.onSurfaceVariant,
                            ),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "System".t,
                                style = MaterialTheme.typography.titleMedium,
                                color = if (active) cs.onPrimaryContainer else cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                resolvedSystemLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (active) cs.onPrimaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }

            itemsIndexed(languages, key = { _, (code, _) -> "lang_$code" }) { idx, (code, label) ->
                val active = selectedCode == code
                val shape = segmentShape(idx, languages.size)
                Surface(
                    shape = shape,
                    color = if (active) cs.primaryContainer else cs.surfaceContainerHighest.glassy,
                    contentColor = if (active) cs.onPrimaryContainer else cs.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 2.dp)
                        .clip(shape)
                        .selectable(selected = active, role = Role.RadioButton) { selectLanguage(code) }
                        .testTag("language_option_$code"),
                ) {
                    Row(
                        Modifier.heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = active,
                            onClick = null,
                            colors = RadioButtonDefaults.colors(
                                selectedColor = cs.onPrimaryContainer,
                                unselectedColor = cs.onSurfaceVariant,
                            ),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            label,
                            style = MaterialTheme.typography.titleMedium,
                            color = if (active) cs.onPrimaryContainer else cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            code.uppercase(),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (active) cs.onPrimaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
