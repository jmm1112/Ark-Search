@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import dev.vis.ark.BuildConfig
import dev.vis.ark.browser.Ai
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Downloads
import dev.vis.ark.browser.Engine
import dev.vis.ark.browser.Search
import dev.vis.ark.data.Prefs
import dev.vis.ark.data.Saved
import dev.vis.ark.data.Vault
import dev.vis.ark.security.AppLockController
import dev.vis.ark.sync.LocalSync
import dev.vis.ark.t

/** Top-level grouped categories on the reorganized Settings hub. */
enum class SettingsCategory(
    val id: String,
    val titleKey: String,
    val icon: String,
) {
    APPEARANCE("appearance", "Appearance", Sym.Palette),
    MENU_GESTURES("menu_gestures", "Menu & gestures", Sym.Dashboard),
    SEARCH("search", "Search", Sym.Search),
    AD_BLOCKER("ad_blocker", "Ad blocker", Sym.Shield),
    AI("ai", "AI", Sym.Bolt),
    PRIVACY_SECURITY("privacy_security", "Privacy & security", Sym.Lock),
    TABS_SITES("tabs_sites", "Tabs & sites", Sym.Tab),
    DOWNLOADS("downloads", "Download settings", Sym.Download),
    DATA_SYNC("data_sync", "Data & sync", Sym.Sync),
    ADVANCED_ABOUT("advanced_about", "Advanced & about", Sym.Settings),
}

internal fun SettingsCategory.badgeShape(): RoundedPolygon = when (this) {
    SettingsCategory.APPEARANCE -> MaterialShapes.Flower
    SettingsCategory.MENU_GESTURES -> MaterialShapes.Clover4Leaf
    SettingsCategory.SEARCH -> MaterialShapes.Cookie9Sided
    SettingsCategory.AD_BLOCKER -> MaterialShapes.Gem
    SettingsCategory.AI -> MaterialShapes.Circle
    SettingsCategory.PRIVACY_SECURITY -> MaterialShapes.Square
    SettingsCategory.TABS_SITES -> MaterialShapes.Cookie6Sided
    SettingsCategory.DOWNLOADS -> MaterialShapes.Cookie12Sided
    SettingsCategory.DATA_SYNC -> MaterialShapes.Clover8Leaf
    SettingsCategory.ADVANCED_ABOUT -> MaterialShapes.SoftBurst
}



/** Computes a live summary subtitle for each category card on the main Settings hub. */
internal fun settingsCategorySubtitle(
    category: SettingsCategory,
    adBlockOn: Boolean,
    savedCount: Int,
): String = when (category) {
    SettingsCategory.APPEARANCE -> "Theme, colours, icon & home".t
    SettingsCategory.MENU_GESTURES -> "Menu items, swipes & switcher".t
    SettingsCategory.SEARCH -> "${Search.engine.name} · " + if (Prefs.suggestions) "Suggestions on".t else "Suggestions off".t
    SettingsCategory.AD_BLOCKER -> when {
        Engine.adBlockInstalling.value -> "Setting up uBlock Origin…".t
        adBlockOn -> "uBlock Origin · Active".t
        else -> "uBlock Origin · Off".t
    }
    SettingsCategory.AI -> when {
        Prefs.aiHidden -> "Hidden".t
        Prefs.aiSummary == 0 -> "Off".t
        else -> "${Ai.provider.name} · " + if (Prefs.agentEnabled) "Agent on".t else "Summaries & research".t
    }
    SettingsCategory.PRIVACY_SECURITY -> when {
        Prefs.forget && Prefs.appLock -> "Forget on exit · App lock on".t
        Prefs.appLock -> "App lock on · HTTPS & tracking".t
        Prefs.forget -> "Forget on exit · HTTPS & tracking".t
        else -> "HTTPS, cookies, forget & app lock".t
    }
    SettingsCategory.TABS_SITES -> {
        val sleep = when (Prefs.sleepAfter) {
            0 -> "5 min".t
            1 -> "30 min".t
            2 -> "2 hours".t
            else -> "No sleep".t
        }
        "$sleep · " + "Site & tab controls".t
    }
    SettingsCategory.DOWNLOADS -> {
        val count = Downloads.all().size
        if (count > 0) {
            "%s files".t(count) + " · " + "Speed & connections".t
        } else {
            "Speed & connections".t + " · " + "Media & extractors".t
        }
    }
    SettingsCategory.DATA_SYNC -> {
        val peers = LocalSync.pairedDevices.size
        if (peers > 0) {
            "$savedCount " + "saved".t + " · " + "%d synced devices".t(peers)
        } else {
            "Bookmarks, history, sync & backup".t
        }
    }
    SettingsCategory.ADVANCED_ABOUT -> "Ark %s · Tools & updates".t(BuildConfig.VERSION_NAME)
}

