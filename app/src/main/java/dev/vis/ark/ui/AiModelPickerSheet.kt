@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.vis.ark.browser.Ai
import dev.vis.ark.data.Prefs
import dev.vis.ark.data.Secrets
import dev.vis.ark.t

/**
 * Reusable pill-styled model picker sheet for regenerating a single AI answer with another model
 * without changing the user's global default in Settings.
 */
@Composable
fun AiModelPickerSheet(
    visible: Boolean,
    currentModelLabel: String,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    ArcSheet(visible = visible, onDismiss = onDismiss) {
        if (visible) {
            AiModelPickerBody(
                currentModelLabel = currentModelLabel,
                onDismiss = onDismiss,
                onSelect = onSelect,
            )
        }
    }
}

@Composable
private fun AiModelPickerBody(
    currentModelLabel: String,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var retryTick by remember { mutableStateOf(0) }

    LaunchedEffect(Ai.provider.id, Prefs.aiBaseUrl, retryTick) {
        loading = true
        error = null
        val setup = Ai.Setup(Ai.provider.id, Secrets.get(Ai.keyName()), Prefs.aiBaseUrl, Prefs.modelForProvider(Ai.provider.id))
        val res = runCatching {
            Ai.availableModels(setup, force = retryTick > 0)
        }
        res.onSuccess { list ->
            val deduped = LinkedHashMap<String, String>()
            list.forEach { raw ->
                val clean = raw.trim()
                if (clean.isNotEmpty()) deduped.putIfAbsent(clean.lowercase(), clean)
            }
            val unique = deduped.values.toList()
            models = when {
                Ai.provider.id == "aihorde" -> listOf("") + unique
                Ai.provider.defaultModel.isNotBlank() && Ai.provider.id != Ai.FREE ->
                    listOf(Ai.provider.defaultModel) + unique.filterNot { it.equals(Ai.provider.defaultModel, ignoreCase = true) }
                else -> unique
            }
            if (models.isEmpty()) error = "No models found".t
        }.onFailure { t ->
            models = when {
                Ai.provider.id == "aihorde" -> listOf("")
                Ai.provider.defaultModel.isNotBlank() -> listOf(Ai.provider.defaultModel)
                else -> emptyList()
            }
            error = t.message ?: "Couldn't load models".t
        }
        loading = false
    }

    val filtered = remember(models, query) {
        val q = query.trim()
        if (q.isEmpty()) models else models.filter { id ->
            when {
                id.isEmpty() && Ai.provider.id == "aihorde" ->
                    "Auto (fastest online worker)".contains(q, ignoreCase = true) ||
                        "Auto (fastest online worker)".t.contains(q, ignoreCase = true)
                Ai.provider.id == Ai.FREE && id == Ai.DEFAULT_KILO_MODEL ->
                    id.contains(q, ignoreCase = true) ||
                        "Auto (kilo-auto/free)".t.contains(q, ignoreCase = true)
                else -> id.contains(q, ignoreCase = true)
            }
        }
    }

    Column(Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
        Text(
            "Try another model".t,
            style = MaterialTheme.typography.headlineSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            "Regenerates only this answer without changing your default.".t,
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp, bottom = 12.dp),
        )

        // Pill search input
        Surface(
            shape = CircleShape,
            color = cs.surfaceContainerHighest.glassy,
            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MIcon(Sym.Search, null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(
                            "Filter models…".t,
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = cs.onSurface),
                        cursorBrush = SolidColor(cs.primary),
                        modifier = Modifier.fillMaxWidth().testTag("ai_model_picker_filter"),
                    )
                }
            }
        }

        val currentError = error
        when {
            loading -> Box(Modifier.fillMaxWidth().padding(vertical = 32.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
            }
            currentError != null && filtered.isEmpty() -> Column(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    currentError,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.error,
                )
                FilledTonalButton(
                    onClick = { retryTick++ },
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    modifier = Modifier.testTag("ai_model_picker_retry"),
                ) {
                    MIcon(Sym.Refresh, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Retry".t, maxLines = 1, softWrap = false)
                }
            }
            filtered.isEmpty() -> Text(
                "No models match your filter.".t,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 20.dp),
            )
            else -> Column(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                if (currentError != null) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            currentError,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.error,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        FilledTonalButton(
                            onClick = { retryTick++ },
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("ai_model_picker_retry"),
                        ) {
                            Text("Retry".t, maxLines = 1, softWrap = false)
                        }
                    }
                }
                val savedSettingModel = remember(Ai.provider.id, Prefs.aiKiloModel, Prefs.aiProviderModels, Prefs.aiModel) {
                    Prefs.modelForProvider(Ai.provider.id).trim()
                }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                ) {
                    itemsIndexed(filtered, key = { _, id -> id.ifEmpty { "__auto__" } }) { i, modelId ->
                        val isKiloAuto = Ai.provider.id == Ai.FREE && modelId == Ai.DEFAULT_KILO_MODEL
                        val isHordeAuto = Ai.provider.id == "aihorde" && modelId.isEmpty()
                        val isDefault = !isKiloAuto && !isHordeAuto &&
                            Ai.provider.defaultModel.isNotBlank() &&
                            modelId.equals(Ai.provider.defaultModel, ignoreCase = true)
                        val isSavedSetting = when {
                            isKiloAuto -> savedSettingModel.isBlank() || savedSettingModel.equals(Ai.DEFAULT_KILO_MODEL, ignoreCase = true)
                            isHordeAuto -> savedSettingModel.isBlank()
                            savedSettingModel.isBlank() -> isDefault
                            else -> modelId.equals(savedSettingModel, ignoreCase = true)
                        }
                        val tokenMatch = remember(modelId) {
                            if (modelId.isBlank()) null
                            else Regex("(^|[^\\w/.:-])${Regex.escape(modelId)}([^\\w/.:-]|$)", RegexOption.IGNORE_CASE)
                        }
                        val isCurrent = if (isHordeAuto) {
                            currentModelLabel.contains("auto", ignoreCase = true) &&
                                currentModelLabel.contains("ai horde", ignoreCase = true)
                        } else {
                            currentModelLabel.isNotBlank() && tokenMatch?.containsMatchIn(currentModelLabel) == true
                        }
                        val title = when {
                            isKiloAuto -> "Auto (kilo-auto/free)".t
                            isHordeAuto -> "Auto (fastest online worker)".t
                            else -> modelId
                        }
                        val subtitle = when {
                            isCurrent && isSavedSetting && isKiloAuto -> "Default · Automatic free model".t
                            isCurrent && isSavedSetting && isHordeAuto -> "Default · Fastest online worker".t
                            isCurrent && isSavedSetting -> "Default · Used here".t
                            isCurrent -> "Used here".t
                            isSavedSetting -> "Default".t
                            isKiloAuto -> "Automatic free model".t
                            isHordeAuto -> "Automatically picks the fastest online worker".t
                            isDefault -> "Provider default".t
                            else -> ""
                        }
                        Surface(
                            shape = segmentShape(i, filtered.size),
                            color = if (isCurrent) cs.primaryContainer else cs.surfaceContainerHighest.glassy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 2.dp)
                            .clip(segmentShape(i, filtered.size))
                            .testTag("ai_model_picker_item_$i")
                            .clickable {
                                onSelect(modelId)
                                onDismiss()
                            },
                    ) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 18.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    title,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (isCurrent) cs.onPrimaryContainer else cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (subtitle.isNotEmpty()) {
                                    Text(
                                        subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (isCurrent) cs.onPrimaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (isCurrent) {
                                MIcon(Sym.Check, null, Modifier.size(20.dp), tint = cs.onPrimaryContainer)
                            }
                        }
                    }
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}
