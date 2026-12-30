@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import android.content.ClipData
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.DevTools
import dev.vis.ark.browser.Grip
import dev.vis.ark.t
import kotlinx.coroutines.launch

private val mono: TextStyle
    @Composable get() = MaterialTheme.typography.bodySmall.copy(
        fontFamily = FontFamily.Monospace,
        lineHeight = 18.sp,
        letterSpacing = 0.sp,
    )

/**
 * Site settings › DevTools: styled to match Ark's design system and open in half-height view by
 * default so the live page stays visible and tappable above. Users can expand it to full-screen
 * anytime with the arrow toggle (and Element picker collapses it automatically).
 */
internal fun clampDevToolsCorner(corner: androidx.compose.ui.unit.Dp): androidx.compose.ui.unit.Dp =
    corner.coerceAtLeast(0.dp)

internal fun computeDevToolsSheetHeight(
    maxHeight: androidx.compose.ui.unit.Dp,
    share: Float,
): androidx.compose.ui.unit.Dp {
    val safeMax = maxHeight.coerceAtLeast(0.dp)
    val safeMin = minOf(320.dp, safeMax)
    return (safeMax * share.coerceIn(0f, 1f)).coerceIn(safeMin, safeMax)
}

@Composable
fun DevToolsPanel(tools: DevTools?) {
    val motion = MaterialTheme.motionScheme
    val cs = MaterialTheme.colorScheme
    var last by remember { mutableStateOf<DevTools?>(null) }
    if (tools != null) last = tools
    AnimatedVisibility(
        tools != null,
        Modifier.fillMaxSize().testTag("devtools_panel"),
        enter = slideInVertically(motion.defaultSpatialSpec()) { it },
        exit = slideOutVertically(motion.fastSpatialSpec()) { it },
    ) {
        val current = last ?: return@AnimatedVisibility
        val tall = current.fullScreen
        // Auto-collapse to half-height when tapping elements on the live page.
        LaunchedEffect(current, current.picking) {
            if (current.picking) current.fullScreen = false
        }
        val backdropAlpha by animateFloatAsState(
            if (tall) 1f else 0f,
            motion.fastEffectsSpec(),
            label = "devtools_backdrop",
        )
        val safeBackdropAlpha = backdropAlpha.coerceIn(0f, 1f)
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .then(if (safeBackdropAlpha > 0f) Modifier.background(cs.surface.copy(alpha = safeBackdropAlpha)) else Modifier)
                .statusBarsPadding()
                .imePadding(),
            contentAlignment = Alignment.BottomCenter,
        ) {
            val share by animateFloatAsState(
                if (tall) 1f else 0.56f,
                motion.defaultSpatialSpec(),
                label = "devtools_height",
            )
            // Use effects spec (no overshoot) + clamp >= 0.dp so rapid half <-> full toggles never
            // feed a negative radius into RoundedCornerShape (which throws IllegalArgumentException).
            val corner by animateDpAsState(
                if (tall) 0.dp else rd(32.dp),
                motion.defaultEffectsSpec(),
                label = "devtools_corner",
            )
            val safeCorner = clampDevToolsCorner(corner)
            val sheetShape = RoundedCornerShape(topStart = safeCorner, topEnd = safeCorner)
            val glass = !tall && LocalGlass.current != null
            val border = if (tall) null else glassPopupBorder()
            val containerColor = if (tall) cs.surface else cs.surfaceContainer
            val sheetHeight = computeDevToolsSheetHeight(maxHeight, share)
            Surface(
                shape = sheetShape,
                color = if (glass) Color.Transparent else containerColor,
                border = border,
                shadowElevation = if (tall || glass) 0.dp else 14.dp,
                modifier = Modifier
                    .then(if (tall) Modifier.fillMaxWidth() else Modifier.widthIn(max = 900.dp).fillMaxWidth())
                    .height(sheetHeight)
                    .then(if (glass) Modifier.glass(containerColor, sheetShape) else Modifier),
            ) {
                CompositionLocalProvider(LocalInGlass provides glass) {
                    Tools(
                        d = current,
                        tall = tall,
                        onSize = { current.fullScreen = !current.fullScreen },
                    )
                }
            }
        }
    }
}

