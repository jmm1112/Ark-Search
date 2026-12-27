@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package dev.vis.ark.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.vis.ark.R
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Search
import dev.vis.ark.data.Prefs
import dev.vis.ark.net.Net
import dev.vis.ark.t

/**
 * Full-screen Search Engine Selector with built-in engine logos, custom search engine management
 * (add/edit/delete), favicon detection, strict URL validation, and restore defaults.
 */
@Composable
fun SearchEngineScreen(onBack: () -> Unit, isActive: Boolean = true) {
    LaunchedEffect(Unit) { Search.loadCustom() }
    val cs = MaterialTheme.colorScheme
    var editorOpen by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var draftName by rememberSaveable { mutableStateOf("") }
    var draftTemplate by rememberSaveable { mutableStateOf("") }
    var draftSuggestion by rememberSaveable { mutableStateOf("") }
    var deleting by remember { mutableStateOf<Search.EngineDef?>(null) }
    var confirmRestore by remember { mutableStateOf(false) }

    fun openAdd() {
        editingId = null
        draftName = ""
        draftTemplate = "https://"
        draftSuggestion = ""
        editorOpen = true
    }

    fun openEdit(e: Search.EngineDef) {
        editingId = e.id
        draftName = e.name
        draftTemplate = e.template
        draftSuggestion = e.suggestionUrl
        editorOpen = true
    }

    if (editorOpen) {
        CustomEngineEditorScreen(
            isEditing = editingId != null,
            editingId = editingId,
            name = draftName,
            onNameChange = { draftName = it },
            template = draftTemplate,
            onTemplateChange = { draftTemplate = it },
            suggestionUrl = draftSuggestion,
            onSuggestionChange = { draftSuggestion = it },
            isActive = isActive,
            onBack = { editorOpen = false },
            onSaved = { def ->
                Prefs.searchEngine = def.id
                editorOpen = false
                Browser.host?.snack(if (editingId == null) "Added %s".t(def.name) else "Updated %s".t(def.name))
            },
        )
        return
    }

    val builtIn = Search.builtInEngines
    val custom = Search.customEngines.toList()
    val canRestore = custom.isNotEmpty() || Prefs.searchEngine != builtIn[0].id

    FullScreen(
        title = "Search engine".t,
        onBack = onBack,
        actions = {
            if (canRestore) {
                TextButton(onClick = { confirmRestore = true }, modifier = Modifier.testTag("restore_search_defaults")) {
                    Text("Restore".t)
                }
            }
            IconButton(onClick = ::openAdd, modifier = Modifier.testTag("add_custom_engine_icon")) {
                MIcon(Sym.Add, "Add custom search engine".t)
            }
        },
    ) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 48.dp),
            modifier = Modifier.fillMaxSize().navigationBarsPadding(),
        ) {
            item {
                Text(
                    "Choose the default search engine for the address bar and search sheet, or add your own custom engine.".t,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }

            item { SectionLabel("Built-in engines".t) }
            itemsIndexed(builtIn, key = { _, e -> e.id }) { i, e ->
                val selected = Prefs.searchEngine == e.id
                EngineRow(
                    engine = e,
                    selected = selected,
                    index = i,
                    count = builtIn.size,
                    onSelect = { Prefs.searchEngine = e.id },
                )
            }

            item { SectionLabel("Custom engines".t) }
            if (custom.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(rd(28.dp)),
                        color = cs.surfaceContainerHighest,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    ) {
                        Column(Modifier.padding(20.dp)) {
                            Text("No custom search engines yet".t, style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Add any site that supports search URLs with a %s query placeholder, such as SearXNG, Marginalia, GitHub, or MDN.".t,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
            } else {
                itemsIndexed(custom, key = { _, e -> e.id }) { i, e ->
                    val selected = Prefs.searchEngine == e.id
                    EngineRow(
                        engine = e,
                        selected = selected,
                        index = i,
                        count = custom.size,
                        onSelect = { Prefs.searchEngine = e.id },
                        onEdit = { openEdit(e) },
                        onDelete = { deleting = e },
                    )
                }
            }

            item {
                Spacer(Modifier.height(14.dp))
                FilledTonalButton(
                    onClick = ::openAdd,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("add_custom_engine_button"),
                ) {
                    MIcon(Sym.Add, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Add custom search engine".t)
                }
            }
        }
    }

    deleting?.let { target ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            properties = arkDialogProperties(),
            icon = { MIcon(Sym.Delete, null, tint = cs.error) },
            title = { Text("Delete %s?".t(target.name)) },
            text = {
                Text(
                    if (Prefs.searchEngine == target.id) {
                        "This custom search engine will be removed. Ark will switch back to %s.".t(builtIn[0].name)
                    } else {
                        "This custom search engine will be removed.".t
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    Search.deleteCustom(target.id)
                    deleting = null
                    Browser.host?.snack("Deleted %s".t(target.name))
                }) { Text("Delete".t, color = cs.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel".t) } },
        )
    }

    if (confirmRestore) {
        AlertDialog(
            onDismissRequest = { confirmRestore = false },
            properties = arkDialogProperties(),
            title = { Text("Restore default search engines?".t) },
            text = { Text("This resets the default engine to DuckDuckGo and removes all custom search engines.".t) },
            confirmButton = {
                TextButton(onClick = {
                    Search.restoreDefaults()
                    confirmRestore = false
                    Browser.host?.snack("Search engines reset to defaults".t)
                }) { Text("Restore".t, color = cs.error) }
            },
            dismissButton = { TextButton(onClick = { confirmRestore = false }) { Text("Cancel".t) } },
        )
    }
}

@Composable
private fun EngineRow(
    engine: Search.EngineDef,
    selected: Boolean,
    index: Int,
    count: Int,
    onSelect: () -> Unit,
    onEdit: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = segmentShape(index, count),
        color = if (selected) cs.primaryContainer else cs.surfaceContainerHighest,
        contentColor = if (selected) cs.onPrimaryContainer else cs.onSurface,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 2.dp)
            .clip(segmentShape(index, count))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .testTag("search_engine_${engine.id}"),
    ) {
        Row(
            Modifier.heightIn(min = 64.dp).padding(start = 14.dp, end = if (engine.isCustom) 4.dp else 14.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SearchEngineLogo(engine, size = 40.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        engine.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (selected) {
                        Surface(shape = CircleShape, color = cs.primary) {
                            Text(
                                "Default".t,
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onPrimary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                Text(
                    engine.host.ifBlank { engine.template },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) cs.onPrimaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onEdit != null) {
                IconButton(onClick = onEdit, modifier = Modifier.testTag("edit_engine_${engine.id}")) {
                    MIcon(Sym.Edit, "Edit %s".t(engine.name), tint = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant)
                }
            }
            if (onDelete != null) {
                IconButton(onClick = onDelete, modifier = Modifier.testTag("delete_engine_${engine.id}")) {
                    MIcon(Sym.Delete, "Delete %s".t(engine.name), tint = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant)
                }
            }
            RadioButton(
                selected = selected,
                onClick = null,
                colors = RadioButtonDefaults.colors(
                    selectedColor = cs.onPrimaryContainer,
                    unselectedColor = cs.onSurfaceVariant,
                ),
            )
        }
    }
}

@Composable
private fun CustomEngineEditorScreen(
    isEditing: Boolean,
    editingId: String?,
    name: String,
    onNameChange: (String) -> Unit,
    template: String,
    onTemplateChange: (String) -> Unit,
    suggestionUrl: String,
    onSuggestionChange: (String) -> Unit,
    isActive: Boolean = true,
    onBack: () -> Unit,
    onSaved: (Search.EngineDef) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var attempted by rememberSaveable { mutableStateOf(false) }
    val error = Search.validateCustom(name, template, suggestionUrl, editingId = editingId)
    val previewHost = remember(template) {
        runCatching {
            val sample = template.trim().replace("%s", "ark")
            android.net.Uri.parse(sample).host?.removePrefix("www.")
        }.getOrNull().orEmpty()
    }

    fun submit() {
        attempted = true
        if (error != null) return
        val res = if (isEditing && editingId != null) {
            Search.updateCustom(editingId, name, template, suggestionUrl)
        } else {
            Search.addCustom(name, template, suggestionUrl)
        }
        res.onSuccess(onSaved)
    }

    BackHandler(enabled = isActive, onBack = onBack)
    FullScreen(
        title = if (isEditing) "Edit search engine".t else "Add search engine".t,
        onBack = onBack,
        actions = {
            TextButton(enabled = error == null, onClick = ::submit, modifier = Modifier.testTag("save_custom_engine_top")) {
                Text("Save".t)
            }
        },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .imePadding()
                .navigationBarsPadding()
                .padding(bottom = 36.dp),
        ) {
            // Live icon preview
            Surface(
                shape = RoundedCornerShape(rd(28.dp)),
                color = cs.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (previewHost.isNotBlank()) {
                        Favicon(Net.faviconFor(previewHost), previewHost, 44.dp, container = cs.primaryContainer)
                    } else {
                        Box(
                            Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(cs.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) { MIcon(Sym.Search, null, tint = cs.onPrimaryContainer) }
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(name.trim().ifBlank { "Custom search engine".t }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            previewHost.ifBlank { "Icon is automatically fetched directly from the site".t },
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            OutlinedTextField(
                value = name,
                onValueChange = { onNameChange(it.take(40)) },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                label = { Text("Name".t) },
                placeholder = { Text("e.g. Marginalia, SearXNG, MDN".t) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth().testTag("custom_engine_name_input"),
            )

            Spacer(Modifier.height(12.dp))

            OutlinedTextField(
                value = template,
                onValueChange = { onTemplateChange(it.trim()) },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                label = { Text("Search URL template".t) },
                placeholder = { Text("https://example.com/search?q=%s") },
                supportingText = { Text("Use %s where your search query will be inserted.".t) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth().testTag("custom_engine_url_input"),
            )

            Spacer(Modifier.height(12.dp))

            OutlinedTextField(
                value = suggestionUrl,
                onValueChange = { onSuggestionChange(it.trim()) },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                label = { Text("Search suggestions URL (optional)".t) },
                placeholder = { Text("https://example.com/suggest?q=%s") },
                supportingText = { Text("OpenSearch JSON endpoint with %s. Leave blank to use default suggestions.".t) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth().testTag("custom_engine_suggest_input"),
            )

            if ((attempted || template.length > 8) && error != null) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = cs.errorContainer,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                ) {
                    Text(
                        error,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }

            SectionLabel("Examples".t)
            val examples = listOf(
                Triple("GitHub", "https://github.com/search?q=%s", ""),
                Triple("MDN Web Docs", "https://developer.mozilla.org/en-US/search?q=%s", ""),
                Triple("Marginalia", "https://search.marginalia.nu/search?query=%s", ""),
                Triple("YouTube", "https://www.youtube.com/results?search_query=%s", ""),
            )
            examples.forEachIndexed { i, (exName, exUrl, exSug) ->
                Surface(
                    onClick = {
                        onNameChange(exName)
                        onTemplateChange(exUrl)
                        onSuggestionChange(exSug)
                    },
                    shape = segmentShape(i, examples.size),
                    color = cs.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                ) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text(exName, style = MaterialTheme.typography.titleSmall)
                        Text(exUrl, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            Button(
                enabled = error == null,
                onClick = ::submit,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("save_custom_engine_button"),
            ) {
                Text(if (isEditing) "Save changes".t else "Add search engine".t)
            }
        }
    }
}

/** Maps each built-in search engine ID to its bundled official brand logo drawable resource. */
internal fun builtInEngineLogoRes(engineId: String): Int? = when (engineId) {
    "duckduckgo" -> R.drawable.ic_engine_duckduckgo
    "google" -> R.drawable.ic_engine_google
    "brave" -> R.drawable.ic_engine_brave
    "startpage" -> R.drawable.ic_engine_startpage
    "bing" -> R.drawable.ic_engine_bing
    "ecosia" -> R.drawable.ic_engine_ecosia
    "kagi" -> R.drawable.ic_engine_kagi
    "qwant" -> R.drawable.ic_engine_qwant
    "wikipedia" -> R.drawable.ic_engine_wikipedia
    else -> null
}

/**
 * Renders exact, crisp, offline-ready official brand logos for all built-in search engines,
 * and auto-detected direct site favicons (with consistent fallback) for custom search engines.
 */
@Composable
fun SearchEngineLogo(engine: Search.EngineDef, size: Dp = 40.dp, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(size / 3f)
    if (engine.isCustom) {
        val host = engine.host
        if (host.isNotBlank()) {
            Favicon(Net.faviconFor(host), host, size, modifier = modifier, shape = shape, container = cs.primaryContainer)
        } else {
            Box(
                modifier.size(size).clip(shape).background(cs.primaryContainer),
                contentAlignment = Alignment.Center,
            ) { MIcon(Sym.Search, null, Modifier.size(size * 0.55f), tint = cs.onPrimaryContainer) }
        }
        return
    }

    val logoRes = builtInEngineLogoRes(engine.id)
    if (logoRes != null) {
        Image(
            painter = painterResource(logoRes),
            contentDescription = "%s logo".t(engine.name),
            contentScale = ContentScale.Crop,
            modifier = modifier
                .size(size)
                .clip(shape)
                .border(0.5.dp, cs.outlineVariant.copy(alpha = 0.45f), shape)
                .testTag("engine_logo_${engine.id}"),
        )
    } else {
        Favicon(Net.faviconFor(engine.host), engine.host, size, modifier = modifier, shape = shape)
    }
}
