@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.vis.ark.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.vis.ark.browser.AgentPages
import dev.vis.ark.browser.Ai
import dev.vis.ark.browser.Browser
import dev.vis.ark.data.Prefs
import dev.vis.ark.net.Net
import dev.vis.ark.t

private data class QuickTabPrompt(val labelKey: String, val prompt: String)

private val QUICK_TAB_PROMPTS = listOf(
    QuickTabPrompt("Summarize", "Summarize the main points clearly with key evidence."),
    QuickTabPrompt("Compare", "Compare these pages. Highlight differences, trade-offs, and missing information."),
    QuickTabPrompt("Key facts", "Extract the most important facts, numbers, and dates."),
    QuickTabPrompt("Pros & cons", "List the pros, cons, and best use case for each option."),
)

internal fun askTabsConfirmLabel(question: String, selectedCount: Int): String = when {
    question.isNotBlank() -> if (selectedCount == 1) "Ask 1 tab" else "Ask $selectedCount tabs"
    selectedCount > 1 -> "Compare $selectedCount tabs"
    selectedCount == 1 -> "Summarize 1 tab"
    else -> "Ask"
}

@Composable
internal fun AgentTabPicker(
    initialQuestion: String,
    allowPrivate: Boolean = false,
    onDismiss: () -> Unit,
    onAsk: (String, List<AgentPages.Target>) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val glass = LocalGlass.current != null
    // Capture identities when the dialog opens. A redirect must never select a different document.
    val choices = remember(allowPrivate) {
        Browser.tabs
            .filter { it.private == allowPrivate && AgentPages.eligible(it.url, it.private, allowPrivate) }
            .sortedByDescending { it === Browser.current }
            .map { AgentPages.Target(it.id, it.url) }
    }
    var selected by remember(allowPrivate) {
        mutableStateOf(choices.filter { it.id == Browser.currentId && it.liveTab(allowPrivate) != null })
    }
    var question by remember { mutableStateOf(initialQuestion.take(1600)) }
    var showInfo by remember { mutableStateOf(false) }

    val ready = selected.isNotEmpty() && selected.all { it.liveTab(allowPrivate) != null }
    val readyChoices = choices.filter { it.liveTab(allowPrivate) != null }.take(AgentPages.LIMIT)
    val defaultQuestion = if (selected.size < 2) {
        "Summarize the main points of this page.".t
    } else {
        "Compare these pages. Highlight differences, trade-offs and missing information.".t
    }

    val cardShape = RoundedCornerShape(rd(28.dp))
    val cardColor = arcSheetContainerColor(cs, isAppDark())

    val blurActive = rememberCrossWindowBlurAvailable()
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        ApplyDialogWindowGlass(blurRadiusDp = 18f, blurBehindScreen = true)
        Box(
            Modifier
                .fillMaxSize()
                .background(cs.scrim.copy(alpha = 0.42f))
                .clickable(interactionSource = null, indication = null, onClick = onDismiss)
                .padding(horizontal = 16.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = cardShape,
                color = if (glass) Color.Transparent else cardColor,
                contentColor = cs.onSurface,
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = if (glass) 0.45f else 0.55f)),
                tonalElevation = if (glass) 0.dp else 6.dp,
                shadowElevation = if (glass) 0.dp else 14.dp,
                modifier = Modifier
                    .widthIn(max = 500.dp)
                    .fillMaxWidth()
                    .clickable(interactionSource = null, indication = null) {}
                    .glassPopupBackdrop(
                        base = cardColor,
                        shape = cardShape,
                        strength = Prefs.glassStrength,
                        gradientFade = Prefs.glassFade,
                        enabled = glass,
                        dark = isAppDark(),
                        blurActive = blurActive,
                    )
                    .testTag("agent_tab_picker_sheet"),
            ) {
                CompositionLocalProvider(LocalInGlass provides (glass && blurActive)) {
                    Column(
                        Modifier
                            .padding(horizontal = 20.dp, vertical = 18.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        // Header row: title, compact info toggle (replaces bulky top paragraph), and counter badge
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (allowPrivate) "Ask private tabs".t else "Ask tabs".t,
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = cs.onSurface,
                            )
                            Spacer(Modifier.width(6.dp))
                            Box(
                                Modifier
                                    .size(48.dp)
                                    .clickable(onClick = { showInfo = !showInfo })
                                    .semantics { contentDescription = "Privacy details".t }
                                    .testTag("agent_tab_info_button"),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(if (showInfo) cs.primaryContainer else Color.Transparent)
                                        .border(1.3.dp, if (showInfo) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.65f), CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        "i",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = if (showInfo) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                    )
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            Surface(
                                shape = CircleShape,
                                color = if (selected.isNotEmpty()) cs.primaryContainer else cs.surfaceContainerHighest.glassy,
                            ) {
                                Text(
                                    "${selected.size}/${AgentPages.LIMIT}",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (selected.isNotEmpty()) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }

                        AnimatedVisibility(
                            visible = showInfo,
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut(),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(rd(16.dp)),
                                color = cs.surfaceContainerHighest.glassy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        "Read-only mode sends selected tab titles, domains, and relevant text excerpts to %s.".t(Ai.provider.name),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                    )
                                    if (allowPrivate) {
                                        Text(
                                            "Private tabs stay isolated from regular tabs and are cleared when dismissed.".t,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onSurfaceVariant,
                                        )
                                    }
                                    if (Ai.provider.id == Ai.FREE) {
                                        Text(
                                            "The free service may log what it's sent and use it to improve its AI.".t,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }

                        // Quick one-tap prompt presets
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            QUICK_TAB_PROMPTS.forEach { preset ->
                                val active = question.trim() == preset.prompt
                                val bg by animateColorAsState(
                                    if (active) cs.primary else cs.surfaceContainerHighest.glassy,
                                    label = "tabPromptChip",
                                )
                                Surface(
                                    onClick = { question = if (active) "" else preset.prompt },
                                    shape = CircleShape,
                                    color = bg,
                                    border = if (active) null else BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.55f)),
                                ) {
                                    Text(
                                        preset.labelKey.t,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (active) cs.onPrimary else cs.onSurface,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    )
                                }
                            }
                        }

                        OutlinedTextField(
                            value = question,
                            onValueChange = { question = it.take(1600) },
                            label = { Text("Question".t) },
                            placeholder = { Text(defaultQuestion, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            shape = RoundedCornerShape(rd(18.dp)),
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth().testTag("agent_tab_question"),
                        )

                        if (choices.isEmpty()) {
                            Text(
                                if (allowPrivate) "Open a private web page first.".t else "Open a web page first.".t,
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurfaceVariant,
                            )
                        } else {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    "Open tabs".t,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = cs.onSurfaceVariant,
                                )
                                if (readyChoices.size > 1) {
                                    val allSelected = readyChoices.all { it in selected }
                                    TextButton(
                                        onClick = { selected = if (allSelected) emptyList() else readyChoices },
                                        modifier = Modifier.testTag("agent_tab_select_toggle"),
                                    ) {
                                        Text(if (allSelected) "Clear".t else "Select all".t)
                                    }
                                }
                            }

                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 260.dp)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                choices.forEachIndexed { idx, target ->
                                    val tab = Browser.tabs.firstOrNull { it.id == target.id && it.private == allowPrivate } ?: return@forEachIndexed
                                    val checked = target in selected
                                    val available = target.liveTab(allowPrivate) != null
                                    val enabled = checked || (available && selected.size < AgentPages.LIMIT)
                                    val host = tab.host.removePrefix("www.").ifBlank { tab.url }
                                    Surface(
                                        shape = segmentShape(idx, choices.size),
                                        color = if (checked) cs.primaryContainer.copy(alpha = if (glass) 0.82f else 1f) else cs.surfaceContainerHighest.glassy,
                                        contentColor = if (checked) cs.onPrimaryContainer else cs.onSurface,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(segmentShape(idx, choices.size))
                                            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox) { add ->
                                                selected = if (add) selected + target else selected - target
                                            },
                                    ) {
                                        Row(
                                            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Favicon(Net.faviconFor(host), host, 28.dp, container = cs.surfaceContainerLow)
                                            Spacer(Modifier.width(12.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    tab.displayTitle,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    color = when {
                                                        checked -> cs.onPrimaryContainer
                                                        enabled -> cs.onSurface
                                                        else -> cs.onSurface.copy(alpha = 0.45f)
                                                    },
                                                )
                                                Text(
                                                    if (available) host else "Still loading…".t,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = when {
                                                        checked -> cs.onPrimaryContainer.copy(alpha = 0.8f)
                                                        available -> cs.onSurfaceVariant
                                                        else -> cs.primary
                                                    },
                                                )
                                            }
                                            Checkbox(
                                                checked = checked,
                                                enabled = enabled,
                                                onCheckedChange = null,
                                                colors = CheckboxDefaults.colors(
                                                    checkedColor = cs.onPrimaryContainer,
                                                    checkmarkColor = cs.primaryContainer,
                                                    uncheckedColor = cs.onSurfaceVariant,
                                                ),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Row(
                            Modifier.fillMaxWidth().padding(top = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(onClick = onDismiss) { Text("Cancel".t) }
                            Button(
                                enabled = ready,
                                modifier = Modifier.testTag("agent_ask_selected"),
                                onClick = { onAsk(question.trim().ifBlank { defaultQuestion }, selected) },
                            ) {
                                Text(askTabsConfirmLabel(question.trim(), selected.size))
                            }
                        }
                    }
                }
            }
        }
    }
}
