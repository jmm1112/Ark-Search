@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package dev.vis.ark.ui

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.vis.ark.data.Prefs
import dev.vis.ark.media.OnlineSubtitleFinder
import dev.vis.ark.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private val SUBTITLE_LANGUAGES = listOf(
    "en" to "EN",
    "es" to "ES",
    "fr" to "FR",
    "de" to "DE",
    "it" to "IT",
    "pt" to "PT",
    "ru" to "RU",
    "hi" to "HI",
    "ja" to "JA",
    "ko" to "KO",
    "zh" to "ZH",
    "tr" to "TR",
    "pl" to "PL",
    "nl" to "NL",
    "uk" to "UK",
    "el" to "EL",
    "cs" to "CS",
    "sv" to "SV",
)

@Composable
fun OnlineSubtitleDialog(
    initialTitle: String,
    confirmLabel: String,
    onSubtitleReady: (uri: Uri, match: OnlineSubtitleFinder.SubtitleMatch) -> Unit,
    onDismiss: () -> Unit,
    onOpenSettings: (() -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val dark = isAppDark()
    val glass = glassOn()
    val blurActive = glass && rememberCrossWindowBlurAvailable()
    val baseColor = arcSheetContainerColor(cs, dark)
    val dialogDark = baseColor.luminance() < 0.5f
    val dialogShape = RoundedCornerShape(32.dp)
    val rim = glassPopupBorder(alpha = 0.45f, dark = dialogDark)
    val scope = rememberCoroutineScope()
    val c = carried()

    val parsedInitial = remember(initialTitle) { OnlineSubtitleFinder.parseMediaQuery(initialTitle) }
    var query by remember(initialTitle) {
        val defaultText = buildString {
            append(parsedInitial.title)
            if (parsedInitial.season != null && parsedInitial.episode != null) {
                append(String.format(Locale.US, " S%02dE%02d", parsedInitial.season, parsedInitial.episode))
            }
        }
        mutableStateOf(defaultText)
    }
    var selectedLang by remember {
        val appLang = Prefs.language.ifBlank { java.util.Locale.getDefault().language }.lowercase(Locale.ROOT).take(2)
        mutableStateOf(if (SUBTITLE_LANGUAGES.any { it.first == appLang }) appLang else "en")
    }
    var searching by remember { mutableStateOf(false) }
    var downloadingId by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf<List<OnlineSubtitleFinder.SubtitleMatch>>(emptyList()) }
    var needsKey by remember { mutableStateOf(false) }
    var statusError by remember { mutableStateOf<String?>(null) }
    var searchedOnce by remember { mutableStateOf(false) }

    fun runSearch() {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || searching) return
        searching = true
        statusError = null
        needsKey = false
        searchedOnce = true
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                OnlineSubtitleFinder.search(trimmed, selectedLang)
            }
            searching = false
            results = res.matches
            needsKey = res.needsKeyForMovies
            statusError = res.message
        }
    }

    LaunchedEffect(initialTitle) {
        if (query.isNotBlank()) runSearch()
    }

    BasicAlertDialog(
        onDismissRequest = onDismiss,
        properties = arkDialogProperties(),
    ) {
        ApplyDialogWindowGlass(blurRadiusDp = 18f, blurBehindScreen = true)
        c.Into {
            CompositionLocalProvider(LocalInGlass provides (glass && blurActive)) {
                Surface(
                    shape = dialogShape,
                    color = if (glass) Color.Transparent else baseColor,
                    contentColor = cs.onSurface,
                    border = rim ?: BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
                    tonalElevation = if (glass) 0.dp else 6.dp,
                    shadowElevation = if (glass) 0.dp else 8.dp,
                    modifier = Modifier
                        .widthIn(min = 280.dp, max = 520.dp)
                        .imePadding()
                        .glassPopupBackdrop(
                            base = baseColor,
                            shape = dialogShape,
                            strength = Prefs.glassStrength,
                            gradientFade = Prefs.glassFade,
                            enabled = glass,
                            dark = dialogDark,
                            blurActive = blurActive,
                        )
                        .testTag("online_subtitle_dialog"),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(22.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Surface(
                                shape = MaterialShapes.Cookie6Sided.toShape(),
                                color = cs.primaryContainer,
                                modifier = Modifier.size(44.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    MIcon(Sym.Language, null, Modifier.size(22.dp), tint = cs.onPrimaryContainer)
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "Find subtitles online".t,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    if (OnlineSubtitleFinder.hasOpenSubtitlesKey()) {
                                        "Gestdown & OpenSubtitles".t
                                    } else {
                                        "TV episodes (Gestdown)".t
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }

                        Spacer(Modifier.height(14.dp))

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            OutlinedTextField(
                                value = query,
                                onValueChange = { query = it },
                                singleLine = true,
                                label = { Text("Title or SxxExx".t) },
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("online_subtitle_query_input"),
                            )
                            Button(
                                onClick = ::runSearch,
                                enabled = query.isNotBlank() && !searching,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("online_subtitle_search_button"),
                            ) {
                                MIcon(Sym.Search, "Search".t, Modifier.size(18.dp))
                            }
                        }

                        Spacer(Modifier.height(10.dp))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                        ) {
                            SUBTITLE_LANGUAGES.forEachIndexed { idx, (code, label) ->
                                ToggleButton(
                                    checked = selectedLang == code,
                                    onCheckedChange = {
                                        selectedLang = code
                                        if (query.isNotBlank()) runSearch()
                                    },
                                    colors = arkGlassToggleButtonColors(),
                                    shapes = when (idx) {
                                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                        SUBTITLE_LANGUAGES.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                    },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("online_subtitle_lang_$code"),
                                ) {
                                    Text(label, maxLines = 1)
                                }
                            }
                        }

                        Spacer(Modifier.height(12.dp))

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 280.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            when {
                                searching -> {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 24.dp),
                                    ) {
                                        LoadingIndicator(Modifier.size(24.dp))
                                        Spacer(Modifier.width(12.dp))
                                        Text("Searching subtitles…".t, style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                                results.isNotEmpty() -> {
                                    results.forEachIndexed { idx, match ->
                                        val isDownloading = downloadingId == match.id
                                        Surface(
                                            onClick = {
                                                if (downloadingId == null) {
                                                    downloadingId = match.id
                                                    statusError = null
                                                    scope.launch {
                                                        val dl = withContext(Dispatchers.IO) {
                                                            runCatching {
                                                                val f = OnlineSubtitleFinder.downloadSubtitleToCache(ctx, match)
                                                                OnlineSubtitleFinder.uriForCachedSubtitle(ctx, f)
                                                            }
                                                        }
                                                        downloadingId = null
                                                        dl.onSuccess { uri ->
                                                            onSubtitleReady(uri, match)
                                                        }.onFailure { err ->
                                                            statusError = err.message ?: "Download failed".t
                                                        }
                                                    }
                                                }
                                            },
                                            shape = segmentShape(idx, results.size),
                                            color = cs.surfaceContainerHighest.glassy,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(bottom = 2.dp)
                                                .testTag("online_subtitle_result_$idx"),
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
                                                        match.title,
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        fontWeight = FontWeight.Medium,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                    Spacer(Modifier.height(2.dp))
                                                    Row(
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                    ) {
                                                        Text(
                                                            "${match.language} · ${match.provider.replaceFirstChar { it.uppercase(Locale.ROOT) }} · ${match.format.uppercase(Locale.ROOT)}",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = cs.onSurfaceVariant,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                            modifier = Modifier.weight(1f, fill = false),
                                                        )
                                                        if (match.hearingImpaired) {
                                                            val (hiBg, hiFg) = primaryBadgeColors(cs)
                                                            Surface(shape = CircleShape, color = hiBg) {
                                                                Text(
                                                                    "HI",
                                                                    style = MaterialTheme.typography.labelSmall,
                                                                    color = hiFg,
                                                                    maxLines = 1,
                                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                                Spacer(Modifier.width(10.dp))
                                                if (isDownloading) {
                                                    LoadingIndicator(Modifier.size(22.dp))
                                                } else {
                                                    Text(
                                                        confirmLabel,
                                                        style = MaterialTheme.typography.labelLarge,
                                                        color = cs.primary,
                                                        fontWeight = FontWeight.SemiBold,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                                needsKey -> {
                                    val hi = updateHighlightColors(cs)
                                    Surface(
                                        shape = RoundedCornerShape(18.dp),
                                        color = hi.cardBg,
                                        contentColor = hi.cardFg,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(Modifier.padding(14.dp)) {
                                            Text(
                                                "Add a free OpenSubtitles API key in Download settings to search movie subtitles. TV episodes (like S01E02) work without a key.".t,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = hi.cardFg,
                                            )
                                            if (onOpenSettings != null) {
                                                Spacer(Modifier.height(8.dp))
                                                FilledTonalButton(
                                                    onClick = {
                                                        onDismiss()
                                                        onOpenSettings()
                                                    },
                                                    colors = androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(
                                                        containerColor = hi.badgeBg,
                                                        contentColor = hi.badgeFg,
                                                    ),
                                                    modifier = Modifier
                                                        .heightIn(min = 48.dp)
                                                        .testTag("online_subtitle_open_settings_button"),
                                                ) {
                                                    Text("Download settings".t)
                                                }
                                            }
                                        }
                                    }
                                }
                                statusError != null -> {
                                    Text(
                                        statusError!!,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.error,
                                        modifier = Modifier.padding(vertical = 12.dp),
                                    )
                                }
                                searchedOnce -> {
                                    Text(
                                        "No subtitles found. Try adjusting the title or language.".t,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                        modifier = Modifier.padding(vertical = 12.dp),
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(10.dp))
                        Row(
                            horizontalArrangement = Arrangement.End,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            TextButton(
                                onClick = onDismiss,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Close".t)
                            }
                        }
                    }
                }
            }
        }
    }
}
