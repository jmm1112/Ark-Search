@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package dev.vis.ark.ui

import android.content.ClipData
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Downloads
import dev.vis.ark.browser.Engine
import dev.vis.ark.browser.Tab
import dev.vis.ark.browser.Req
import dev.vis.ark.t
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.StorageController
import java.text.DateFormat
import java.util.Locale

// ======================================================================= Site settings

private fun permName(p: Int) = when (p) {
    PermissionDelegate.PERMISSION_GEOLOCATION -> "Location".t
    PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION -> "Notifications".t
    PermissionDelegate.PERMISSION_PERSISTENT_STORAGE -> "Persistent storage".t
    PermissionDelegate.PERMISSION_XR -> "VR / AR".t
    PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE -> "Autoplay (muted)".t
    PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE -> "Autoplay (sound)".t
    PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS -> "Protected content (DRM)".t
    PermissionDelegate.PERMISSION_TRACKING -> "Tracking protection exception".t
    PermissionDelegate.PERMISSION_STORAGE_ACCESS -> "Third-party cookies".t
    PermissionDelegate.PERMISSION_LOCAL_DEVICE_ACCESS -> "Local device access".t
    PermissionDelegate.PERMISSION_LOCAL_NETWORK_ACCESS -> "Local network access".t
    else -> "Permission %s".t(p)
}