/** Pill-shaped sticky search bar for the top of the Settings hub. */
@Composable
internal fun SettingsSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit = {},
    placeholder: String = "Search settings".t,
    useGlassy: Boolean = false,
    inputTestTag: String = "settings_search_input",
    clearTestTag: String = "settings_search_clear_button",
    onFocusChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var focused by remember { mutableStateOf(false) }
    val borderColor by animateColorAsState(
        targetValue = if (focused) cs.primary.copy(alpha = 0.7f) else Color.Transparent,
        animationSpec = tween(180),
        label = "settingsSearchBorder",
    )
    Surface(
        shape = CircleShape,
        color = if (useGlassy) cs.surfaceContainerHigh.glassy else cs.surfaceContainerHigh,
        border = if (borderColor.alpha > 0.01f) BorderStroke(1.5.dp, borderColor) else null,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = if (query.isNotEmpty()) 4.dp else 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MIcon(
                Sym.Search,
                null,
                Modifier.size(20.dp),
                tint = if (focused) cs.primary else cs.onSurfaceVariant,
            )
            Spacer(Modifier.width(12.dp))
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = cs.onSurface),
                cursorBrush = SolidColor(cs.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        onSubmit()
                        keyboard?.hide()
                        focusManager.clearFocus()
                    },
                ),
                decorationBox = { inner ->
                    if (query.isEmpty()) {
                        Text(
                            placeholder,
                            style = MaterialTheme.typography.bodyLarge,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    inner()
                },
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 14.dp)
                    .onFocusChanged {
                        focused = it.isFocused
                        onFocusChange(it.isFocused)
                    }
                    .testTag(inputTestTag),
            )
            if (query.isNotEmpty()) {
                IconButton(
                    onClick = { onQueryChange("") },
                    modifier = Modifier.testTag(clearTestTag),
                ) {
                    MIcon(Sym.Close, "Clear search".t, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
                }
            }
        }
    }
}

/** Expressive clickable category card on the Settings hub. */
@Composable
internal fun SettingsHubCard(
    category: SettingsCategory,
    subtitle: String,
    index: Int,
    count: Int,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = segmentShape(index, count),
        color = cs.surfaceContainerHighest.glassy,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 2.dp)
            .testTag("settings_category_${category.id}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 68.dp)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Badge(category.icon, category.badgeShape(), badgeSlot = category.ordinal)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    category.titleKey.t,
                    style = MaterialTheme.typography.titleMedium,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(12.dp))
            SettingsChevronRight(tint = cs.onSurfaceVariant)
        }
    }
}

/** Crisp trailing right chevron drawn cleanly in Compose Canvas so it stays uniform across fonts. */
@Composable
internal fun SettingsChevronRight(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(18.dp)) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.36f, h * 0.24f)
            lineTo(w * 0.64f, h * 0.5f)
            lineTo(w * 0.36f, h * 0.76f)
        }
        drawPath(
            path = path,
            color = tint,
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/** Live helper to compute saved items count safely for the Data & sync card subtitle. */
internal fun currentSavedCount(): Int {
    Saved.load()
    return Saved.list.size + Vault.logins.size
}
