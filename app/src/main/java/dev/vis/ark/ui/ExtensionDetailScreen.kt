package dev.vis.ark.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.vis.ark.browser.AddonActions
import dev.vis.ark.browser.Addons
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Engine
import dev.vis.ark.data.Prefs
import dev.vis.ark.sync.LocalSync
import dev.vis.ark.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import java.net.URI

internal data class AddonRiskPalette(
    val accent: Color,
    val pillBg: Color,
    val pillFg: Color,
    val heroTint: Color,
    val trackInactive: Color,
)

@Composable
internal fun resolveAddonRiskPalette(
    risk: Addons.RiskLevel,
    cs: ColorScheme = MaterialTheme.colorScheme,
): AddonRiskPalette {
    val dark = cs.surface.luminance() < 0.35f
    return when (risk) {
        Addons.RiskLevel.BROAD -> {
            val accent = if (dark) Color(0xFFFF8A80) else Color(0xFFB3261E)
            AddonRiskPalette(
                accent = accent,
                pillBg = if (dark) Color(0xFF4F1D1B) else Color(0xFFF9DEDC),
                pillFg = if (dark) Color(0xFFFFDAD6) else Color(0xFF8C1D18),
                heroTint = if (dark) Color(0xFF2B1B1B) else Color(0xFFF5E6E4),
                trackInactive = accent.copy(alpha = 0.22f),
            )
        }
        Addons.RiskLevel.MODERATE -> {
            val accent = if (dark) Color(0xFFFFCC80) else Color(0xFF9A5B00)
            AddonRiskPalette(
                accent = accent,
                pillBg = if (dark) Color(0xFF463010) else Color(0xFFFCE9C5),
                pillFg = if (dark) Color(0xFFFFE5B4) else Color(0xFF6B3E00),
                heroTint = if (dark) Color(0xFF292218) else Color(0xFFF6ECDD),
                trackInactive = accent.copy(alpha = 0.22f),
            )
        }
        Addons.RiskLevel.LIMITED -> {
            val accent = if (dark) Color(0xFF81C995) else Color(0xFF1E6E3E)
            AddonRiskPalette(
                accent = accent,
                pillBg = if (dark) Color(0xFF173824) else Color(0xFFD6F0DD),
                pillFg = if (dark) Color(0xFFC2F0CD) else Color(0xFF13502B),
                heroTint = if (dark) Color(0xFF19261E) else Color(0xFFE4F0E7),
                trackInactive = accent.copy(alpha = 0.22f),
            )
        }
    }
}

internal fun permissionSymbol(icon: Addons.PermissionIcon): String = when (icon) {
    Addons.PermissionIcon.GLOBE -> Sym.Public
    Addons.PermissionIcon.LOCK -> Sym.Lock
    Addons.PermissionIcon.EYE -> Sym.Visibility
    Addons.PermissionIcon.HISTORY -> Sym.History
    Addons.PermissionIcon.BOOKMARK -> Sym.Bookmark
    Addons.PermissionIcon.DOWNLOAD -> Sym.Download
    Addons.PermissionIcon.COOKIE -> Sym.Shield
    Addons.PermissionIcon.CLIPBOARD -> Sym.ContentPaste
    Addons.PermissionIcon.LOCATION -> Sym.LocationOn
    Addons.PermissionIcon.NOTIFICATION -> Sym.Notifications
    Addons.PermissionIcon.APPS -> Sym.Apps
    Addons.PermissionIcon.SHIELD -> Sym.Shield
    Addons.PermissionIcon.ROUTE -> Sym.Link
    Addons.PermissionIcon.STORAGE -> Sym.FolderOpen
    Addons.PermissionIcon.TAB -> Sym.Tab
    Addons.PermissionIcon.SCHEDULE -> Sym.Schedule
    Addons.PermissionIcon.EXTENSION -> Sym.Extension
}