@Composable
fun SiteSettingsContent(tab: Tab, onDone: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    var perms by remember { mutableStateOf<List<PermissionDelegate.ContentPermission>>(emptyList()) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(tab.url, refresh) {
        Engine.runtime.storageController.getPermissions(tab.url, tab.private).accept { perms = it?.filter { p -> p.permission != PermissionDelegate.PERMISSION_TRACKING } ?: emptyList() }
    }
    val sec = tab.security
    Column(Modifier.heightIn(max = 640.dp).verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Favicon(tab.favicon, tab.host, 52.dp, shape = MaterialShapes.Cookie9Sided.toShape(), container = cs.primaryContainer)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(tab.host.ifBlank { "This page".t }, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(tab.url, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(16.dp))

        // Connection
        val secure = tab.isSecure
        InfoBlock(
            if (secure) Sym.Lock else Sym.LockOpen,
            if (secure) "Connection is secure".t else "Connection is not secure".t,
            if (secure) {
                val cert = sec?.certificate
                listOfNotNull(
                    cert?.issuerX500Principal?.name?.let { n -> Regex("O=([^,]+)").find(n)?.groupValues?.get(1)?.let { "Verified by %s".t(it) } },
                    cert?.notAfter?.let { "Certificate valid until %s".t(DateFormat.getDateInstance().format(it)) },
                    if (sec?.securityMode == GeckoSession.ProgressDelegate.SecurityInformation.SECURITY_MODE_VERIFIED) "Extended validation".t else null,
                    if ((sec?.mixedModeActive ?: 0) == GeckoSession.ProgressDelegate.SecurityInformation.CONTENT_LOADED) "Some insecure content loaded".t else null,
                ).joinToString("\n")
            } else "Information you send to this site could be seen by others.".t,
            tint = if (secure) cs.primary else cs.error, index = 0, count = 3,
        )
        InfoBlock(
            Sym.Shield,
            if (tab.blockedCount > 0) "%s trackers blocked".t(tab.blockedCount) else "No trackers blocked".t,
            if (tab.blockedHosts.isNotEmpty()) tab.blockedHosts.take(10).joinToString(", ") else if (tab.trackingProtection) "Enhanced Tracking Protection is on for this tab.".t else "Enhanced Tracking Protection is off for this tab.".t,
            tint = cs.tertiary, index = 1, count = 3,
        )
        val ubo = Engine.adBlocker
        val uboEnabled = ubo?.metaData?.enabled == true
        val uboInstalling = Engine.adBlockInstalling.value
        val adBlockCtx = androidx.compose.ui.platform.LocalContext.current
        Surface(
            shape = segmentShape(2, 3),
            color = cs.surfaceContainerHighest.glassy,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 2.dp)
                .clip(segmentShape(2, 3))
                .testTag("site_settings_adblock_row")
                .clickable(enabled = !uboInstalling) {
                    if (uboEnabled && ubo != null) {
                        val btn = dev.vis.ark.browser.AddonActions.buttonOf(ubo, tab)
                        if (btn != null) {
                            onDone()
                            btn.run()
                        }
                    } else {
                        Engine.setAdBlock(adBlockCtx, true)
                    }
                },
        ) {
            Row(
                Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MIcon(
                    Sym.Shield,
                    null,
                    tint = if (uboEnabled) cs.primary else cs.onSurfaceVariant,
                    modifier = Modifier.size(24.dp),
                )
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            uboInstalling -> "Setting up uBlock Origin…".t
                            uboEnabled -> "Ad blocker on".t
                            else -> "Ad blocker off".t
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        when {
                            uboInstalling -> "Setting up uBlock Origin…".t
                            uboEnabled -> "Tap to pause on this site, pick elements or open uBlock Origin".t
                            else -> "Tap to turn on uBlock Origin".t
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
                if (uboEnabled && ubo != null && dev.vis.ark.browser.AddonActions.buttonOf(ubo, tab) != null) {
                    Spacer(Modifier.width(8.dp))
                    MIcon(
                        Sym.OpenInNew,
                        null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        SectionLabel("Permissions".t)
        if (perms.isEmpty()) Text("This site hasn't asked for any permissions.".t, color = cs.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
        perms.forEachIndexed { i, p ->
            Surface(shape = segmentShape(i, perms.size), color = cs.surfaceContainerHighest.glassy, modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(permName(p.permission), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val permChoices = listOf(
                        PermissionDelegate.ContentPermission.VALUE_PROMPT to "Ask".t,
                        PermissionDelegate.ContentPermission.VALUE_ALLOW to "Allow".t,
                        PermissionDelegate.ContentPermission.VALUE_DENY to "Block".t,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                    ) {
                        permChoices.forEachIndexed { idx, (stateVal, label) ->
                            ToggleButton(
                                checked = p.value == stateVal,
                                onCheckedChange = {
                                    Engine.runtime.storageController.setPermission(p, stateVal)
                                    refresh++
                                },
                                colors = arkGlassToggleButtonColors(),
                                shapes = when (idx) {
                                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                    permChoices.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                },
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            ) {
                                FitText(label)
                            }
                        }
                    }
                }
            }
        }

        val site = dev.vis.ark.browser.Fire.siteOf(tab.url)
        if (dev.vis.ark.data.Prefs.forget && !tab.private && site.isNotBlank()) {
            SectionLabel("Fire mode".t)
            val proof = site in dev.vis.ark.data.Prefs.fireproof
            ToggleRow(
                "Fireproof %s".t(site), proof, 0, 1,
                if (proof) "Stays signed in when Ark forgets everything else".t else "Will be erased, and signed out, when Ark closes".t,
            ) { on ->
                if (on) dev.vis.ark.data.Prefs.setFireproof(site, true)
                else Browser.push(Req.Confirm("Stop fireproofing %s?".t(site), "You'll be signed out of %s, and its data erased, the next time Ark closes.".t(site), "Remove".t) {
                    dev.vis.ark.data.Prefs.setFireproof(site, false)
                })
            }
        }

        val routingHost = tab.host.ifBlank { site }
        if (routingHost.isNotBlank() && (tab.url.startsWith("http://", true) || tab.url.startsWith("https://", true))) {
            dev.vis.ark.data.Spaces.load()
            @Suppress("UNUSED_VARIABLE") val rulesChanged = dev.vis.ark.data.DomainRules.version.intValue
            val spaces = dev.vis.ark.data.Spaces.list
            val currentRule = dev.vis.ark.data.DomainRules.codeFor(routingHost)
            val showAwake = !tab.private && site.isNotBlank()
            val showLoadImages = dev.vis.ark.net.DataSaver.isActive && !dev.vis.ark.net.DataSaver.isHostAllowedOnce(tab.url, tab.private)
            val rows = (if (showAwake) 1 else 0) + (if (showLoadImages) 1 else 0) + 1
            var nextRowIdx = 0
            SectionLabel("This site".t)
            if (showAwake) {
                ToggleRow(
                    "Keep %s awake".t(site), dev.vis.ark.data.Prefs.isAwake(site), nextRowIdx++, rows,
                    "Its tabs are never put to sleep, so it stays live in the background (chat, music, a dashboard). Uses more memory.".t,
                ) { on -> dev.vis.ark.data.Prefs.setAwake(site, on) }
            }
            if (showLoadImages) {
                ClickRow(
                    title = "Load images once".t,
                    subtitle = "Data saver is active · allow images for this session".t,
                    index = nextRowIdx++,
                    count = rows,
                    modifier = Modifier.testTag("site_settings_load_images_once_row"),
                ) {
                    dev.vis.ark.net.DataSaver.allowHostOnce(tab.url, tab.private)
                    val s = tab.session
                    if (s != null) {
                        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                            if (tab.session === s) s.reload()
                        }, 80L)
                    }
                    onDone()
                }
            }
            var routeMenu by remember { mutableStateOf(false) }
            val routeLabel = when {
                currentRule == dev.vis.ark.data.DomainRules.CODE_PRIVATE -> "Always open in Private tab".t
                currentRule > 0 -> spaces.firstOrNull { it.id == currentRule }?.let { sp ->
                    if (sp.emoji.isNotBlank()) "${sp.emoji} ${sp.name}" else sp.name
                } ?: "Default".t
                else -> "Default".t
            }
            Box {
                ClickRow(
                    title = "Open %s in".t(dev.vis.ark.data.DomainRules.normalizeHost(routingHost)),
                    subtitle = routeLabel,
                    index = nextRowIdx++,
                    count = rows,
                    modifier = Modifier.testTag("site_settings_domain_rule_row"),
                ) { routeMenu = true }
                ArkDropdownMenu(
                    expanded = routeMenu,
                    onDismissRequest = { routeMenu = false },
                    properties = arkPopupProperties(),
                ) {
                    DropdownMenuItem(
                        text = { Text("Default".t) },
                        trailingIcon = if (currentRule == dev.vis.ark.data.DomainRules.CODE_DEFAULT) ({ MIcon(Sym.Check, null, tint = cs.primary) }) else null,
                        onClick = {
                            dev.vis.ark.data.DomainRules.set(routingHost, dev.vis.ark.data.DomainRules.CODE_DEFAULT)
                            routeMenu = false
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Always open in Private tab".t) },
                        leadingIcon = { MIcon(Sym.VisibilityOff, null) },
                        trailingIcon = if (currentRule == dev.vis.ark.data.DomainRules.CODE_PRIVATE) ({ MIcon(Sym.Check, null, tint = cs.primary) }) else null,
                        onClick = {
                            dev.vis.ark.data.DomainRules.set(routingHost, dev.vis.ark.data.DomainRules.CODE_PRIVATE)
                            routeMenu = false
                        },
                    )
                    spaces.forEach { sp ->
                        val title = if (sp.emoji.isNotBlank()) "${sp.emoji} ${sp.name}" else sp.name
                        DropdownMenuItem(
                            text = { Text(title) },
                            leadingIcon = {
                                Box(Modifier.size(12.dp).clip(CircleShape).background(androidx.compose.ui.graphics.Color(sp.color)))
                            },
                            trailingIcon = if (currentRule == sp.id) ({ MIcon(Sym.Check, null, tint = cs.primary) }) else null,
                            onClick = {
                                dev.vis.ark.data.DomainRules.set(routingHost, sp.id)
                                routeMenu = false
                            },
                        )
                    }
                }
            }
        }

        val focusOpts = dev.vis.ark.data.SiteFocus.optionsFor(site)
        if (focusOpts.isNotEmpty()) {
            SectionLabel("Distractions".t)
            focusOpts.forEachIndexed { i, opt ->
                ToggleRow(
                    opt.label(),
                    dev.vis.ark.data.SiteFocus.isOn(opt),
                    i,
                    focusOpts.size,
                ) { on ->
                    dev.vis.ark.data.SiteFocus.set(opt, on)
                    Engine.pushCurtain()
                    tab.session?.reload()
                }
            }
        }

        if (routingHost.isNotBlank() && (tab.url.startsWith("http://", true) || tab.url.startsWith("https://", true))) {
            @Suppress("UNUSED_VARIABLE") val timerVer = dev.vis.ark.data.SiteTimers.version.intValue
            val timerHost = dev.vis.ark.data.SiteTimers.normalizeHost(routingHost)
            val currentLimit = dev.vis.ark.data.SiteTimers.limitMinutes(timerHost)
            val usedSec = dev.vis.ark.data.SiteTimers.usedSeconds(timerHost)
            SectionLabel("Focus timer".t)
            SiteTimerPickerRow(
                host = timerHost,
                currentMinutes = currentLimit,
                usedSeconds = usedSec,
                modifier = Modifier.testTag("site_settings_timer_card"),
                onSelect = { mins ->
                    dev.vis.ark.data.SiteTimers.setLimit(timerHost, mins)
                    Browser.host?.snack(
                        if (mins > 0) "Daily limit set to %s for %s".t(
                            dev.vis.ark.data.SiteTimers.formatDuration(mins * 60),
                            timerHost,
                        )
                        else "Focus timer turned off for %s".t(timerHost),
                    )
                },
            )

            // Expandable Cookies & site storage viewer
            var showStorage by remember { mutableStateOf(false) }
            var storageLoading by remember { mutableStateOf(false) }
            var revealValues by remember { mutableStateOf(false) }
            var cookiesList by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
            var lsKeys by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
            var ssKeys by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
            val storageScope = rememberCoroutineScope()

            fun loadStorage() {
                storageLoading = true
                storageScope.launch {
                    val res = tab.requestPort("siteStorage", timeoutMs = 3_000L)
                    cookiesList = buildList {
                        val arr = res?.optJSONArray("cookies")
                        if (arr != null) for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            add(o.optString("name") to o.optString("value"))
                        }
                    }
                    lsKeys = buildList {
                        val arr = res?.optJSONArray("localStorage")
                        if (arr != null) for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            add(o.optString("key") to o.optInt("size", 0))
                        }
                    }
                    ssKeys = buildList {
                        val arr = res?.optJSONArray("sessionStorage")
                        if (arr != null) for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            add(o.optString("key") to o.optInt("size", 0))
                        }
                    }
                    storageLoading = false
                }
            }

            SectionLabel("Cookies & storage".t)
            Surface(
                onClick = {
                    showStorage = !showStorage
                    if (showStorage) loadStorage()
                },
                shape = RoundedCornerShape(rd(20.dp)),
                color = cs.surfaceContainerHighest.glassy,
                modifier = Modifier.fillMaxWidth().testTag("site_settings_cookies_card"),
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MIcon(Sym.Code, null, Modifier.size(20.dp), tint = cs.primary)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Inspect cookies & storage".t, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                if (showStorage && !storageLoading) "%s cookies · %s local · %s session".t(cookiesList.size, lsKeys.size, ssKeys.size)
                                else "View and clear data stored by %s".t(timerHost),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        MIcon(if (showStorage) Sym.KeyboardArrowUp else Sym.KeyboardArrowDown, null, tint = cs.onSurfaceVariant)
                    }
                    if (showStorage) {
                        Spacer(Modifier.height(10.dp))
                        if (storageLoading) {
                            Text("Loading…".t, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        } else if (cookiesList.isEmpty() && lsKeys.isEmpty() && ssKeys.isEmpty()) {
                            Text("No JS-accessible cookies or storage keys found.".t, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        } else {
                            if (cookiesList.isNotEmpty()) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("Cookies (%s)".t(cookiesList.size), style = MaterialTheme.typography.labelMedium, color = cs.primary, modifier = Modifier.weight(1f))
                                    TextButton(onClick = { revealValues = !revealValues }, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Text(if (revealValues) "Hide".t else "Show".t, maxLines = 1)
                                    }
                                }
                                cookiesList.take(25).forEach { (k, v) ->
                                    Text(
                                        "$k = ${if (revealValues) v else "••••"}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(vertical = 2.dp),
                                    )
                                }
                            }
                            if (lsKeys.isNotEmpty()) {
                                Spacer(Modifier.height(6.dp))
                                Text("Local storage (%s)".t(lsKeys.size), style = MaterialTheme.typography.labelMedium, color = cs.primary)
                                lsKeys.take(20).forEach { (k, sz) ->
                                    Text("$k ($sz B)", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            if (ssKeys.isNotEmpty()) {
                                Spacer(Modifier.height(6.dp))
                                Text("Session storage (%s)".t(ssKeys.size), style = MaterialTheme.typography.labelMedium, color = cs.primary)
                                ssKeys.take(20).forEach { (k, sz) ->
                                    Text("$k ($sz B)", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            TextButton(
                                onClick = {
                                    storageScope.launch {
                                        tab.requestPort("clearSiteStorage", timeoutMs = 2_000L)
                                        val f = StorageController.ClearFlags.COOKIES or StorageController.ClearFlags.DOM_STORAGES
                                        Engine.runtime.storageController.clearDataFromBaseDomain(tab.host, f).accept {
                                            loadStorage()
                                            Browser.host?.snack("Cleared cookies and site data for %s".t(tab.host))
                                        }
                                    }
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                MIcon(Sym.Delete, null, Modifier.size(16.dp), tint = cs.error)
                                Spacer(Modifier.width(6.dp))
                                Text("Clear cookies & storage".t, color = cs.error, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }

        SectionLabel("This tab".t)
        ToggleRow("JavaScript".t, tab.javascript, 0, 3) { on ->
            tab.javascript = on; tab.session?.settings?.setAllowJavascript(on); tab.session?.reload()
        }
        ToggleRow("Tracking protection".t, tab.trackingProtection, 1, 3) { on ->
            tab.trackingProtection = on; tab.session?.settings?.setUseTrackingProtection(on); tab.session?.reload()
        }
        ToggleRow("Desktop site".t, tab.desktop, 2, 3) { on -> Browser.setDesktop(tab, on) }

        Spacer(Modifier.height(16.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = {
                val h = tab.host
                Browser.push(Req.Confirm("Clear data for %s?".t(h), "This signs you out of %s and erases its cookies and saved data. It can't be undone.".t(h), "Clear".t) {
                    val f = StorageController.ClearFlags.COOKIES or StorageController.ClearFlags.DOM_STORAGES or StorageController.ClearFlags.AUTH_SESSIONS or StorageController.ClearFlags.ALL_CACHES
                    Engine.runtime.storageController.clearDataFromBaseDomain(h, f).accept {
                        Browser.host?.snack("Cleared cookies and site data for %s".t(h)); tab.session?.reload()
                    }
                })
                onDone()
            }) { MIcon(Sym.Delete, null); Spacer(Modifier.width(8.dp)); Text("Clear site data".t) }
            OutlinedButton(
                onClick = { Browser.newTab("view-source:" + tab.url, tab.private); onDone() },
                modifier = Modifier.testTag("site_settings_source_button"),
            ) {
                MIcon(Sym.Code, null); Spacer(Modifier.width(8.dp)); Text("Source".t)
            }
            if (tab.url.startsWith("http")) {
                OutlinedButton(
                    onClick = { dev.vis.ark.browser.DevTools.open(tab); onDone() },
                    modifier = Modifier.testTag("site_settings_devtools_button"),
                ) {
                    MIcon(Sym.Terminal, null); Spacer(Modifier.width(8.dp)); Text("DevTools".t)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun InfoBlock(icon: String, title: String, body: String, tint: androidx.compose.ui.graphics.Color, index: Int, count: Int) {
    val cs = MaterialTheme.colorScheme
    Surface(shape = segmentShape(index, count), color = cs.surfaceContainerHighest.glassy, modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
        Row(Modifier.padding(18.dp)) {
            MIcon(icon, null, tint = tint, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(16.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (body.isNotBlank()) Text(body, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
            }
        }
    }
}

@Composable
fun ToggleRow(
    title: String,
    checked: Boolean,
    index: Int,
    count: Int,
    subtitle: String? = null,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onChange: (Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = segmentShape(index, count), color = cs.surfaceContainerHighest.glassy,
        modifier = modifier.fillMaxWidth().padding(bottom = 2.dp).clip(segmentShape(index, count))
            .toggleable(checked, enabled = enabled, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = onChange),
    ) {
        Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = if (enabled) cs.onSurface else cs.onSurface.copy(alpha = 0.38f))
                if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = if (enabled) cs.onSurfaceVariant else cs.onSurfaceVariant.copy(alpha = 0.38f))
            }
            Switch(checked = checked, onCheckedChange = null, enabled = enabled)
        }
    }
}

// ======================================================================= Long-press menu

@Composable
fun ContextMenuContent(
    tab: Tab,
    el: GeckoSession.ContentDelegate.ContextElement,
    onDone: () -> Unit,
    onPreview: ((String) -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val link = el.linkUri
    val src = el.srcUri
    fun copy(s: String) { scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Link".t, s))) }; Browser.host?.snack("Copied".t) }

    Column(Modifier.heightIn(max = 600.dp).verticalScroll(rememberScrollState())) {
        if (el.type == GeckoSession.ContentDelegate.ContextElement.TYPE_IMAGE && src != null) {
            NetImage(src, Modifier.fillMaxWidth().height(160.dp).clip(RoundedCornerShape(28.dp)))
            Spacer(Modifier.height(12.dp))
        }
        Text(
            el.title?.takeIf { it.isNotBlank() } ?: el.linkText?.takeIf { it.isNotBlank() } ?: link ?: src ?: "",
            style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        Text(link ?: src ?: "", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(14.dp))
        val spaces = remember { dev.vis.ark.data.Spaces.load(); dev.vis.ark.data.Spaces.list }
        var pickingSpace by remember { mutableStateOf(false) }
        if (pickingSpace && link != null) {
            Text(
                "Choose space".t,
                style = MaterialTheme.typography.labelLarge,
                color = cs.primary,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            spaces.forEachIndexed { i, sp ->
                Surface(
                    onClick = {
                        Browser.newTab(link, private = false, parent = tab, spaceOverride = sp.id)
                        onDone()
                    },
                    shape = segmentShape(i, spaces.size),
                    color = cs.surfaceContainerHighest.glassy,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                ) {
                    Row(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(12.dp).clip(CircleShape).background(androidx.compose.ui.graphics.Color(sp.color)))
                        Spacer(Modifier.width(14.dp))
                        Text(if (sp.emoji.isNotBlank()) "${sp.emoji} ${sp.name}" else sp.name, style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            return@Column
        }
        val rows = buildList<Triple<String, String, (() -> Unit)?>> {
            if (link != null) {
                val scheme = link.substringBefore(':').lowercase()
                if (onPreview != null && (scheme == "http" || scheme == "https")) {
                    add(Triple(Sym.Visibility, "Preview link".t) {
                        onDone()
                        onPreview(link)
                    })
                }
                add(Triple(Sym.Tab, "Open in new tab".t) { Browser.newTab(link, tab.private, parent = tab); onDone() })
                add(Triple(Sym.OpenInNew, "Open in background".t) {
                    Browser.newTab(link, tab.private, select = false, parent = tab); Browser.host?.snack("Opened in background".t); onDone()
                })
                if (!tab.private && spaces.isNotEmpty()) {
                    add(Triple(Sym.Workspaces, "Open in space…".t) { pickingSpace = true })
                }
                if (!tab.private) add(Triple(Sym.VisibilityOff, "Open in private tab".t) { Browser.newTab(link, true); onDone() })
                if (!tab.private) add(Triple(Sym.Description, "Add to reading list".t) {
                    val label = el.linkText?.takeIf { it.isNotBlank() } ?: el.title?.takeIf { it.isNotBlank() } ?: link
                    val added = dev.vis.ark.data.Saved.toggle(link, label, reading = true)
                    if (added) {
                        dev.vis.ark.data.OfflineReader.prefetchLink(Browser.app, link, label)
                    }
                    Browser.host?.snack(if (added) "Added to reading list".t else "Removed from reading list".t)
                    onDone()
                })
                add(Triple(Sym.Link, "Copy link".t) { copy(link); onDone() })
                add(Triple(Sym.Share, "Share link".t) { Browser.host?.share(el.linkText, link); onDone() })
                add(Triple(Sym.Download, "Download link".t) { Downloads.requestFetch(Browser.app, link, tab.url, tab.private); onDone() })
                if (Downloads.canDownloadExternally(link)) {
                    add(Triple(Sym.OpenInNew, "Download link with…".t) { Downloads.downloadWith(Browser.app, link); onDone() })
                }
            }
            if (src != null && el.type != GeckoSession.ContentDelegate.ContextElement.TYPE_NONE) {
                val what = when (el.type) { GeckoSession.ContentDelegate.ContextElement.TYPE_IMAGE -> "image".t; GeckoSession.ContentDelegate.ContextElement.TYPE_VIDEO -> "video".t; else -> "audio".t }
                add(Triple(Sym.Image, "Open %s in new tab".t(what)) { Browser.newTab(src, tab.private, parent = tab); onDone() })
                add(Triple(Sym.Download, "Download %s".t(what)) { Downloads.requestFetch(Browser.app, src, tab.url, tab.private); onDone() })
                add(Triple(Sym.ContentCopy, "Copy %s address".t(what)) { copy(src); onDone() })
                add(Triple(Sym.Share, "Share %s".t(what)) { Browser.host?.share(el.altText, src); onDone() })
            }
            if (!el.linkText.isNullOrBlank()) add(Triple(Sym.ContentCopy, "Copy link text".t) { copy(el.linkText!!); onDone() })
        }
        rows.forEachIndexed { i, (icon, label, action) ->
            Surface(onClick = { action?.invoke() }, shape = segmentShape(i, rows.size), color = cs.surfaceContainerHighest.glassy, modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
                Row(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    MIcon(icon, null, tint = cs.primary)
                    Spacer(Modifier.width(18.dp))
                    Text(label, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

// ======================================================================= Find in page

@Composable
fun FindBar(tab: Tab, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    var query by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<GeckoSession.FinderResult?>(null) }
    val focus = remember { FocusRequester() }
    val finder = tab.session?.finder
    LaunchedEffect(Unit) {
        finder?.displayFlags = GeckoSession.FINDER_DISPLAY_HIGHLIGHT_ALL or GeckoSession.FINDER_DISPLAY_DRAW_LINK_OUTLINE
        delay(80); runCatching { focus.requestFocus() }
    }
    LaunchedEffect(query) {
        if (query.isEmpty()) { finder?.clear(); result = null; return@LaunchedEffect }
        delay(120)
        finder?.find(query, 0)?.accept { result = it }
    }
    fun step(back: Boolean) {
        if (query.isNotEmpty()) finder?.find(null, if (back) GeckoSession.FINDER_FIND_BACKWARDS else 0)?.accept { result = it }
    }
    val glass = LocalGlass.current != null
    Surface(
        shape = CircleShape,
        color = if (glass) androidx.compose.ui.graphics.Color.Transparent else cs.surfaceContainerHighest,
        contentColor = cs.onSurface,
        shadowElevation = if (glass) 0.dp else 6.dp,
        modifier = modifier.padding(12.dp).fillMaxWidth().height(64.dp)
            .then(if (glass) Modifier.glass(cs.surfaceContainerHighest, CircleShape) else Modifier),
    ) {
        Row(Modifier.padding(start = 22.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) Text("Find in page".t, color = cs.onSurfaceVariant, style = MaterialTheme.typography.titleMedium)
                BasicTextField(
                    query, { query = it }, singleLine = true,
                    textStyle = MaterialTheme.typography.titleMedium.copy(color = cs.onSurface),
                    cursorBrush = SolidColor(cs.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { step(false) }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Find in page".t },
                )
            }
            val r = result
            if (r != null) Text(if (r.found) "${r.current}/${r.total}" else "0/0", color = cs.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
            IconButton(onClick = { step(true) }) { MIcon(Sym.KeyboardArrowUp, "Previous".t) }
            IconButton(onClick = { step(false) }) { MIcon(Sym.KeyboardArrowDown, "Next".t) }
            IconButton(onClick = { finder?.clear(); onClose() }) { MIcon(Sym.Close, "Close".t) }
        }
    }
}
