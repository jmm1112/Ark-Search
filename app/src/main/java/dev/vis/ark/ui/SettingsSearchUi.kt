@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.vis.ark.MainActivity
import dev.vis.ark.t
import kotlinx.coroutines.delay

/** Cross-screen jump state so tapping a Settings search result scrolls to and highlights the exact row. */
internal object SettingsJump {
    var pendingCategory by mutableStateOf<SettingsCategory?>(null)
    var pendingScreen by mutableStateOf<Screen?>(null)
    var pendingTargetKey by mutableStateOf<String?>(null)
    var activePulseKey by mutableStateOf<String?>(null)
    var version by mutableIntStateOf(0)

    fun request(category: SettingsCategory, directScreen: Screen?, targetKey: String?) {
        if (targetKey == null) {
            clear()
            return
        }
        pendingCategory = if (directScreen == null) category else null
        pendingScreen = directScreen
        pendingTargetKey = targetKey
        activePulseKey = null
        version++
    }

    fun clear() {
        pendingCategory = null
        pendingScreen = null
        pendingTargetKey = null
        activePulseKey = null
    }
}

/**
 * Scrolls a LazyColumn to the exact item matching [targetKey] using [orderedScrollKeys] in order,
 * then briefly highlights that row.
 */
@Composable
internal fun HandleSettingsJumpIndexed(
    listState: LazyListState,
    orderedScrollKeys: List<String>,
    category: SettingsCategory? = null,
    screen: Screen? = null,
    scrollKeyOverrides: Map<String, String> = emptyMap(),
) {
    LaunchedEffect(SettingsJump.version, category, screen) {
        val target = SettingsJump.pendingTargetKey ?: return@LaunchedEffect
        val matches = when {
            screen != null -> SettingsJump.pendingScreen == screen
            category != null -> SettingsJump.pendingScreen == null && SettingsJump.pendingCategory == category
            else -> false
        }
        if (!matches) return@LaunchedEffect

        delay(120)
        val scrollKey = scrollKeyOverrides[target] ?: target
        val idx = orderedScrollKeys.indexOf(scrollKey)
        if (idx >= 0) {
            runCatching { listState.animateScrollToItem(idx) }
        }
        SettingsJump.activePulseKey = target
        delay(1800)
        if (SettingsJump.activePulseKey == target && SettingsJump.pendingTargetKey == target) {
            SettingsJump.clear()
        }
    }
}

/** Draws a smooth M3 primary pulse outline and subtle fill over the targeted setting row. */
@Composable
internal fun Modifier.settingsPulseHighlight(key: String?): Modifier {
    val active = key != null && SettingsJump.activePulseKey == key
    val cs = MaterialTheme.colorScheme
    val borderColor by animateColorAsState(
        targetValue = if (active) cs.primary else Color.Transparent,
        animationSpec = tween(durationMillis = if (active) 220 else 450),
        label = "settingsPulseBorder",
    )
    val fillColor by animateColorAsState(
        targetValue = if (active) cs.primaryContainer.copy(alpha = 0.28f) else Color.Transparent,
        animationSpec = tween(durationMillis = if (active) 220 else 450),
        label = "settingsPulseFill",
    )
    return this.drawWithContent {
        drawContent()
        if (borderColor.alpha > 0.01f || fillColor.alpha > 0.01f) {
            val radius = 16.dp.toPx()
            val strokePx = 2.dp.toPx()
            drawRoundRect(
                color = fillColor,
                cornerRadius = CornerRadius(radius, radius),
            )
            drawRoundRect(
                color = borderColor,
                cornerRadius = CornerRadius(radius, radius),
                style = Stroke(width = strokePx),
            )
        }
    }
}

/**
 * Builds an [AnnotatedString] highlighting exact normalized token matches (case- and accent-insensitive).
 */