@Composable
internal fun AddonRiskPill(
    risk: Addons.RiskLevel,
    label: String,
    modifier: Modifier = Modifier,
) {
    val palette = resolveAddonRiskPalette(risk)
    Surface(
        shape = CircleShape,
        color = palette.pillBg,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(palette.accent),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = palette.pillFg,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun ArkAddonSwitch(
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        thumbContent = if (checked) {
            {
                MIcon(
                    Sym.Check,
                    contentDescription = null,
                    modifier = Modifier.size(SwitchDefaults.IconSize),
                )
            }
        } else {
            null
        },
        modifier = modifier,
    )
}

internal fun shortHostLabel(url: String): String {
    return runCatching {
        val u = URI(url)
        val host = u.host?.removePrefix("www.").orEmpty()
        val path = u.path?.trimEnd('/').orEmpty()
        if (host.isEmpty()) url else if (path.isNotEmpty() && path != "/") host + path else host
    }.getOrDefault(url)
}

@Composable
internal fun ExtensionDetailScreen(
    extensionId: String,
    onBack: () -> Unit,
    onOpenTab: () -> Unit,
    handleBack: Boolean = true,
) {
    val ext = Engine.extensions.firstOrNull { it.id == extensionId }
    if (ext == null) {
        LaunchedEffect(extensionId) { onBack() }
        return
    }
    val cs = MaterialTheme.colorScheme
    val md = ext.metaData
    val ctrl = Engine.runtime.webExtensionController
    val report = remember(ext.id, md.requiredPermissions, md.requiredOrigins) {
        Addons.inspectPermissions(md.requiredPermissions.toList(), md.requiredOrigins.toList())
    }
    val riskPalette = resolveAddonRiskPalette(report.riskLevel, cs)

    var amoMeta by remember(ext.id) { mutableStateOf<Addons.Found?>(null) }
    LaunchedEffect(ext.id) {
        if (Engine.isSyncableAddonGuid(ext.id)) {
            amoMeta = runCatching {
                withContext(Dispatchers.IO) { Addons.lookupByGuidBlocking(ext.id) }
            }.getOrNull()
        }
    }

    val name = md.name?.takeIf { it.isNotBlank() } ?: ext.id
    val creator = md.creatorName?.takeIf { it.isNotBlank() } ?: amoMeta?.creator
    val description = md.description?.takeIf { it.isNotBlank() } ?: amoMeta?.summary
    val panelButton = AddonActions.buttonOf(ext, Browser.current)?.takeIf { it.action.enabled != false }

    val settingsRows = remember(panelButton != null, md.optionsPageUrl, Prefs.showAddonsInMenu) {
        buildList {
            if (panelButton != null) add("open_panel")
            add("private")
            add("show_in_menu")
            if (!md.optionsPageUrl.isNullOrBlank()) add("options")
            add("update")
        }
    }

    val homepageUrl = amoMeta?.homepage?.takeIf { it.isNotBlank() }
    val amoPageUrl = amoMeta?.page?.takeIf { it.startsWith("https://") }
    val aboutRows = remember(ext.id, md.version, homepageUrl, amoPageUrl) {
        buildList {
            add("version")
            add("id")
            add("source")
            if (homepageUrl != null) add("homepage")
            if (amoPageUrl != null) add("addon_page")
        }
    }

    FullScreen(
        title = name,
        onBack = onBack,
        handleBack = handleBack,
    ) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 40.dp),
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
        ) {
            // 1. Tinted Ark hero status card with inset Enabled switch
            item(key = "detail_hero") {
                Surface(
                    shape = RoundedCornerShape(rd(32.dp)),
                    color = cs.surfaceContainerHigh.glassy,
                    modifier = Modifier.fillMaxWidth().testTag("addon_detail_hero"),
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    listOf(riskPalette.accent.copy(alpha = 0.18f), Color.Transparent),
                                ),
                            )
                            .padding(18.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                shape = RoundedCornerShape(rd(18.dp)),
                                color = cs.surface,
                                modifier = Modifier
                                    .size(60.dp)
                                    .graphicsLayer { alpha = if (md.enabled) 1f else 0.55f },
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    AddonIcon(md.icon, 40.dp)
                                }
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = name,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = cs.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(2.dp))
                                val metaLine = buildString {
                                    append("v${md.version}")
                                    if (!creator.isNullOrBlank()) append(" · " + "by %s".t(creator))
                                }
                                Text(
                                    text = metaLine,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(8.dp))
                                AddonRiskPill(report.riskLevel, report.headline)
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        Surface(
                            shape = RoundedCornerShape(rd(20.dp)),
                            color = cs.surface.glassy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(rd(20.dp)))
                                .toggleable(
                                    value = md.enabled,
                                    role = Role.Switch,
                                ) { on ->
                                    toggleExtensionEnabled(ctrl, ext, on)
                                }
                                .testTag("addon_detail_enabled_toggle"),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 64.dp)
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = if (md.enabled) "Enabled".t else "Off".t,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = cs.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = if (md.enabled) "Running in your tabs".t else "Turned off".t,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                ArkAddonSwitch(checked = md.enabled, onCheckedChange = null)
                            }
                        }
                    }
                }
            }

            // 2. Description card
            if (!description.isNullOrBlank()) {
                item(key = "detail_description") {
                    Surface(
                        shape = RoundedCornerShape(rd(22.dp)),
                        color = cs.surfaceContainerHighest.glassy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                    ) {
                        Text(
                            text = description,
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurface,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                        )
                    }
                }
            }

            // 3. What it can access card with 3-segment risk meter
            item(key = "detail_permissions_label") {
                SectionLabel("What it can access".t)
            }
            item(key = "detail_permissions") {
                Surface(
                    shape = RoundedCornerShape(rd(26.dp)),
                    color = cs.surfaceContainerHighest.glassy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(18.dp)) {
                        val filledSegments = when (report.riskLevel) {
                            Addons.RiskLevel.LIMITED -> 1
                            Addons.RiskLevel.MODERATE -> 2
                            Addons.RiskLevel.BROAD -> 3
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (seg in 1..3) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(5.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (seg <= filledSegments) riskPalette.accent
                                            else riskPalette.trackInactive,
                                        ),
                                )
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = report.headline,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = riskPalette.accent,
                            modifier = Modifier.semantics { heading() },
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = report.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                        if (report.items.isEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            Text(
                                text = "It doesn't ask for any special permissions.".t,
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurface,
                            )
                        } else {
                            Spacer(Modifier.height(14.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                report.items.forEach { info ->
                                    val rowPalette = resolveAddonRiskPalette(info.risk, cs)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .clip(CircleShape)
                                                .background(rowPalette.pillBg),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            MIcon(
                                                name = permissionSymbol(info.icon),
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                                tint = rowPalette.accent,
                                            )
                                        }
                                        Spacer(Modifier.width(12.dp))
                                        Text(
                                            text = info.label,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = cs.onSurface,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 4. Settings grouped card (actions & toggles only — zero duplicates with About)
            item(key = "detail_settings_label") {
                SectionLabel("Settings".t)
            }
            settingsRows.forEachIndexed { idx, rowKey ->
                item(key = "detail_setting_$rowKey") {
                    val shape = segmentShape(idx, settingsRows.size)
                    when (rowKey) {
                        "open_panel" -> DetailActionRow(
                            icon = Sym.OpenInBrowser,
                            title = "Open panel".t,
                            subtitle = "Open this add-on's toolbar popup".t,
                            shape = shape,
                            trailingIcon = Sym.ArrowForward,
                            testTag = "addon_open_panel_button",
                            onClick = {
                                onOpenTab()
                                panelButton?.run()
                            },
                        )
                        "private" -> DetailToggleRow(
                            icon = Sym.Incognito,
                            title = "Run in private tabs".t,
                            subtitle = "Let this add-on run while browsing privately".t,
                            checked = md.allowedInPrivateBrowsing,
                            enabled = true,
                            shape = shape,
                            testTag = "addon_detail_private_toggle",
                            onCheckedChange = { on ->
                                ctrl.setAllowedInPrivateBrowsing(ext, on).accept {
                                    if (Engine.isSyncableAddonGuid(ext.id)) {
                                        Prefs.touchAddon(ext.id)
                                        LocalSync.addonsChanged()
                                    }
                                    Engine.refreshExtensions()
                                }
                            },
                        )
                        "show_in_menu" -> {
                            val showInMenu = Prefs.isAddonShownInMenu(ext.id)
                            DetailToggleRow(
                                icon = Sym.Apps,
                                title = "Show in menu".t,
                                subtitle = if (Prefs.showAddonsInMenu) {
                                    "Show this add-on's button in the menu".t
                                } else {
                                    "Turn on Show add-ons in menu first".t
                                },
                                checked = showInMenu,
                                enabled = Prefs.showAddonsInMenu,
                                shape = shape,
                                testTag = "addon_detail_show_in_menu_toggle",
                                onCheckedChange = { on -> Prefs.setAddonShownInMenu(ext.id, on) },
                            )
                        }
                        "options" -> DetailActionRow(
                            icon = Sym.Settings,
                            title = "Extension settings".t,
                            subtitle = "Open the options page this add-on provides".t,
                            shape = shape,
                            trailingIcon = Sym.ArrowForward,
                            testTag = "addon_detail_options_button",
                            onClick = {
                                md.optionsPageUrl?.let { Browser.newTab(it) }
                                onOpenTab()
                            },
                        )
                        "update" -> DetailActionRow(
                            icon = Sym.Refresh,
                            title = "Check for updates".t,
                            subtitle = "Installed version %s".t(md.version),
                            shape = shape,
                            trailingIcon = null,
                            testTag = "addon_detail_update_button",
                            onClick = {
                                ctrl.update(ext).accept(
                                    { updated ->
                                        Engine.refreshExtensions()
                                        Browser.host?.snack(
                                            if (updated == null) "%s is up to date".t(name)
                                            else "%s updated".t(name),
                                        )
                                    },
                                    { Browser.host?.snack("Couldn't check for updates".t) },
                                )
                            },
                        )
                    }
                }
            }

            // 5. About grouped card (single non-duplicated block)
            item(key = "detail_about_label") {
                SectionLabel("About".t)
            }
            aboutRows.forEachIndexed { idx, rowKey ->
                item(key = "detail_about_$rowKey") {
                    val shape = segmentShape(idx, aboutRows.size)
                    when (rowKey) {
                        "version" -> DetailInfoRow("Version".t, md.version ?: "-", shape)
                        "id" -> DetailInfoRow("ID".t, ext.id, shape)
                        "source" -> DetailInfoRow(
                            "Source".t,
                            if (amoMeta != null) "addons.mozilla.org"
                            else "Installed on device".t,
                            shape,
                        )
                        "homepage" -> DetailLinkRow(
                            icon = Sym.Public,
                            title = "Homepage".t,
                            subtitle = shortHostLabel(homepageUrl!!),
                            shape = shape,
                            onClick = {
                                Browser.newTab(homepageUrl)
                                onOpenTab()
                            },
                        )
                        "addon_page" -> DetailLinkRow(
                            icon = Sym.Extension,
                            title = "Add-on page".t,
                            subtitle = "View on addons.mozilla.org".t,
                            shape = shape,
                            onClick = {
                                Browser.newTab(amoPageUrl!!)
                                onOpenTab()
                            },
                        )
                    }
                }
            }

            // 6. Destructive Remove pill button
            item(key = "detail_remove") {
                Spacer(Modifier.height(22.dp))
                val removeBg = if (cs.surface.luminance() < 0.35f) cs.errorContainer else cs.errorContainer.copy(alpha = 0.72f)
                val removeFg = cs.onErrorContainer
                Surface(
                    onClick = {
                        val guid = ext.id
                        ctrl.uninstall(ext).accept {
                            if (Engine.isSyncableAddonGuid(guid)) {
                                Prefs.removeAddonMeta(guid)
                                LocalSync.addonRemoved(guid)
                            }
                            if (guid == Engine.DARK_ID) {
                                Engine.onDarkReaderRemoved()
                            }
                            Engine.refreshExtensions()
                        }
                        onBack()
                    },
                    shape = CircleShape,
                    color = removeBg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .testTag("addon_detail_remove_button"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MIcon(Sym.Delete, contentDescription = null, modifier = Modifier.size(20.dp), tint = removeFg)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Remove extension".t,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = removeFg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailToggleRow(
    icon: String,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    shape: androidx.compose.ui.graphics.Shape,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val fg = if (enabled) cs.onSurface else cs.onSurface.copy(alpha = 0.42f)
    val subFg = if (enabled) cs.onSurfaceVariant else cs.onSurfaceVariant.copy(alpha = 0.42f)
    Surface(
        shape = shape,
        color = cs.surfaceContainerHighest.glassy,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 2.dp)
            .clip(shape)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .testTag(testTag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MIcon(icon, contentDescription = null, modifier = Modifier.size(22.dp), tint = if (enabled) cs.primary else fg)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = fg, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = subFg, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(12.dp))
            ArkAddonSwitch(checked = checked, enabled = enabled, onCheckedChange = null)
        }
    }
}

@Composable
private fun DetailActionRow(
    icon: String,
    title: String,
    subtitle: String,
    shape: androidx.compose.ui.graphics.Shape,
    trailingIcon: String?,
    testTag: String,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = shape,
        color = cs.surfaceContainerHighest.glassy,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 2.dp)
            .testTag(testTag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MIcon(icon, contentDescription = null, modifier = Modifier.size(22.dp), tint = cs.primary)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = cs.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (trailingIcon != null) {
                Spacer(Modifier.width(8.dp))
                MIcon(trailingIcon, contentDescription = null, modifier = Modifier.size(18.dp), tint = cs.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun DetailInfoRow(
    label: String,
    value: String,
    shape: androidx.compose.ui.graphics.Shape,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = shape,
        color = cs.surfaceContainerHighest.glassy,
        modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 140.dp),
            )
            Spacer(Modifier.width(16.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = cs.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun DetailLinkRow(
    icon: String,
    title: String,
    subtitle: String,
    shape: androidx.compose.ui.graphics.Shape,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = shape,
        color = cs.surfaceContainerHighest.glassy,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 2.dp)
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 60.dp)
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MIcon(icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = cs.primary)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(8.dp))
            MIcon(Sym.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp), tint = cs.onSurfaceVariant)
        }
    }
}

internal fun toggleExtensionEnabled(
    ctrl: WebExtensionController,
    ext: WebExtension,
    on: Boolean,
) {
    (if (on) ctrl.enable(ext, WebExtensionController.EnableSource.USER)
    else ctrl.disable(ext, WebExtensionController.EnableSource.USER))
        .accept {
            if (Engine.isSyncableAddonGuid(ext.id)) {
                Prefs.touchAddon(ext.id)
                LocalSync.addonsChanged()
            }
            if (ext.id == Engine.DARK_ID) {
                Engine.onDarkReaderManualToggle(on)
            }
            Engine.refreshExtensions()
        }
}
