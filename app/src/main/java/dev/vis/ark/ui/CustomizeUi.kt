@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import android.content.ClipData
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Engine
import dev.vis.ark.browser.Restyler
import dev.vis.ark.browser.Tab
import dev.vis.ark.data.Look
import dev.vis.ark.data.Looks
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Menu › Customize site: how this site looks, with the page itself above as the preview. Not a sheet like the
 * others: nothing is dimmed, and the page can still be scrolled and used while it's open.
 */
@Composable
fun CustomizePanel(tab: Tab?, open: Boolean, onPick: (mode: String) -> Unit, onClose: () -> Unit) {
    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(
        open && tab != null, Modifier.fillMaxSize(),
        enter = slideInVertically(motion.defaultSpatialSpec()) { it }, exit = slideOutVertically(motion.fastSpatialSpec()) { it },
    ) {
        if (open) BackHandler(onBack = onClose)
        BoxWithConstraints(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.BottomCenter) {
            val cs = MaterialTheme.colorScheme
            val glass = LocalGlass.current != null
            val dark = isAppDark()
            val sheetShape = RoundedCornerShape(topStart = rd(36.dp), topEnd = rd(36.dp))
            val sheetBg = cs.surfaceContainer
            Surface(
                shape = sheetShape,
                color = if (glass) Color.Transparent else sheetBg,
                shadowElevation = if (glass) 0.dp else 12.dp,
                border = if (glass) glassPopupBorder(alpha = 0.44f, dark = dark) else null,
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .height((maxHeight * 0.5f).coerceAtLeast(260.dp).coerceAtMost(maxHeight))
                    .then(
                        if (glass) {
                            Modifier.glass(
                                color = sheetBg,
                                shape = sheetShape,
                                fade = if (Prefs.glassFade) ({ GLASS_FADE_DP }) else null,
                                clipFade = true,
                            )
                        } else {
                            Modifier
                        },
                    ),
            ) {
                CompositionLocalProvider(LocalInGlass provides glass) {
                    if (tab != null) CustomizeContent(tab, onPick, onClose)
                }
            }
        }
    }
}