internal fun highlightSearchText(
    text: String,
    rawQuery: String,
    highlightColor: Color,
    highlightBg: Color,
): AnnotatedString {
    val tokens = normalizeSearchText(rawQuery)
        .split(' ')
        .filter { it.length >= 2 }
        .distinct()
    if (tokens.isEmpty() || text.isEmpty()) return AnnotatedString(text)

    val normChars = StringBuilder()
    val normToOrig = mutableListOf<Int>()
    text.forEachIndexed { origIdx, ch ->
        val normCh = normalizeCharForMatch(ch)
        if (normCh != null) {
            normChars.append(normCh)
            normToOrig.add(origIdx)
        }
    }
    val norm = normChars.toString()
    if (norm.isEmpty()) return AnnotatedString(text)

    val ranges = mutableListOf<IntRange>()
    for (tok in tokens) {
        var start = 0
        while (start < norm.length) {
            val found = norm.indexOf(tok, startIndex = start)
            if (found < 0) break
            val origStart = normToOrig[found]
            val endNormIdx = (found + tok.length - 1).coerceAtMost(normToOrig.lastIndex)
            val origEnd = normToOrig[endNormIdx] + 1
            ranges.add(origStart until origEnd)
            start = found + tok.length
        }
    }
    if (ranges.isEmpty()) return AnnotatedString(text)

    return buildAnnotatedString {
        append(text)
        val merged = mergeRanges(ranges)
        for (r in merged) {
            addStyle(
                style = SpanStyle(
                    fontWeight = FontWeight.Bold,
                    color = highlightColor,
                    background = highlightBg,
                ),
                start = r.first.coerceIn(0, text.length),
                end = (r.last + 1).coerceIn(0, text.length),
            )
        }
    }
}

private fun mergeRanges(ranges: List<IntRange>): List<IntRange> {
    val sorted = ranges.sortedBy { it.first }
    val out = mutableListOf<IntRange>()
    for (r in sorted) {
        if (out.isEmpty() || r.first > out.last().last + 1) {
            out.add(r)
        } else {
            val last = out.removeAt(out.lastIndex)
            out.add(last.first..maxOf(last.last, r.last))
        }
    }
    return out
}

/** Rich search result card with highlighted query matches, live status pill, and optional inline Switch. */
@Composable
internal fun SettingsSearchResultRow(
    entry: SettingsSearchEntry,
    query: String,
    index: Int,
    count: Int,
    activity: MainActivity,
    toggleVersion: Int,
    onToggleFlipped: () -> Unit,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val isToggle = entry.toggle != null && entry.onToggle != null
    val checked = if (isToggle) {
        @Suppress("UNUSED_EXPRESSION") toggleVersion
        entry.toggle!!.invoke()
    } else false
    val statusText = if (!isToggle) {
        @Suppress("UNUSED_EXPRESSION") toggleVersion
        entry.status?.invoke()
    } else null

    Surface(
        onClick = onClick,
        shape = segmentShape(index, count),
        color = cs.surfaceContainerHighest.glassy,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 2.dp)
            .testTag("settings_search_result_$index"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 66.dp)
                .padding(start = 16.dp, end = if (isToggle) 12.dp else 16.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Badge(entry.category.icon, entry.category.badgeShape())
            Column(Modifier.weight(1f)) {
                Text(
                    text = highlightSearchText(
                        text = entry.title,
                        rawQuery = query,
                        highlightColor = cs.primary,
                        highlightBg = cs.primaryContainer.copy(alpha = 0.45f),
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = highlightSearchText(
                            text = entry.subtitle,
                            rawQuery = query,
                            highlightColor = cs.primary,
                            highlightBg = cs.primaryContainer.copy(alpha = 0.35f),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (!statusText.isNullOrBlank()) {
                        val (badgeBg, badgeFg) = primaryBadgeColors(cs)
                        Surface(
                            shape = CircleShape,
                            color = badgeBg,
                        ) {
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.labelSmall,
                                color = badgeFg,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.width(10.dp))
            if (isToggle) {
                Switch(
                    checked = checked,
                    onCheckedChange = { next ->
                        entry.onToggle!!.invoke(next, activity)
                        onToggleFlipped()
                    },
                    modifier = Modifier.testTag("settings_search_toggle_$index"),
                )
            } else {
                SettingsChevronRight(tint = cs.onSurfaceVariant)
            }
        }
    }
}

/** Friendly empty state shown when no Settings entries match the query, with a Clear button. */
@Composable
internal fun SettingsSearchEmptyState(
    query: String,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(rd(24.dp)),
        color = cs.surfaceContainerHighest.glassy,
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .testTag("settings_search_empty_state"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(contentAlignment = Alignment.Center) {
                MIcon(Sym.Search, null, Modifier.size(32.dp), tint = cs.onSurfaceVariant)
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = "No matching settings".t,
                style = MaterialTheme.typography.titleMedium,
                color = cs.onSurface,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "No results for “%s”".t(query.trim()),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(14.dp))
            FilledTonalButton(
                onClick = onClear,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("settings_search_empty_clear_button"),
            ) {
                Text("Clear search".t, maxLines = 1, softWrap = false)
            }
        }
    }
}
