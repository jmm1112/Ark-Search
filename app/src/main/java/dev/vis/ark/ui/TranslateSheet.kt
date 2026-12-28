@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.vis.ark.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Tab
import dev.vis.ark.browser.TranslateLanguage
import dev.vis.ark.browser.TranslateLanguages
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import org.mozilla.geckoview.TranslationsController
import java.util.Locale

private enum class TranslatePickerMode { FROM, TO }

/**
 * Expanded Translate sheet combining Firefox's private on-device translation engine with full
 * 115+ language web-translator coverage, searchable From/To pickers, and remembered target
 * language preference.
 */
@Composable
fun TranslateContent(tab: Tab, isVisible: Boolean = true, onDone: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme

    var toLanguages by remember { mutableStateOf(TranslateLanguages.CATALOG) }
    var fromLanguages by remember { mutableStateOf(TranslateLanguages.CATALOG) }
    var onDeviceFromCodes by remember { mutableStateOf<Set<String>>(emptySet()) }

    val systemTag = remember { Locale.getDefault().toLanguageTag() }
    var targetCode by remember {
        mutableStateOf(
            TranslateLanguages.resolveInitialTarget(
                savedPref = Prefs.translateTarget,
                systemTag = systemTag,
                available = TranslateLanguages.CATALOG,
            ),
        )
    }
    var manualFromCode by remember { mutableStateOf<String?>(null) }
    var pickerMode by remember { mutableStateOf<TranslatePickerMode?>(null) }
    var searchQuery by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        TranslationsController.RuntimeTranslation.listSupportedLanguages().accept { sup ->
            val onDeviceTo = sup?.toLanguages?.map { it.code to it.localizedDisplayName }.orEmpty()
            val onDeviceFrom = sup?.fromLanguages?.map { it.code to it.localizedDisplayName }.orEmpty()
            toLanguages = TranslateLanguages.mergeWithOnDevice(onDeviceTo)
            fromLanguages = TranslateLanguages.mergeWithOnDevice(onDeviceFrom)
            onDeviceFromCodes = onDeviceFrom.map { it.first }.toSet()
            targetCode = TranslateLanguages.resolveInitialTarget(
                savedPref = targetCode.ifBlank { Prefs.translateTarget },
                systemTag = systemTag,
                available = toLanguages,
            )
        }
    }

    val detectedRaw = tab.translation?.detectedLanguages?.docLangTag
    val translated = tab.translation?.requestedTranslationPair != null
    val selectedTarget = remember(toLanguages, targetCode) {
        toLanguages.firstOrNull { it.code == targetCode }
            ?: toLanguages.firstOrNull { it.code == TranslateLanguages.canonicalCode(targetCode) }
    }
    val useOnDevice = remember(manualFromCode, detectedRaw, selectedTarget, onDeviceFromCodes) {
        TranslateLanguages.canTranslateOnDevice(
            manualFromCode = manualFromCode,
            detectedFromCode = detectedRaw,
            target = selectedTarget,
            onDeviceFromCodes = onDeviceFromCodes,
        )
    }
    val detectedDisplayName = remember(detectedRaw, fromLanguages) {
        TranslateLanguages.displayNameFor(detectedRaw, fromLanguages)
    }
    val effectiveFromLabel = remember(manualFromCode, detectedDisplayName, fromLanguages) {
        manualFromCode?.let { TranslateLanguages.displayNameFor(it, fromLanguages) }
            ?: detectedDisplayName
            ?: "Auto-detect".t
    }

    BackHandler(enabled = isVisible && pickerMode != null) {
        pickerMode = null
        searchQuery = ""
    }

    fun openWebTranslator() {
        Prefs.translateTarget = selectedTarget?.code ?: targetCode
        val url = TranslateLanguages.buildWebTranslateUrl(
            pageUrl = tab.url,
            manualFromCode = manualFromCode,
            targetCode = selectedTarget?.code ?: targetCode,
        )
        Browser.newTab(url, tab.private)
        onDone()
    }

    AnimatedContent(
        targetState = pickerMode,
        transitionSpec = {
            fadeIn(motion.fastEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
        },
        label = "translate_sheet_mode",
    ) { mode ->
        if (mode == null) {
            Column(Modifier.fillMaxWidth()) {
                Text("Translate page".t, style = MaterialTheme.typography.headlineSmall)
                Text(
                    if (useOnDevice) {
                        "Uses Firefox's on-device translation — the page never leaves your phone. Language models download once.".t
                    } else {
                        "Opens this page in Google Translate because no on-device model is available for this language pair.".t
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp, bottom = 18.dp),
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        onClick = { searchQuery = ""; pickerMode = TranslatePickerMode.FROM },
                        shape = RoundedCornerShape(topStart = 26.dp, bottomStart = 26.dp, topEnd = 6.dp, bottomEnd = 6.dp),
                        color = cs.surfaceContainerHighest.glassy,
                        modifier = Modifier
                            .weight(1f)
                            .height(76.dp)
                            .testTag("translate_from_button"),
                    ) {
                        Column(
                            Modifier.padding(horizontal = 16.dp),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "From".t,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.onSurfaceVariant,
                                )
                                Spacer(Modifier.weight(1f))
                                MIcon(
                                    Sym.KeyboardArrowDown,
                                    null,
                                    Modifier.size(16.dp),
                                    tint = cs.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(
                                effectiveFromLabel,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Spacer(Modifier.width(4.dp))

                    Surface(
                        onClick = { searchQuery = ""; pickerMode = TranslatePickerMode.TO },
                        shape = RoundedCornerShape(topStart = 6.dp, bottomStart = 6.dp, topEnd = 26.dp, bottomEnd = 26.dp),
                        color = cs.primaryContainer,
                        modifier = Modifier
                            .weight(1f)
                            .height(76.dp)
                            .testTag("translate_to_button"),
                    ) {
                        Column(
                            Modifier.padding(horizontal = 16.dp),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "To".t,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.onPrimaryContainer,
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    if (useOnDevice) "On-device".t else "Web".t,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onPrimaryContainer.copy(alpha = 0.78f),
                                    maxLines = 1,
                                )
                                Spacer(Modifier.weight(1f))
                                MIcon(
                                    Sym.KeyboardArrowDown,
                                    null,
                                    Modifier.size(16.dp),
                                    tint = cs.onPrimaryContainer,
                                )
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(
                                selectedTarget?.displayName ?: targetCode,
                                style = MaterialTheme.typography.titleMedium,
                                color = cs.onPrimaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(18.dp))

                if (tab.translating) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(vertical = 8.dp),
                    ) {
                        ContainedLoadingIndicator(Modifier.size(48.dp))
                        Spacer(Modifier.width(14.dp))
                        Text(
                            "Translating… (first time downloads the language model)".t,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !tab.translating && (tab.session != null || !useOnDevice),
                        onClick = {
                            val target = selectedTarget
                            if (useOnDevice && target?.onDeviceCode != null) {
                                val st = tab.session?.sessionTranslation ?: return@Button
                                Prefs.translateTarget = target.code
                                tab.translating = true
                                val fromArg = TranslateLanguages.resolveOnDeviceFromCode(
                                    manualFromCode = manualFromCode,
                                    detectedFromCode = detectedRaw,
                                    onDeviceFromCodes = onDeviceFromCodes,
                                )
                                val opts = TranslationsController.SessionTranslation.TranslationOptions
                                    .Builder()
                                    .downloadModel(true)
                                    .build()
                                st.translate(fromArg, target.onDeviceCode, opts).accept(
                                    {
                                        tab.translating = false
                                        Browser.host?.snack("Translated to %s".t(target.displayName))
                                        onDone()
                                    },
                                    { e ->
                                        tab.translating = false
                                        Browser.host?.snack("Translation failed: %s".t(e?.message ?: "unsupported language".t))
                                    },
                                )
                            } else {
                                openWebTranslator()
                            }
                        },
                        modifier = Modifier
                            .height(56.dp)
                            .testTag("translate_submit_button"),
                    ) {
                        if (!useOnDevice) {
                            MIcon(Sym.OpenInNew, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Translate on web".t)
                        } else {
                            Text("Translate".t)
                        }
                    }
                    if (translated) {
                        OutlinedButton(
                            onClick = {
                                tab.session?.sessionTranslation?.restoreOriginalPage()
                                onDone()
                            },
                            modifier = Modifier
                                .height(56.dp)
                                .testTag("translate_restore_button"),
                        ) {
                            Text("Show original".t)
                        }
                    }
                }

                if (useOnDevice) {
                    TextButton(
                        onClick = { openWebTranslator() },
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .heightIn(min = 48.dp)
                            .testTag("translate_web_fallback_button"),
                    ) {
                        Text("Open with web translator".t)
                    }
                }
            }
        } else {
            val isTo = mode == TranslatePickerMode.TO
            val fullList = if (isTo) toLanguages else fromLanguages
            val selectedCode = if (isTo) targetCode else manualFromCode
            TranslateLanguagePicker(
                title = if (isTo) "Translate to".t else "Translate from".t,
                languages = fullList,
                selectedCode = selectedCode,
                query = searchQuery,
                onQueryChange = { searchQuery = it },
                showAutoOption = !isTo,
                detectedDisplayName = detectedDisplayName,
                onSelectAuto = {
                    manualFromCode = null
                    pickerMode = null
                    searchQuery = ""
                },
                onSelect = { chosen ->
                    if (isTo) {
                        targetCode = chosen.code
                        Prefs.translateTarget = chosen.code
                    } else {
                        manualFromCode = chosen.code
                    }
                    pickerMode = null
                    searchQuery = ""
                },
                onBack = {
                    pickerMode = null
                    searchQuery = ""
                },
            )
        }
    }
}

@Composable
private fun TranslateLanguagePicker(
    title: String,
    languages: List<TranslateLanguage>,
    selectedCode: String?,
    query: String,
    onQueryChange: (String) -> Unit,
    showAutoOption: Boolean,
    detectedDisplayName: String?,
    onSelectAuto: () -> Unit,
    onSelect: (TranslateLanguage) -> Unit,
    onBack: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val filtered = remember(languages, query) {
        TranslateLanguages.filterLanguages(languages, query)
    }
    val onDeviceList = remember(filtered) { filtered.filter { it.isOnDevice } }
    val webOnlyList = remember(filtered) { filtered.filter { !it.isOnDevice } }

    Column(Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("translate_picker_back"),
            ) {
                MIcon(Sym.ArrowBack, "Back".t)
            }
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = cs.surfaceContainerHighest.glassy,
            ) {
                Text(
                    "${filtered.size}",
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        Surface(
            shape = RoundedCornerShape(24.dp),
            color = cs.surfaceContainerHighest.glassy,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
            ) {
                MIcon(Sym.Search, null, Modifier.size(20.dp), tint = cs.onSurfaceVariant)
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        Text(
                            "Search languages".t,
                            style = MaterialTheme.typography.bodyLarge,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = cs.onSurface),
                        cursorBrush = SolidColor(cs.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("translate_language_search"),
                    )
                }
                if (query.isNotEmpty()) {
                    IconButton(
                        onClick = { onQueryChange("") },
                        modifier = Modifier.size(36.dp).testTag("translate_language_search_clear"),
                    ) {
                        MIcon(Sym.Close, "Clear".t, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (showAutoOption && query.isBlank()) {
                item(key = "auto_detect") {
                    val autoSelected = selectedCode == null
                    Surface(
                        color = if (autoSelected) cs.primaryContainer else cs.surfaceContainerHigh.glassy,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable(onClick = onSelectAuto)
                            .testTag("translate_lang_auto"),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "Auto-detect".t,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (autoSelected) cs.onPrimaryContainer else cs.onSurface,
                                )
                                if (detectedDisplayName != null) {
                                    Text(
                                        "Detected: %s".t(detectedDisplayName),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (autoSelected) cs.onPrimaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant,
                                    )
                                }
                            }
                            if (autoSelected) {
                                MIcon(Sym.Check, null, Modifier.size(20.dp), tint = cs.onPrimaryContainer)
                            }
                        }
                    }
                }
            }

            if (filtered.isEmpty()) {
                item(key = "empty") {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "No matching languages".t,
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
            } else if (query.isBlank() && onDeviceList.isNotEmpty() && webOnlyList.isNotEmpty()) {
                item(key = "hdr_on_device") {
                    PickerSectionHeader("On-device (private)".t)
                }
                items(onDeviceList, key = { "od_${it.code}" }) { lang ->
                    TranslateLanguageRow(
                        lang = lang,
                        selected = selectedCode == lang.code,
                        onClick = { onSelect(lang) },
                    )
                }
                item(key = "hdr_web") {
                    PickerSectionHeader("More languages (web)".t)
                }
                items(webOnlyList, key = { "web_${it.code}" }) { lang ->
                    TranslateLanguageRow(
                        lang = lang,
                        selected = selectedCode == lang.code,
                        onClick = { onSelect(lang) },
                    )
                }
            } else {
                items(filtered, key = { it.code }) { lang ->
                    TranslateLanguageRow(
                        lang = lang,
                        selected = selectedCode == lang.code,
                        onClick = { onSelect(lang) },
                    )
                }
            }
        }
    }
}

@Composable
private fun PickerSectionHeader(label: String) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 10.dp, top = 10.dp, bottom = 4.dp),
    )
}

@Composable
private fun TranslateLanguageRow(
    lang: TranslateLanguage,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Surface(
        color = if (selected) cs.primaryContainer else androidx.compose.ui.graphics.Color.Transparent,
        shape = shape,
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(onClick = onClick)
            .testTag("translate_lang_${lang.code}"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    lang.englishName,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (selected) cs.onPrimaryContainer else cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (lang.nativeName != lang.englishName) {
                    Text(
                        lang.nativeName,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (selected) cs.onPrimaryContainer.copy(alpha = 0.78f) else cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            val (onDeviceBg, onDeviceFg) = primaryBadgeColors(cs)
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (lang.isOnDevice) onDeviceBg else cs.surfaceContainerHighest.glassy,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    MIcon(
                        if (lang.isOnDevice) Sym.Shield else Sym.Public,
                        null,
                        Modifier.size(13.dp),
                        tint = if (lang.isOnDevice) onDeviceFg else cs.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        if (lang.isOnDevice) "On-device".t else "Web".t,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (lang.isOnDevice) onDeviceFg else cs.onSurfaceVariant,
                    )
                }
            }
            if (selected) {
                Spacer(Modifier.width(8.dp))
                MIcon(Sym.Check, null, Modifier.size(18.dp), tint = cs.onPrimaryContainer)
            }
        }
    }
}