@Composable
private fun Tools(d: DevTools, tall: Boolean, onSize: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val expressive = isExpressivePalette()
    var tab by remember(d) { mutableIntStateOf(0) }
    BackHandler {
        when {
            d.request != null && tab == 2 -> d.request = null
            d.picking -> d.pick()
            else -> DevTools.shut()
        }
    }
    LaunchedEffect(tab, d.state) {
        if (d.state == DevTools.State.Ready) {
            when (tab) {
                1 -> d.openElements()
                3 -> d.openStorage()
                4 -> d.openSources()
            }
        }
    }
    val (badgeBg, badgeFg) = expressiveBadgeColors(cs, slot = 0, expressive = expressive)
    val badgeShape = if (expressive) MaterialShapes.Cookie9Sided.toShape() else RoundedCornerShape(rd(12.dp))
    val tabNames = listOf("Console".t, "Elements".t, "Network".t, "Storage".t, "Sources".t)

    Column(Modifier.fillMaxSize()) {
        if (!tall) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp, bottom = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .width(36.dp)
                        .height(4.dp)
                        .background(cs.onSurfaceVariant.copy(alpha = 0.35f), RoundedCornerShape(50)),
                )
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .widthIn(max = 900.dp)
                .align(Alignment.CenterHorizontally)
                .padding(start = 16.dp, end = 6.dp, top = if (tall) 10.dp else 4.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = badgeShape,
                color = badgeBg,
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    MIcon(Sym.Terminal, null, tint = badgeFg, modifier = Modifier.size(20.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "DevTools".t,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    d.tab.host,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (d.state == DevTools.State.Ready) {
                IconButton(
                    onClick = { d.reload() },
                    modifier = Modifier.testTag("devtools_reload_button"),
                ) {
                    MIcon(Sym.Refresh, "Reload".t)
                }
            }
            IconButton(
                onClick = onSize,
                modifier = Modifier.testTag("devtools_size_toggle"),
            ) {
                MIcon(
                    if (tall) Sym.KeyboardArrowDown else Sym.KeyboardArrowUp,
                    if (tall) "Smaller".t else "Larger".t,
                )
            }
            IconButton(
                onClick = { DevTools.shut() },
                modifier = Modifier.testTag("devtools_close_button"),
            ) {
                MIcon(Sym.Close, "Close".t)
            }
        }

        // Ark pill-grouped tool selector
        Row(
            Modifier
                .fillMaxWidth()
                .widthIn(max = 900.dp)
                .align(Alignment.CenterHorizontally)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            tabNames.forEachIndexed { i, name ->
                val selected = i == tab
                val (selBg, selFg) = expressiveBadgeColors(cs, slot = i, expressive = expressive)
                FilterChip(
                    selected = selected,
                    onClick = { tab = i },
                    label = { Text(name, maxLines = 1) },
                    shape = RoundedCornerShape(rd(14.dp)),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = cs.surfaceContainerHigh.glassy,
                        labelColor = cs.onSurfaceVariant,
                        selectedContainerColor = selBg,
                        selectedLabelColor = selFg,
                    ),
                    border = null,
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("devtools_tab_$i"),
                )
            }
        }

        HorizontalDivider(
            color = cs.outlineVariant.copy(alpha = 0.45f),
            modifier = Modifier.padding(top = 6.dp),
        )

        Box(
            Modifier
                .weight(1f)
                .widthIn(max = 900.dp)
                .fillMaxWidth()
                .align(Alignment.CenterHorizontally)
                .navigationBarsPadding(),
        ) {
            when (d.state) {
                DevTools.State.Connecting -> Waiting()
                DevTools.State.Failed -> Column(
                    Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "The tools couldn't connect to this page.".t,
                        color = cs.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    TextButton(
                        onClick = { DevTools.open(d.tab) },
                        modifier = Modifier.testTag("devtools_retry_button"),
                    ) {
                        Text("Try again".t)
                    }
                }
                DevTools.State.Ready -> when (tab) {
                    0 -> Console(d)
                    1 -> Elements(d)
                    2 -> Network(d)
                    3 -> Storage(d)
                    else -> Sources(d)
                }
            }
        }
    }
}

@Composable
private fun Waiting() = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    LoadingIndicator()
}

@Composable
private fun Note(text: String) = Box(
    Modifier.fillMaxSize().padding(24.dp),
    contentAlignment = Alignment.Center,
) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
}

@Composable
private fun DevSectionLabel(text: String, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = expressiveSectionLabelColor(cs),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(horizontal = 4.dp, vertical = 8.dp),
    )
}

@Composable
private fun copier(): (String) -> Unit {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    return { s ->
        scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("DevTools", s.take(200_000)))) }
        Browser.host?.snack("Copied".t)
    }
}