@Composable
private fun CustomizeContent(tab: Tab, onPick: (String) -> Unit, onClose: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    fun tick() = haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
    fun flip(on: Boolean) = haptics.performHapticFeedback(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
    val site = tab.host
    val look = Restyler.of(tab) ?: Look()
    fun set(l: Look) = Restyler.set(tab, l)
    var colourOpen by remember { mutableStateOf(false) }
    var cssOpen by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 10.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Customize site".t, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(site, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.StartEllipsis)
            }
            val name = "Use this look on %s".t(site)
            Switch(checked = look.active, onCheckedChange = { flip(it); set(look.copy(active = it)) }, modifier = Modifier.semantics { contentDescription = name })
            Spacer(Modifier.width(4.dp))
            IconButton(onClick = onClose) { MIcon(Sym.Close, "Close".t) }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding()) {
            if (!look.active) Text(
                "%s looks the way it was made. Switch this on to use your changes.".t(site),
                style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, modifier = Modifier.padding(8.dp),
            ) else {
                // ---- colours
                val mode = if (look.match) 1 else if (look.tint) 2 else 0
                val rows = when (mode) { 1 -> 3; 2 -> 8; else -> 2 }
                LookChoice(
                    "Colours".t, Sym.Palette, MaterialShapes.Flower, 0, rows, listOf("Site's own".t, "Match Ark".t, "Tint".t), mode,
                    subtitle = when (mode) {
                        1 -> "The site in Ark's theme, light or dark like Ark".t
                        2 -> "The site leaning towards a colour you pick".t
                        else -> null
                    },
                ) { tick(); set(if (it == 2 && look.delta == Look().delta) look.withColour(look.colour) else look.copy(match = it == 1, tint = it == 2)) }
                if (mode == 1) {
                    LookSlider("Strength".t, Sym.Contrast, MaterialShapes.Cookie7Sided, 1, rows, look.strength, 0f..1f, step = 0.05f) { set(look.copy(strength = it)) }
                    LookSlider("Other colours".t, Sym.Gradient, MaterialShapes.SoftBurst, 2, rows, look.colours, 0f..1f, step = 0.05f) { set(look.copy(colours = it)) }
                }
                if (mode == 2) {
                    PresetRow(look.colour, 1, rows) { tick(); set(look.withColour(it)) }
                    LookAction(
                        "Custom colour…".t, "#%06X".format(look.colour and 0xFFFFFF), Sym.Colorize, MaterialShapes.Gem, 2, rows,
                        trailing = { Box(Modifier.size(28.dp).clip(CircleShape).background(Color(look.colour))) },
                    ) { colourOpen = true }
                    LookSlider("Strength".t, Sym.Contrast, MaterialShapes.Cookie7Sided, 3, rows, 1 - look.contrast, 0.1f..0.95f, step = 0.05f, reset = 0.25f) { set(look.copy(contrast = 1 - it)) }
                    LookSlider("Brightness".t, Sym.Tonality, MaterialShapes.Sunny, 4, rows, look.brightness, 0f..1f, step = 0.05f, reset = 0.5f) { set(look.copy(brightness = it)) }
                    LookSlider("Saturation".t, Sym.Gradient, MaterialShapes.SoftBurst, 5, rows, 1 - look.saturation, 0f..1f, step = 0.05f, reset = 0.5f) { set(look.copy(saturation = 1 - it)) }
                    LookSlider(
                        "Second colour".t, Sym.Palette, MaterialShapes.Clover4Leaf, 6, rows, look.delta / 360f, 0f..1f, step = 0.025f, reset = 0f,
                        caption = "How far round the colour wheel it is from the first. The page's light parts lean to it, the dark parts to the first.".t,
                    ) { set(look.copy(delta = it * 360f)) }
                }
                if (mode != 1) LookSwitch(
                    "Swap light and dark".t, "Photos and videos stay as they are".t, Sym.DarkMode, MaterialShapes.Cookie9Sided, rows - 1, rows, look.invert,
                ) { flip(it); set(look.copy(invert = it)) }

                // ---- text
                SectionLabel("Text".t)
                val fonts = listOf(
                    "site" to "Site's own".t, "ark" to "Ark's font".t, "lexend" to "Lexend", "dyslexic" to "OpenDyslexic",
                    "system" to "System".t, "serif" to "Serif".t, "mono" to "Monospace".t,
                )
                val font = look.font.ifEmpty { if (look.match) "ark" else "site" }
                LookChips("Font".t, Sym.TextFields, MaterialShapes.Square, 0, 3, fonts.map { it.second }, fonts.indexOfFirst { it.first == font }) { tick(); set(look.copy(font = fonts[it].first)) }
                LookChoice(
                    "Letters".t, Sym.FormatSize, MaterialShapes.Cookie6Sided, 1, 3, listOf("As written".t, "AA", "aa", "Aa"), Look.LETTERS.indexOf(look.letters).coerceAtLeast(0),
                ) { tick(); set(look.copy(letters = Look.LETTERS[it])) }
                LookSlider("Zoom".t, Sym.ZoomOutMap, MaterialShapes.Pill, 2, 3, tab.zoom, 0.5f..2f, step = 0.1f, onRelease = true) { Browser.setZoom(tab, it) }

                // ---- parts of the page
                SectionLabel("Parts of the page".t)
                @Suppress("UNUSED_VARIABLE") val changed = Prefs.hiddenVersion.intValue
                val hidden = Prefs.hiddenFor(site)
                val total = 3 + hidden.size + look.focus.size
                LookAction("Hide something".t, "Tap it on the page: a banner, a sidebar, everything like it".t, Sym.Block, MaterialShapes.Pentagon, 0, total, trailing = {}) { onPick("hide") }
                hidden.forEachIndexed { i, s ->
                    PartRow(s, "Show again".t, 1 + i, total) {
                        Prefs.removeHidden(site, s); Engine.pushCurtain()
                        tab.send(JSONObject().put("type", "show").put("selector", s))
                    }
                }
                LookAction("Show only one thing".t, "Everything else on the page goes away".t, Sym.AspectRatio, MaterialShapes.Circle, 1 + hidden.size, total, trailing = {}) { onPick("focus") }
                look.focus.forEachIndexed { i, s -> PartRow(s, "Show everything".t, 2 + hidden.size + i, total) { set(look.copy(focus = look.focus - s)) } }
                LookAction("Custom CSS".t, if (look.css.isBlank()) "For people who write it".t else "On".t, Sym.Code, MaterialShapes.Gem, total - 1, total, trailing = {}) { cssOpen = true }
            }

            // ---- the look as a whole
            SectionLabel("This look".t)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = {
                    tick()
                    val c = android.graphics.Color.HSVToColor(floatArrayOf((0..359).random().toFloat(), (35..95).random() / 100f, (45..95).random() / 100f))
                    set(look.withColour(c).copy(active = true, delta = listOf(0f, 30f, 55f, 120f, 180f, 305f).random(), contrast = (35..75).random() / 100f, invert = (0..3).random() == 0))
                }) { Text("Surprise me".t) }
                TextButton(onClick = {
                    scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Ark", look.toJson().toString()))) }
                    Browser.host?.snack("Look copied. Paste it on another site, or send it to someone".t)
                }) { Text("Copy".t) }
                TextButton(onClick = {
                    scope.launch {
                        val text = runCatching { clipboard.getClipEntry()?.clipData?.getItemAt(0)?.text?.toString() }.getOrNull().orEmpty()
                        val o = runCatching { JSONObject(text) }.getOrNull()?.takeIf { it.has("dotAngleDeg") || it.has("match") }
                        if (o == null) Browser.host?.snack("There's no look on the clipboard".t) else set(Look.fromJson(o))
                    }
                }) { Text("Paste".t) }
                if (Restyler.own(tab) != null) TextButton(onClick = { tick(); Restyler.set(tab, null) }) { Text("Start over".t) }
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    if (colourOpen) CustomColorDialog(look.colour, onDismiss = { colourOpen = false }, theme = false) { colourOpen = false; set(look.withColour(it)) }
    if (cssOpen) {
        var css by remember { mutableStateOf(look.css) }
        PageDialog(
            onDismissRequest = { cssOpen = false }, title = { Text("Custom CSS".t) },
            text = {
                OutlinedTextField(
                    css, { css = it }, Modifier.fillMaxWidth().heightIn(min = 240.dp), textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    placeholder = { Text("body { line-height: 1.8 }") }, shape = RoundedCornerShape(rd(16.dp)),
                )
            },
            confirmButton = { TextButton({ cssOpen = false; set(look.copy(css = css)) }) { Text("Save".t) } },
            dismissButton = { TextButton({ cssOpen = false }) { Text("Cancel".t) } },
        )
    }
}

