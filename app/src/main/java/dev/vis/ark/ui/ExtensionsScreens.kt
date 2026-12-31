package dev.vis.ark.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.vis.ark.MainActivity
import dev.vis.ark.browser.AddonImport
import dev.vis.ark.browser.Addons
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Engine
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.mozilla.geckoview.WebExtension

internal enum class AddonFilter { ALL, ON, OFF }

internal fun filterInstalledExtensions(
    extensions: List<WebExtension>,
    filter: AddonFilter,
): List<WebExtension> = when (filter) {
    AddonFilter.ALL -> extensions
    AddonFilter.ON -> extensions.filter { it.metaData.enabled }
    AddonFilter.OFF -> extensions.filter { !it.metaData.enabled }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun ExtensionsScreen(
    onBack: () -> Unit,
    onOpenTab: () -> Unit = onBack,
    isActive: Boolean = true,
) {
    var selectedExtensionId by rememberSaveable { mutableStateOf<String?>(null) }
    val motion = MaterialTheme.motionScheme
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    AnimatedContent(
        targetState = selectedExtensionId,
        label = "extensionsNav",
        transitionSpec = {
            if (targetState != null) {
                (slideInHorizontally(motion.defaultSpatialSpec()) { it / 4 } + fadeIn(motion.defaultEffectsSpec())) togetherWith
                    slideOutHorizontally(motion.fastSpatialSpec()) { -it / 8 }
            } else {
                slideInHorizontally(motion.fastSpatialSpec()) { -it / 8 } togetherWith
                    (slideOutHorizontally(motion.defaultSpatialSpec()) { it / 4 } + fadeOut(motion.fastEffectsSpec()))
            }
        },
    ) { extId ->
        if (extId != null) {
            ExtensionDetailScreen(
                extensionId = extId,
                onBack = { selectedExtensionId = null },
                onOpenTab = {
                    selectedExtensionId = null
                    onOpenTab()
                },
                handleBack = isActive,
            )
        } else {
            ExtensionsHomeScreen(
                onBack = onBack,
                onOpenTab = onOpenTab,
                onOpenDetail = {
                    keyboard?.hide()
                    focusManager.clearFocus()
                    selectedExtensionId = it.id
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun ExtensionsHomeScreen(
    onBack: () -> Unit,
    onOpenTab: () -> Unit,
    onOpenDetail: (WebExtension) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<String?>(null) }
    var importingFile by remember { mutableStateOf(false) }
    var showLinkDialog by remember { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf(AddonFilter.ALL) }
    var query by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Addons.Found>?>(null) }
    var searchError by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var dragItemIndex by remember { mutableIntStateOf(-1) }
    val itemHeights = remember { mutableStateMapOf<String, Float>() }
    val haptics = LocalHapticFeedback.current
    val listState = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val imeBottomPx = WindowInsets.ime.getBottom(density)
    val imeVisible = imeBottomPx > 0
    var lastImeBottomPx by remember { mutableIntStateOf(0) }
    var searchFocused by remember { mutableStateOf(false) }

    val allExtensions = Engine.extensions
    val onCount = allExtensions.count { it.metaData.enabled }
    val offCount = allExtensions.size - onCount
    val visibleExtensions = remember(allExtensions.toList(), allExtensions.map { it.metaData.enabled }, filter) {
        filterInstalledExtensions(allExtensions, filter)
    }
    val canReorder = filter == AddonFilter.ALL && allExtensions.size > 1
    val hasUserscripts = allExtensions.any { e ->
        (e.metaData.name ?: e.id).contains("monkey", ignoreCase = true)
    }

    // Dynamic index of the search field item inside LazyColumn
    val searchFieldIndex = 1 + // hero
        1 + // show_addons_in_menu
        (if (allExtensions.isNotEmpty()) 1 else 0) + // filter chips
        (if (allExtensions.isNotEmpty()) 1 + visibleExtensions.size.coerceAtLeast(1) else 0) + // installed section + rows/empty
        (if (!hasUserscripts) 1 else 0) + // userscript hint
        1 // "Get add-ons" label

    LaunchedEffect(Unit) { Engine.refreshExtensions() }
    LaunchedEffect(query) {
        delay(if (query.isBlank()) 0 else 400)
        searchError = false
        found = runCatching { Addons.search(query) }.onFailure { searchError = true }.getOrNull()
    }
    LaunchedEffect(searchFocused, imeVisible, query, found, searchError) {
        if (searchFocused && imeVisible) {
            runCatching { listState.animateScrollToItem(searchFieldIndex) }
        }
    }
    LaunchedEffect(searchFocused, imeBottomPx) {
        val growing = imeBottomPx > lastImeBottomPx
        lastImeBottomPx = imeBottomPx
        if (searchFocused && growing && imeBottomPx > 0) {
            runCatching { listState.scrollToItem(searchFieldIndex) }
        }
    }

    fun install(name: String, xpi: String) {
        busy = name
        Engine.install(xpi) { err ->
            busy = null
            val cancelled = (err as? WebExtension.InstallException)?.code ==
                WebExtension.InstallException.ErrorCodes.ERROR_USER_CANCELED
            if (err == null) {
                Browser.host?.snack("%s added".t(name))
            } else if (!cancelled) {
                Browser.host?.snack("Couldn't add %s: %s".t(name, err.message ?: ""))
            }
        }
    }

    fun importFromUri(uri: android.net.Uri) {
        if (importingFile) return
        importingFile = true
        scope.launch {
            val prepared = runCatching {
                withContext(Dispatchers.IO) { AddonImport.prepareFromUri(ctx, uri) }
            }
            prepared.onFailure { err ->
                importingFile = false
                val fallbackName = AddonImport.resolveDisplayName(ctx, uri)
                Browser.host?.snack(AddonImport.formatInstallError(fallbackName, err))
            }.onSuccess { pkg ->
                Engine.installFromFile(pkg.file) { ext, err ->
                    importingFile = false
                    val cancelled = (err as? WebExtension.InstallException)?.code ==
                        WebExtension.InstallException.ErrorCodes.ERROR_USER_CANCELED
                    if (err == null) {
                        val addedName = ext?.metaData?.name?.takeIf { it.isNotBlank() } ?: pkg.displayName
                        Browser.host?.snack("%s added".t(addedName))
                    } else if (!cancelled) {
                        Browser.host?.snack(AddonImport.formatInstallError(pkg.displayName, err))
                    }
                }
            }
        }
    }

    val fallbackFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importFromUri(uri)
    }

    fun launchFilePicker() {
        if (busy != null || importingFile) return
        val act = ctx as? MainActivity
        if (act != null) {
            act.pickExtensionFile { uri -> if (uri != null) importFromUri(uri) }
        } else {
            runCatching { fallbackFilePicker.launch(arrayOf("*/*")) }
        }
    }

    FullScreen(
        title = "Add-ons".t,
        onBack = onBack,
        actions = {
            IconButton(
                onClick = {
                    if (refreshing) return@IconButton
                    refreshing = true
                    Engine.refreshExtensions()
                    scope.launch {
                        searchError = false
                        found = runCatching { Addons.search(query) }.onFailure { searchError = true }.getOrNull()
                        refreshing = false
                    }
                },
                modifier = Modifier.testTag("addons_refresh_button"),
            ) {
                if (refreshing) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                } else {
                    MIcon(Sym.Refresh, "Refresh".t)
                }
            }
        },
    ) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = if (imeVisible) 24.dp else 40.dp),
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            // 1. Ark-style Hero Card with Browse Addon + From file + From link
            item(key = "addons_hero") {
                val (badgeBg, badgeFg) = primaryBadgeColors(cs)
                Surface(
                    shape = RoundedCornerShape(rd(32.dp)),
                    color = cs.surfaceContainerHigh.glassy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .testTag("addons_hero_card"),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    listOf(cs.primary.copy(alpha = 0.20f), Color.Transparent),
                                ),
                            )
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(54.dp)
                                .clip(RoundedCornerShape(rd(18.dp)))
                                .background(badgeBg),
                            contentAlignment = Alignment.Center,
                        ) {
                            MIcon(Sym.Extension, contentDescription = null, modifier = Modifier.size(28.dp), tint = badgeFg)
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "Add-ons".t,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (allExtensions.isEmpty()) {
                                "No add-ons installed".t
                            } else {
                                "%d on · %d off".t(onCount, offCount)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(
                            onClick = {
                                Browser.newTab("https://addons.mozilla.org/android/")
                                onOpenTab()
                            },
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = cs.primary,
                                contentColor = cs.onPrimary,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("addons_browse_button"),
                        ) {
                            MIcon(Sym.OpenInBrowser, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Browse Addon".t,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            val fontScale = density.fontScale
                            val stack = maxWidth < 290.dp || fontScale >= 1.35f
                            if (stack) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    HeroSecondaryPill(
                                        icon = Sym.FolderOpen,
                                        label = "From file".t,
                                        loading = importingFile,
                                        enabled = busy == null && !importingFile,
                                        modifier = Modifier.fillMaxWidth().testTag("addons_import_file_card"),
                                        onClick = ::launchFilePicker,
                                    )
                                    HeroSecondaryPill(
                                        icon = Sym.Link,
                                        label = "From link".t,
                                        loading = false,
                                        enabled = busy == null && !importingFile,
                                        modifier = Modifier.fillMaxWidth().testTag("addons_import_link_button"),
                                        onClick = { showLinkDialog = true },
                                    )
                                }
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    HeroSecondaryPill(
                                        icon = Sym.FolderOpen,
                                        label = "From file".t,
                                        loading = importingFile,
                                        enabled = busy == null && !importingFile,
                                        modifier = Modifier.weight(1f).testTag("addons_import_file_card"),
                                        onClick = ::launchFilePicker,
                                    )
                                    HeroSecondaryPill(
                                        icon = Sym.Link,
                                        label = "From link".t,
                                        loading = false,
                                        enabled = busy == null && !importingFile,
                                        modifier = Modifier.weight(1f).testTag("addons_import_link_button"),
                                        onClick = { showLinkDialog = true },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 2. Global menu toggle row (preserved Ark setting)
            item(key = "show_addons_in_menu") {
                ToggleRow(
                    title = "Show add-ons in menu".t,
                    checked = Prefs.showAddonsInMenu,
                    index = 0,
                    count = 1,
                    subtitle = "Show add-on buttons at the bottom of the menu".t,
                    modifier = Modifier
                        .padding(top = 12.dp)
                        .testTag("addons_show_in_menu_toggle"),
                ) { Prefs.showAddonsInMenu = it }
            }

            // 3. Filter chips (All / On / Off)
            if (allExtensions.isNotEmpty()) {
                item(key = "addons_filter_chips") {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        AddonFilterChip(
                            label = "All".t,
                            count = allExtensions.size,
                            selected = filter == AddonFilter.ALL,
                            testTag = "addons_filter_all",
                        ) { filter = AddonFilter.ALL }
                        AddonFilterChip(
                            label = "On".t,
                            count = onCount,
                            selected = filter == AddonFilter.ON,
                            testTag = "addons_filter_on",
                        ) { filter = AddonFilter.ON }
                        AddonFilterChip(
                            label = "Off".t,
                            count = offCount,
                            selected = filter == AddonFilter.OFF,
                            testTag = "addons_filter_off",
                        ) { filter = AddonFilter.OFF }
                    }
                }

                // 4. Installed section header
                item(key = "addons_installed_header") {
                    val subtitle = if (canReorder) " · " + "Drag to reorder".t else ""
                    SectionLabel("Installed".t + subtitle)
                }

                if (visibleExtensions.isEmpty()) {
                    item(key = "addons_installed_empty_filter") {
                        Surface(
                            shape = segmentShape(0, 1),
                            color = cs.surfaceContainerHighest.glassy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = if (filter == AddonFilter.ON) "No enabled add-ons".t else "No disabled add-ons".t,
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
                            )
                        }
                    }
                } else {
                    itemsIndexed(visibleExtensions, key = { _, e -> e.id }) { i, e ->
                        val md = e.metaData
                        val isDragging = draggingId == e.id
                        val report = remember(e.id, md.requiredPermissions, md.requiredOrigins) {
                            Addons.inspectPermissions(md.requiredPermissions.toList(), md.requiredOrigins.toList())
                        }
                        val riskPalette = resolveAddonRiskPalette(report.riskLevel, cs)
                        val cardShape = if (isDragging) {
                            RoundedCornerShape(rd(20.dp))
                        } else {
                            segmentShape(i, visibleExtensions.size)
                        }

                        Surface(
                            onClick = { if (draggingId == null) onOpenDetail(e) },
                            shape = cardShape,
                            color = if (isDragging) cs.surfaceContainerHigh else cs.surfaceContainerHighest.glassy,
                            shadowElevation = if (isDragging) 8.dp else 0.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 2.dp)
                                .zIndex(if (isDragging) 10f else 0f)
                                .graphicsLayer {
                                    translationY = if (isDragging) dragOffsetY else 0f
                                    scaleX = if (isDragging) 1.02f else 1f
                                    scaleY = if (isDragging) 1.02f else 1f
                                }
                                .onGloballyPositioned { coords ->
                                    itemHeights[e.id] = coords.size.height.toFloat()
                                }
                                .clip(cardShape)
                                .testTag("addon_item_${e.id}"),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        start = if (canReorder) 4.dp else 14.dp,
                                        end = 14.dp,
                                        top = 12.dp,
                                        bottom = 12.dp,
                                    ),
                            ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (canReorder) {
                                            Box(
                                                modifier = Modifier
                                                    .size(48.dp)
                                                    .pointerInput(e.id) {
                                                        detectDragGestures(
                                                            onDragStart = {
                                                                draggingId = e.id
                                                                dragItemIndex = Engine.extensions.indexOfFirst { it.id == e.id }
                                                                dragOffsetY = 0f
                                                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                            },
                                                            onDrag = { change, dragAmount ->
                                                                val dId = draggingId ?: return@detectDragGestures
                                                                if (dId != e.id) return@detectDragGestures
                                                                change.consume()
                                                                dragOffsetY += dragAmount.y
                                                                val curIdx = dragItemIndex
                                                                val height = (itemHeights[e.id] ?: 110f).coerceAtLeast(48f)
                                                                val threshold = height * 0.5f
                                                                if (dragOffsetY > threshold && curIdx < Engine.extensions.lastIndex) {
                                                                    val target = curIdx + 1
                                                                    Engine.reorderExtensions(curIdx, target)
                                                                    dragItemIndex = target
                                                                    dragOffsetY -= height
                                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                                } else if (dragOffsetY < -threshold && curIdx > 0) {
                                                                    val target = curIdx - 1
                                                                    Engine.reorderExtensions(curIdx, target)
                                                                    dragItemIndex = target
                                                                    dragOffsetY += height
                                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                                }
                                                            },
                                                            onDragEnd = {
                                                                draggingId = null
                                                                dragOffsetY = 0f
                                                                dragItemIndex = -1
                                                                Prefs.saveAddonOrder(Engine.extensions.map { it.id })
                                                            },
                                                            onDragCancel = {
                                                                draggingId = null
                                                                dragOffsetY = 0f
                                                                dragItemIndex = -1
                                                                Prefs.saveAddonOrder(Engine.extensions.map { it.id })
                                                            },
                                                        )
                                                    }
                                                    .testTag("addon_drag_handle_${e.id}"),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                MIcon(
                                                    name = Sym.DragHandle,
                                                    contentDescription = "Drag to reorder".t,
                                                    tint = if (isDragging) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.65f),
                                                    modifier = Modifier.size(22.dp),
                                                )
                                            }
                                        }
                                        Surface(
                                            shape = RoundedCornerShape(rd(14.dp)),
                                            color = cs.surface,
                                            modifier = Modifier
                                                .size(44.dp)
                                                .graphicsLayer { alpha = if (md.enabled) 1f else 0.55f },
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                AddonIcon(md.icon, 28.dp)
                                            }
                                        }
                                        Spacer(Modifier.width(10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                text = md.name ?: e.id,
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (md.enabled) cs.onSurface else cs.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            val metaLine = buildString {
                                                append("v${md.version}")
                                                md.creatorName?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
                                                if (md.allowedInPrivateBrowsing) append(" · " + "private".t)
                                            }
                                            Text(
                                                text = metaLine,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = cs.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        ArkAddonSwitch(
                                            checked = md.enabled,
                                            onCheckedChange = { on ->
                                                toggleExtensionEnabled(Engine.runtime.webExtensionController, e, on)
                                            },
                                            modifier = Modifier.testTag("addon_switch_${e.id}"),
                                        )
                                    }
                                val footerStartPadding = if (canReorder) 12.dp else 0.dp
                                md.description?.takeIf { it.isNotBlank() }?.let { desc ->
                                    Text(
                                        text = desc,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(start = footerStartPadding, top = 6.dp),
                                    )
                                }
                                Spacer(Modifier.height(8.dp))
                                Box(Modifier.padding(start = footerStartPadding)) {
                                    AddonRiskPill(report.riskLevel, report.headline)
                                }
                            }
                        }
                    }
                }
            }

            // 5. Violentmonkey hint (preserved)
            if (!hasUserscripts) {
                item(key = "extensions_userscripts_hint") {
                    ClickRow(
                        "Run userscripts with Violentmonkey".t,
                        "Customise websites with open-source userscripts · tap to search".t,
                        0,
                        1,
                        modifier = Modifier
                            .padding(top = 12.dp)
                            .testTag("extensions_userscripts_hint"),
                    ) {
                        query = "Violentmonkey"
                        scope.launch { runCatching { listState.animateScrollToItem(searchFieldIndex) } }
                    }
                }
            }

            // 6. Get add-ons inline search & results (NO duplicate bottom "Open addons.mozilla.org" button)
            item(key = "addons_get_header") { SectionLabel("Get add-ons".t) }
            item(key = "addons_search_field") {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search addons.mozilla.org".t, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    shape = CircleShape,
                    leadingIcon = { MIcon(Sym.Search, null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton({ query = "" }) { MIcon(Sym.Close, "Clear".t) }
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        keyboard?.hide()
                        focusManager.clearFocus()
                    }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp)
                        .onFocusChanged { searchFocused = it.isFocused }
                        .testTag("addons_search_input"),
                )
            }

            val list = found
            when {
                searchError -> item(key = "addons_search_error") {
                    Text(
                        "Couldn't reach addons.mozilla.org. Check your connection.".t,
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp),
                    )
                }
                list == null -> item(key = "addons_search_loading") {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        LoadingIndicator()
                    }
                }
                list.isEmpty() -> item(key = "addons_search_empty") {
                    Text(
                        "Nothing found.".t,
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp),
                    )
                }
                else -> itemsIndexed(list, key = { _, f -> "f" + f.guid }) { i, f ->
                    val installed = allExtensions.any { it.id == f.guid }
                    Surface(
                        shape = segmentShape(i, list.size),
                        color = cs.surfaceContainerLow.glassy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 2.dp)
                            .testTag("addon_catalog_${f.guid}"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(rd(12.dp)),
                                color = cs.surface,
                                modifier = Modifier.size(38.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    if (f.icon != null) {
                                        NetImage(f.icon, Modifier.size(30.dp).clip(RoundedCornerShape(rd(8.dp))))
                                    } else {
                                        MIcon(Sym.Extension, null, Modifier.size(20.dp), tint = cs.primary)
                                    }
                                }
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    f.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = cs.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (f.summary.isNotBlank()) {
                                    Text(
                                        f.summary,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    (if (f.rating > 0) "★ %.1f · ".format(f.rating) else "") + "%,d users".t(f.users),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            FilledTonalButton(
                                enabled = !installed && busy == null,
                                onClick = { install(f.name, f.xpi) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("addon_add_button_${f.guid}"),
                            ) {
                                Text(
                                    text = if (installed) "Added".t else if (busy == f.name) "…" else "Add".t,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showLinkDialog) {
        InstallFromLinkDialog(
            onDismiss = { showLinkDialog = false },
            onInstallUrl = { rawLink, onError ->
                val target = Addons.parseInstallLink(rawLink)
                when (target) {
                    is Addons.LinkTarget.Invalid -> onError(target.reason)
                    is Addons.LinkTarget.DirectXpi -> {
                        showLinkDialog = false
                        val guessedName = rawLink.substringAfterLast('/').substringBefore('?').ifBlank { "Extension".t }
                        install(guessedName, target.url)
                    }
                    is Addons.LinkTarget.AmoLookup -> {
                        scope.launch {
                            val resolved = runCatching {
                                withContext(Dispatchers.IO) { Addons.lookupBySlugOrGuidBlocking(target.slugOrGuid) }
                            }.getOrNull()
                            if (resolved == null) {
                                onError("Couldn't find that add-on on addons.mozilla.org".t)
                            } else {
                                showLinkDialog = false
                                install(resolved.name, resolved.xpi)
                            }
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun HeroSecondaryPill(
    icon: String,
    label: String,
    loading: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val bg = cs.secondaryContainer
    val fg = if (enabled) cs.onSecondaryContainer else cs.onSecondaryContainer.copy(alpha = 0.42f)
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = bg,
        modifier = modifier.heightIn(min = 48.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (loading) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp), color = fg)
            } else {
                MIcon(icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = fg)
            }
            Spacer(Modifier.width(7.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = fg,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AddonFilterChip(
    label: String,
    count: Int,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) cs.primary else cs.surfaceContainerHighest.glassy,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .testTag(testTag),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) cs.onPrimary else cs.onSurface,
                maxLines = 1,
                softWrap = false,
            )
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) cs.onPrimary.copy(alpha = 0.85f) else cs.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun InstallFromLinkDialog(
    onDismiss: () -> Unit,
    onInstallUrl: (String, onError: (String) -> Unit) -> Unit,
) {
    var link by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var submitting by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        icon = { MIcon(Sym.Link, null) },
        title = { Text("Install from link".t) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Paste an https:// .xpi link or an addons.mozilla.org addon page".t,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = link,
                    onValueChange = {
                        link = it
                        error = null
                    },
                    placeholder = { Text("https://addons.mozilla.org/...", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    shape = CircleShape,
                    isError = error != null,
                    enabled = !submitting,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (link.isNotBlank() && !submitting) {
                                submitting = true
                                onInstallUrl(link) { msg ->
                                    submitting = false
                                    error = msg
                                }
                            }
                        },
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("addons_link_input"),
                )
                error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = link.isNotBlank() && !submitting,
                onClick = {
                    submitting = true
                    onInstallUrl(link) { msg ->
                        submitting = false
                        error = msg
                    }
                },
                modifier = Modifier.testTag("addons_link_install_button"),
            ) {
                if (submitting) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                } else {
                    Text("Install".t, maxLines = 1, softWrap = false)
                }
            }
        },
        dismissButton = {
            TextButton(enabled = !submitting, onClick = onDismiss) {
                Text("Cancel".t, maxLines = 1, softWrap = false)
            }
        },
        properties = arkDialogProperties(),
    )
}