@Composable
private fun Field(
    value: String,
    onChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    action: ImeAction = ImeAction.Search,
    lines: Int = 1,
    trailing: (@Composable () -> Unit)? = null,
    onAction: () -> Unit = {},
) = OutlinedTextField(
    value = value,
    onValueChange = onChange,
    modifier = modifier.fillMaxWidth(),
    textStyle = mono,
    singleLine = lines == 1,
    maxLines = lines,
    placeholder = { Text(hint, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    trailingIcon = trailing,
    shape = RoundedCornerShape(rd(18.dp)),
    keyboardOptions = KeyboardOptions(
        capitalization = KeyboardCapitalization.None,
        autoCorrectEnabled = false,
        keyboardType = KeyboardType.Ascii,
        imeAction = action,
    ),
    keyboardActions = KeyboardActions(onAny = { onAction() }),
)

// ======================================================================= Console

@Composable
private fun Console(d: DevTools) {
    val cs = MaterialTheme.colorScheme
    val list = rememberLazyListState()
    var code by remember(d) { mutableStateOf("") }
    // New lines are followed, unless someone has scrolled up to read.
    var follow by remember(d) { mutableStateOf(true) }
    LaunchedEffect(list.isScrollInProgress) {
        if (list.isScrollInProgress) follow = false
        else if (!list.canScrollForward) follow = true
    }
    LaunchedEffect(d.log.size) {
        if (follow && d.log.isNotEmpty()) {
            list.scrollToItem(d.log.size - 1)
            follow = true
        }
    }
    fun run() {
        if (code.isNotBlank()) {
            follow = true
            d.run(code)
            code = ""
        }
    }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            list,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            itemsIndexed(d.log) { idx, l ->
                val (back, ink) = when (l.level) {
                    DevTools.Level.Error -> cs.errorContainer to cs.onErrorContainer
                    DevTools.Level.Warn -> cs.tertiaryContainer to cs.onTertiaryContainer
                    DevTools.Level.Input -> cs.surfaceContainerHigh.glassy to cs.onSurface
                    else -> cs.surfaceContainerLow.glassy to cs.onSurface
                }
                val input = l.level == DevTools.Level.Input
                Surface(
                    shape = segmentShape(idx, d.log.size),
                    color = back,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .then(if (input) Modifier.clickable { code = l.parts[0].text } else Modifier)
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            when (l.level) {
                                DevTools.Level.Input -> "›"
                                DevTools.Level.Result -> "‹"
                                else -> "·"
                            },
                            style = mono,
                            color = if (l.level == DevTools.Level.Error) cs.error else cs.primary,
                            modifier = Modifier.width(16.dp),
                        )
                        Column(Modifier.weight(1f)) {
                            l.parts.forEach {
                                Value(d, null, it, 0, if (input) cs.primary else ink, quoted = l.level == DevTools.Level.Result)
                            }
                            if (l.where != null) {
                                Text(
                                    l.where,
                                    style = mono,
                                    color = ink.copy(alpha = 0.65f),
                                    maxLines = 1,
                                    overflow = TextOverflow.StartEllipsis,
                                )
                            }
                        }
                        if (l.times > 1) {
                            Spacer(Modifier.width(8.dp))
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = cs.surfaceContainerHighest,
                            ) {
                                Text(
                                    "×${l.times}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ink,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        Surface(
            color = cs.surfaceContainerLow.glassy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 6.dp, bottom = 8.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Field(
                    code,
                    { code = it },
                    "Run JavaScript on this page".t,
                    Modifier
                        .weight(1f)
                        .testTag("devtools_console_input")
                        .onPreviewKeyEvent { e ->
                            (e.key == Key.Enter && !e.isShiftPressed).also {
                                if (it && e.type == KeyEventType.KeyDown) run()
                            }
                        },
                    ImeAction.Send,
                    lines = 5,
                    onAction = ::run,
                )
                IconButton(
                    onClick = ::run,
                    enabled = code.isNotBlank(),
                    modifier = Modifier.testTag("devtools_console_run"),
                ) {
                    MIcon(Sym.PlayArrow, "Run".t, tint = if (code.isNotBlank()) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.45f))
                }
                IconButton(
                    onClick = { d.log.clear() },
                    modifier = Modifier.testTag("devtools_console_clear"),
                ) {
                    MIcon(Sym.Delete, "Clear".t)
                }
            }
        }
    }
}

/** A value from the page. One that has something in it opens. */
@Composable
private fun Value(d: DevTools, name: String?, g: Grip, depth: Int, ink: Color, quoted: Boolean) {
    val cs = MaterialTheme.colorScheme
    var open by remember(g) { mutableStateOf(false) }
    val text = buildAnnotatedString {
        if (g.actor != null) withStyle(SpanStyle(color = cs.primary)) { append(if (open) "▾ " else "▸ ") }
        else if (name != null) append("  ")
        if (name != null) withStyle(SpanStyle(color = cs.primary)) { append(name); append(": ") }
        append(if (g.string && quoted) "\"" + g.text.take(20_000) + "\"" else g.text.take(20_000))
    }
    Column(Modifier.padding(start = if (depth > 0) 10.dp else 0.dp)) {
        if (g.actor != null) {
            Text(
                text,
                style = mono,
                color = ink,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { open = !open }
                    .padding(vertical = 2.dp),
                maxLines = if (open) 2 else 6,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            SelectionContainer {
                Text(text, style = mono, color = ink, modifier = Modifier.padding(vertical = 1.dp))
            }
        }
        if (open) {
            val inside by produceState<List<Pair<String, Grip>>?>(null, g) { value = d.inside(g) }
            inside?.forEach { (k, v) -> Value(d, k, v, depth + 1, ink, quoted = true) }
        }
    }
}

// ======================================================================= Elements

@Composable
private fun Elements(d: DevTools) {
    val cs = MaterialTheme.colorScheme
    val root = d.root ?: return Waiting()
    val rows = ArrayList<DevTools.Node>()
    fun walk(n: DevTools.Node) {
        n.children?.forEach { c ->
            if (c.type != 3 || c.value.isNotBlank()) {
                rows += c
                if (c.open) walk(c)
            }
        }
    }
    walk(root)
    val list = rememberLazyListState()
    LaunchedEffect(d.shown) {
        if (d.shown > 0) rows.indexOf(d.selected).takeIf { it >= 0 }?.let {
            list.animateScrollToItem((it - 2).coerceAtLeast(0))
        }
    }
    var editing by remember(d) { mutableStateOf<Pair<DevTools.Node, String>?>(null) }

    Column(Modifier.fillMaxSize()) {
        Surface(
            color = cs.surfaceContainerLow.glassy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { d.pick() },
                    modifier = Modifier.testTag("devtools_pick_button"),
                ) {
                    MIcon(
                        Sym.AdsClick,
                        "Pick something on the page".t,
                        tint = if (d.picking) cs.primary else cs.onSurfaceVariant,
                    )
                }
                val n = d.selected
                if (n == null) {
                    Text(
                        if (d.picking) "Tap something on the page".t else "Pick something on the page".t,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (d.picking) cs.primary else cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    val scope = rememberCoroutineScope()
                    val copy = copier()
                    Text(
                        n.name,
                        style = mono,
                        color = cs.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { scope.launch { d.html(n)?.let(copy) } }) {
                        MIcon(Sym.ContentCopy, "Copy".t)
                    }
                    IconButton(onClick = { scope.launch { d.html(n)?.let { editing = n to it } } }) {
                        MIcon(Sym.Edit, "Edit".t)
                    }
                    IconButton(onClick = { d.delete(n) }) {
                        MIcon(Sym.Delete, "Delete".t)
                    }
                    IconButton(onClick = { d.select(null) }) {
                        MIcon(Sym.KeyboardArrowDown, "Close".t)
                    }
                }
            }
        }
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.35f))
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            list,
            contentPadding = PaddingValues(vertical = 8.dp),
        ) {
            items(rows, key = { it.actor }) { ElementRow(d, it) }
        }
        d.selected?.takeIf { it.type == 1 }?.let {
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.45f))
            Surface(
                color = cs.surfaceContainerLow.glassy,
                modifier = Modifier.weight(1.2f).fillMaxWidth(),
            ) {
                StylesOf(d, it)
            }
        }
    }
    editing?.let { (n, html) ->
        var text by remember(n) { mutableStateOf(html) }
        PageDialog(
            onDismissRequest = { editing = null },
            title = { Text("Edit HTML".t) },
            text = {
                OutlinedTextField(
                    text,
                    { text = it },
                    Modifier.fillMaxSize(),
                    textStyle = mono,
                    shape = RoundedCornerShape(rd(18.dp)),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                )
            },
            confirmButton = { TextButton(onClick = { d.setHtml(n, text); editing = null }) { Text("Save".t) } },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel".t) } },
        )
    }
}