/** Something of the page that was hidden or singled out, named by its selector, with the button that undoes it. */
@Composable
private fun PartRow(selector: String, action: String, index: Int, count: Int, onAction: () -> Unit) {
    LookSurface(index, count) {
        Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                selector, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.StartEllipsis, modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onAction) { Text(action) }
        }
    }
}

/** A setting with more choices than fit side by side. */
@Composable
private fun LookChips(title: String, icon: String, shape: RoundedPolygon, index: Int, count: Int, options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    LookSurface(index, count) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) { Badge(icon, shape); RowText(title, null) }
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                options.forEachIndexed { i, o ->
                    ArkPillChip(
                        selected = i == selected,
                        label = o,
                        onClick = { if (i != selected) onSelect(i) },
                    )
                }
            }
        }
    }
}

/** Settings › Appearance › Customized sites: every site with a look of its own. */
@Composable
fun CustomizedSitesScreen(onBack: () -> Unit, onOpenSite: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val sites = Looks.all.entries.sortedBy { it.key }
    FullScreen("Customized sites".t, onBack) {
        if (sites.isEmpty()) Text("No site has a look of its own yet. Open one, then choose Customize site in the menu.".t, color = cs.onSurfaceVariant, modifier = Modifier.padding(24.dp))
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 48.dp), modifier = Modifier.navigationBarsPadding()) {
            itemsIndexed(sites, key = { _, e -> e.key }) { i, (host, look) ->
                Surface(onClick = { onOpenSite(host) }, shape = segmentShape(i, sites.size), color = cs.surfaceContainerHighest.glassy, modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
                    Row(Modifier.padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Favicon(dev.vis.ark.net.Net.faviconFor(host), host, 40.dp)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(host, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.StartEllipsis)
                            Text(
                                if (!look.active) "Off".t else if (look.match) "Match Ark".t else if (look.tint) "Tint".t else "Site's own colours".t,
                                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                            )
                        }
                        val name = "Use this look on %s".t(host)
                        Switch(look.active, { Looks.set(host, look.copy(active = it)); Restyler.changed() }, Modifier.semantics { contentDescription = name })
                        IconButton(onClick = {
                            Looks.set(host, null); Restyler.changed()
                            Browser.host?.snack("Removed the look of %s".t(host), "Undo".t) { Looks.set(host, look); Restyler.changed() }
                        }) { MIcon(Sym.Delete, "Delete".t) }
                    }
                }
            }
        }
    }
}