@Composable
private fun ElementRow(d: DevTools, n: DevTools.Node) {
    val cs = MaterialTheme.colorScheme
    val quiet = SpanStyle(color = cs.onSurfaceVariant)
    val text = buildAnnotatedString {
        when (n.type) {
            1 -> {
                withStyle(quiet) { append("<") }
                withStyle(SpanStyle(color = cs.primary)) { append(n.name) }
                n.attrs.forEach { (k, v) ->
                    withStyle(SpanStyle(color = cs.tertiary)) { append(" $k") }
                    if (v.isNotEmpty()) {
                        withStyle(quiet) { append("=\"") }
                        append(v.take(300))
                        withStyle(quiet) { append("\"") }
                    }
                }
                withStyle(quiet) { append(">") }
                n.inline?.let {
                    append(it.trim().take(300))
                    withStyle(quiet) { append("</${n.name}>") }
                }
                if (n.more && !n.open) withStyle(quiet) { append("…") }
            }
            3 -> append("\"${n.value.trim().take(500)}\"")
            8 -> withStyle(quiet) { append("<!--${n.value.take(300)}-->") }
            10 -> withStyle(quiet) { append("<!DOCTYPE ${n.name}>") }
            else -> withStyle(quiet) { append(n.name) }
        }
    }
    // Deep pages would run off the side of a phone: past a point, rows no longer move over.
    val indent = (n.depth.coerceAtMost(16) * 10).dp
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (d.selected === n) cs.secondaryContainer else Color.Transparent)
            .clickable { if (d.selected === n && n.more) d.toggle(n) else d.select(n) }
            .padding(start = 4.dp + indent, end = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (n.more) {
            Box(
                Modifier
                    .minimumInteractiveComponentSize()
                    .size(32.dp)
                    .clickable { d.toggle(n) },
                contentAlignment = Alignment.Center,
            ) {
                Text(if (n.open) "▾" else "▸", style = mono, color = cs.primary)
            }
        } else {
            Spacer(Modifier.width(32.dp))
        }
        Text(
            text,
            style = mono,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(vertical = 8.dp),
        )
    }
}

@Composable
private fun StylesOf(d: DevTools, n: DevTools.Node) {
    val cs = MaterialTheme.colorScheme
    val expressive = isExpressivePalette()
    var computed by remember { mutableStateOf(false) }
    val s by produceState<DevTools.Styles?>(null, n, n.json) { value = d.stylesOf(n) }
    val styles = s ?: return Waiting()
    val (selBg, selFg) = expressiveBadgeColors(cs, slot = 1, expressive = expressive)
    SelectionContainer {
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item {
                DisableSelection {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(bottom = 8.dp),
                    ) {
                        FilterChip(
                            !computed,
                            { computed = false },
                            { Text("Styles".t) },
                            shape = RoundedCornerShape(rd(14.dp)),
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = cs.surfaceContainerHighest.glassy,
                                selectedContainerColor = selBg,
                                selectedLabelColor = selFg,
                            ),
                            border = null,
                            modifier = Modifier.minimumInteractiveComponentSize(),
                        )
                        FilterChip(
                            computed,
                            { computed = true },
                            { Text("Computed".t) },
                            shape = RoundedCornerShape(rd(14.dp)),
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = cs.surfaceContainerHighest.glassy,
                                selectedContainerColor = selBg,
                                selectedLabelColor = selFg,
                            ),
                            border = null,
                            modifier = Modifier.minimumInteractiveComponentSize(),
                        )
                    }
                }
            }
            if (computed) {
                styles.box?.let { b ->
                    fun sides(p: String, end: String = "") =
                        listOf("top", "right", "bottom", "left").joinToString(" ") { b.optString("$p-$it$end") }
                    item {
                        Surface(
                            shape = RoundedCornerShape(rd(16.dp)),
                            color = cs.surfaceContainerHigh.glassy,
                            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                        ) {
                            Text(
                                "${b.optString("width")} × ${b.optString("height")}\nmargin: ${sides("margin")}\nborder: ${sides("border", "-width")}\npadding: ${sides("padding")}",
                                style = mono,
                                color = cs.tertiary,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                }
                itemsIndexed(styles.computed) { i, (k, v) ->
                    Surface(
                        shape = segmentShape(i, styles.computed.size),
                        color = cs.surfaceContainer.glassy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Pairs(k, v, modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp))
                    }
                }
            } else {
                if (styles.rules.isEmpty()) {
                    item {
                        Text(
                            "Nothing here".t,
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                }
                itemsIndexed(styles.rules) { i, r ->
                    Surface(
                        shape = segmentShape(i, styles.rules.size),
                        color = cs.surfaceContainer.glassy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                            if (r.where != null) Text(r.where, style = mono, color = cs.onSurfaceVariant)
                            Text(
                                r.selector + " {",
                                style = mono,
                                color = if (r.inherited) cs.onSurfaceVariant else cs.primary,
                            )
                            r.lines.forEach { l ->
                                val at = l.indexOf(':')
                                Pairs(
                                    l.substring(0, at.coerceAtLeast(0)),
                                    l.substring(at + 1).trim().take(2000),
                                    start = 14,
                                )
                            }
                            Text("}", style = mono, color = cs.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Pairs(k: String, v: String, start: Int = 0, modifier: Modifier = Modifier) = Text(
    buildAnnotatedString {
        withStyle(SpanStyle(color = MaterialTheme.colorScheme.tertiary)) { append(k) }
        append(": ")
        append(v)
    },
    style = mono,
    modifier = modifier.padding(start = start.dp, top = 1.dp, bottom = 1.dp),
)

// ======================================================================= Network

private fun bytes(n: Long) = when {
    n < 0 -> ""
    n < 1000 -> "$n B"
    n < 1_000_000 -> "%.1f kB".format(n / 1e3)
    else -> "%.1f MB".format(n / 1e6)
}

@Composable
private fun Network(d: DevTools) {
    val cs = MaterialTheme.colorScheme
    d.request?.let { return RequestDetails(d, it) }
    var find by remember(d) { mutableStateOf("") }
    val shown = d.requests.filter {
        find.isBlank() || it.url.contains(find, true) || it.kind.contains(find, true) || it.mime.contains(find, true)
    }
    if (d.requests.isEmpty()) return Note("Reload the page to see everything it loads.".t)
    Column(Modifier.fillMaxSize()) {
        Field(
            find,
            { find = it },
            "Search".t,
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        )
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            itemsIndexed(shown, key = { _, it -> it.id }) { i, r ->
                val bad = r.blocked || (r.status.toIntOrNull() ?: 0) >= 400
                Surface(
                    shape = segmentShape(i, shown.size),
                    color = if (bad) cs.errorContainer.copy(alpha = 0.45f) else cs.surfaceContainerLow.glassy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable { d.request = r }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Text(
                            r.url.substringBefore('?').trimEnd('/').substringAfterLast('/').ifEmpty { r.url },
                            style = mono,
                            color = if (bad) cs.error else cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            listOfNotNull(
                                r.method,
                                if (r.blocked) "Blocked".t else r.status.ifEmpty { "…" },
                                r.mime.ifEmpty { r.kind },
                                bytes(r.size).ifEmpty { null },
                                r.time.takeIf { it >= 0 }?.let { "$it ms" },
                                if (r.cached) "Cache" else null,
                                android.net.Uri.parse(r.url).host,
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        Surface(
            color = cs.surfaceContainerLow.glassy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                "%s requests".t(shown.size) + " · " + bytes(shown.sumOf { it.size.coerceAtLeast(0) }),
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun RequestDetails(d: DevTools, r: DevTools.Request) {
    val cs = MaterialTheme.colorScheme
    val expressive = isExpressivePalette()
    val copy = copier()
    var body by remember(r) { mutableStateOf(false) }
    val got by produceState<Pair<Boolean, DevTools.Details?>>(false to null, r) { value = true to d.details(r) }
    val (selBg, selFg) = expressiveBadgeColors(cs, slot = 2, expressive = expressive)
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { d.request = null }) { MIcon(Sym.ArrowBack, "Back".t) }
            FilterChip(
                !body,
                { body = false },
                { Text("Headers".t) },
                shape = RoundedCornerShape(rd(14.dp)),
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = cs.surfaceContainerHigh.glassy,
                    selectedContainerColor = selBg,
                    selectedLabelColor = selFg,
                ),
                border = null,
                modifier = Modifier.minimumInteractiveComponentSize(),
            )
            Spacer(Modifier.width(8.dp))
            FilterChip(
                body,
                { body = true },
                { Text("Response".t) },
                shape = RoundedCornerShape(rd(14.dp)),
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = cs.surfaceContainerHigh.glassy,
                    selectedContainerColor = selBg,
                    selectedLabelColor = selFg,
                ),
                border = null,
                modifier = Modifier.minimumInteractiveComponentSize(),
            )
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { copy(if (body) got.second?.body.orEmpty() else r.url) }) {
                MIcon(Sym.ContentCopy, "Copy".t)
            }
        }
        if (!got.first) return@Column Waiting()
        val x = got.second ?: return@Column Note("Nothing here".t)
        if (body) {
            val image = remember(x) {
                x.image?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }
            }
            if (image != null) Image(image.asImageBitmap(), null, Modifier.fillMaxSize().padding(16.dp))
            else if (x.body != null) Code(x.body)
            else Note("Nothing here".t)
        } else SelectionContainer {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                item {
                    Surface(
                        shape = RoundedCornerShape(rd(16.dp)),
                        color = cs.surfaceContainerHigh.glassy,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    ) {
                        Text("${r.method} ${r.url}", style = mono, modifier = Modifier.padding(12.dp))
                    }
                }
                fun part(title: String, l: List<Pair<String, String>>) {
                    if (l.isNotEmpty()) {
                        item { DevSectionLabel(title) }
                        itemsIndexed(l) { i, (k, v) ->
                            Surface(
                                shape = segmentShape(i, l.size),
                                color = cs.surfaceContainerLow.glassy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Pairs(k, v, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                            }
                        }
                    }
                }
                part("Response".t, x.got)
                part("Request".t, x.sent)
                if (x.posted != null) {
                    item { DevSectionLabel("Sent".t) }
                    item {
                        Surface(
                            shape = RoundedCornerShape(rd(16.dp)),
                            color = cs.surfaceContainerLow.glassy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(x.posted.take(50_000), style = mono, color = cs.onSurface, modifier = Modifier.padding(12.dp))
                        }
                    }
                }
            }
        }
    }
}

// ======================================================================= Storage

@Composable
private fun Storage(d: DevTools) {
    val cs = MaterialTheme.colorScheme
    val expressive = isExpressivePalette()
    var kind by remember(d) { mutableStateOf("cookies") }
    val names = mapOf(
        "cookies" to "Cookies".t,
        "local-storage" to "Local storage".t,
        "session-storage" to "Session storage".t,
        "indexed-db" to "IndexedDB",
        "Cache" to "Cache",
    )
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DevTools.STORES.forEachIndexed { idx, k ->
                val (selBg, selFg) = expressiveBadgeColors(cs, slot = idx, expressive = expressive)
                FilterChip(
                    k == kind,
                    { kind = k },
                    { Text(names[k] ?: k) },
                    shape = RoundedCornerShape(rd(14.dp)),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = cs.surfaceContainerHigh.glassy,
                        selectedContainerColor = selBg,
                        selectedLabelColor = selFg,
                    ),
                    border = null,
                    modifier = Modifier.minimumInteractiveComponentSize(),
                )
            }
        }
        val s = d.stores[kind] ?: return@Column Waiting()
        val all by produceState<List<Pair<Pair<String, String?>, List<DevTools.Item>>>?>(null, s, s.version) {
            value = s.places.map { it to d.items(s, it).orEmpty() }
        }
        val found = all ?: return@Column Waiting()
        if (found.all { it.second.isEmpty() }) return@Column Note("Nothing here".t)
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            found.forEach { (place, list) ->
                item {
                    DevSectionLabel(
                        listOfNotNull(
                            place.first,
                            place.second?.let {
                                runCatching {
                                    org.json.JSONArray(it).let { a ->
                                        (0 until a.length()).joinToString(" › ") { idx -> a.optString(idx) }
                                    }
                                }.getOrDefault(it)
                            },
                        ).joinToString(" › "),
                        Modifier.padding(horizontal = 6.dp),
                    )
                }
                itemsIndexed(list) { idx, i ->
                    StoredItem(i, idx, list.size) { d.remove(s, place, i) }
                }
            }
        }
    }
}

@Composable
private fun StoredItem(i: DevTools.Item, index: Int, count: Int, onDelete: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val copy = copier()
    var open by remember(i) { mutableStateOf(false) }
    Surface(
        shape = segmentShape(index, count),
        color = cs.surfaceContainerLow.glassy,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .clickable { open = !open }
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text(
                i.name,
                style = mono,
                color = cs.primary,
                maxLines = if (open) 10 else 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (i.value.isNotEmpty()) {
                Text(
                    i.value.take(20_000),
                    style = mono,
                    maxLines = if (open) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (open) {
                Spacer(Modifier.height(6.dp))
                i.more.forEach { (k, v) -> Pairs(k, v) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { copy(i.value.ifEmpty { i.name }) }) { Text("Copy".t) }
                    TextButton(onClick = onDelete) { Text("Delete".t, color = cs.error) }
                }
            }
        }
    }
}

// ======================================================================= Sources

@Composable
private fun Sources(d: DevTools) {
    val cs = MaterialTheme.colorScheme
    var shown by remember(d) { mutableStateOf<DevTools.Source?>(null) }
    var find by remember(d) { mutableStateOf("") }
    val s = shown
    if (s != null) {
        BackHandler { shown = null }
        val copy = copier()
        val got by produceState<Pair<Boolean, String?>>(false to null, s) { value = true to d.textOf(s) }
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { shown = null }) { MIcon(Sym.ArrowBack, "Back".t) }
                Text(
                    s.url,
                    style = mono,
                    maxLines = 1,
                    overflow = TextOverflow.StartEllipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { got.second?.let(copy) }) { MIcon(Sym.ContentCopy, "Copy".t) }
            }
            if (!got.first) Waiting() else got.second?.let { Code(it) } ?: Note("Nothing here".t)
        }
        return
    }
    if (d.sources.isEmpty()) return Waiting()
    Column(Modifier.fillMaxSize()) {
        Field(
            find,
            { find = it },
            "Search".t,
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        )
        val list = d.sources
            .filter { find.isBlank() || it.url.contains(find, true) }
            .sortedBy { it.url }
            .groupBy { android.net.Uri.parse(it.url).host ?: "" }
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            list.forEach { (host, files) ->
                item { DevSectionLabel(host, Modifier.padding(horizontal = 6.dp)) }
                itemsIndexed(files) { i, f ->
                    Surface(
                        shape = segmentShape(i, files.size),
                        color = cs.surfaceContainerLow.glassy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { shown = f }
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(rd(8.dp)),
                                color = if (f.css) cs.tertiaryContainer else cs.primaryContainer,
                            ) {
                                Text(
                                    if (f.css) "CSS" else "JS",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = if (f.css) cs.onTertiaryContainer else cs.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Text(
                                f.url.substringAfter("://").substringAfter('/', "").ifEmpty { "/" },
                                style = mono,
                                maxLines = 2,
                                overflow = TextOverflow.StartEllipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** A file, with its line numbers and a search that jumps from one find to the next. */
@Composable
private fun Code(text: String) {
    val cs = MaterialTheme.colorScheme
    // Squeezed files are one enormous line, which nothing could lay out: it is shown in pieces, under one number.
    val lines = remember(text) {
        text.split('\n').flatMapIndexed { n, l ->
            if (l.length <= 1500) listOf(n + 1 to l)
            else l.chunked(1500).mapIndexed { i, c -> (if (i == 0) n + 1 else 0) to c }
        }
    }
    var find by remember(text) { mutableStateOf("") }
    var at by remember(text, find) { mutableIntStateOf(-1) }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val hits = remember(lines, find) {
        if (find.length < 2) emptyList()
        else lines.indices.filter { lines[it].second.contains(find, true) }
    }
    fun go(by: Int) {
        if (hits.isNotEmpty()) {
            at = (at + by + hits.size) % hits.size
            scope.launch { list.scrollToItem((hits[at] - 1).coerceAtLeast(0)) }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Field(
            find,
            { find = it },
            "Search".t,
            Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            trailing = if (find.length < 2) null else ({
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${at + 1}/${hits.size}", style = mono)
                    IconButton(onClick = { go(1) }) { MIcon(Sym.KeyboardArrowDown, "Next".t) }
                }
            }),
        ) { go(1) }
        SelectionContainer(Modifier.weight(1f)) {
            LazyColumn(
                Modifier.fillMaxSize(),
                list,
                contentPadding = PaddingValues(bottom = 12.dp),
            ) {
                itemsIndexed(lines) { i, (n, l) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(if (at >= 0 && hits.getOrNull(at) == i) cs.secondaryContainer else Color.Transparent)
                            .padding(end = 12.dp),
                    ) {
                        DisableSelection {
                            Text(
                                if (n > 0) "$n" else "",
                                style = mono,
                                color = cs.onSurfaceVariant,
                                textAlign = TextAlign.End,
                                modifier = Modifier.width(44.dp).padding(end = 8.dp),
                            )
                        }
                        Text(l, style = mono, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}
