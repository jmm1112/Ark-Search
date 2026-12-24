@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package dev.vis.ark.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import dev.vis.ark.MainActivity
import dev.vis.ark.browser.Browser
import dev.vis.ark.data.Prefs
import dev.vis.ark.data.Profiles
import dev.vis.ark.security.WindowSecurityPolicy
import dev.vis.ark.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Decoded profile pictures, by file and the time it was set, so lists don't decode them again. */
private val avatarCache = HashMap<String, ImageBitmap>()

/** Where a picture just picked waits until the profile is saved. */
private const val PENDING_PHOTO = -1

private val PROFILE_SYMBOLS = listOf("💼", "🏠", "🎓", "🎮", "🛒", "✈️", "🎵", "❤️", "⭐", "🌙")

/** The profile's picture if it has one, otherwise its symbol or initial styled with the active app theme colour. [fileId] picks another picture file (a pending one). */
@Composable
internal fun ProfileAvatar(p: Profiles.Profile, size: Dp, fileId: Int = p.id) {
    val ctx = LocalContext.current
    val cacheKey = "$fileId@${p.photo}"
    val img = if (p.photo == 0L) null else {
        val loaded = remember(cacheKey) { mutableStateOf(avatarCache[cacheKey]) }
        LaunchedEffect(cacheKey) {
            if (loaded.value == null) loaded.value = withContext(Dispatchers.IO) {
                val f = Profiles.photoFile(ctx, fileId)
                if (f.exists()) android.graphics.BitmapFactory.decodeFile(f.path)?.asImageBitmap() else null
            }?.also { bmp ->
                avatarCache.keys.removeAll { it.startsWith("$fileId@") && it != cacheKey }
                avatarCache[cacheKey] = bmp
            }
        }
        loaded.value
    }
    img?.let {
        Image(it, null, Modifier.size(size).clip(MaterialShapes.Cookie9Sided.toShape()), contentScale = ContentScale.Crop)
        return
    }
    val cs = MaterialTheme.colorScheme
    Box(Modifier.size(size).clip(MaterialShapes.Cookie9Sided.toShape()).background(cs.primary), contentAlignment = Alignment.Center) {
        if (p.symbol.isBlank()) {
            Text(
                p.name.firstOrNull()?.uppercase() ?: "?",
                color = cs.onPrimary,
                style = if (size >= 64.dp) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleMedium,
            )
        } else {
            Text(
                p.symbol,
                color = cs.onPrimary,
                maxLines = 1,
                softWrap = false,
                fontSize = with(LocalDensity.current) { (size * 0.5f).toSp() },
            )
        }
    }
}

/** The last whole character of what was typed: one emoji (however many code points it takes) or one letter. */
internal fun lastGrapheme(text: String): String {
    val t = text.trim()
    val b = java.text.BreakIterator.getCharacterInstance().apply { setText(t) }
    val end = b.last()
    val start = b.previous()
    return if (start == java.text.BreakIterator.DONE) "" else t.substring(start, end)
}

private sealed interface ProfileEditorMode {
    data object Closed : ProfileEditorMode
    data object Create : ProfileEditorMode
    data class Edit(val profile: Profiles.Profile) : ProfileEditorMode
}

/** Full-screen Profiles management and editor, preserving all profile switching, photo/symbol/color, and biometric lock features. */
@Composable
fun ProfilesScreen(
    activity: MainActivity,
    onBack: () -> Unit,
    onSwitched: () -> Unit,
    isActive: Boolean = true,
) {
    Profiles.load()
    val cs = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    var editor by remember { mutableStateOf<ProfileEditorMode>(ProfileEditorMode.Closed) }
    var deleting by remember { mutableStateOf<Profiles.Profile?>(null) }

    AnimatedContent(
        targetState = editor,
        transitionSpec = { fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec()) },
        label = "profiles_editor_transition",
    ) { mode ->
        when (mode) {
            ProfileEditorMode.Closed -> {
                val active = Profiles.current
                val allProfiles = Profiles.list.toList()
                FullScreen(
                    title = "Profiles".t,
                    onBack = onBack,
                ) {
                    LazyColumn(
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 48.dp),
                        modifier = Modifier.fillMaxSize().navigationBarsPadding(),
                    ) {
                        // Active profile hero card
                        item(key = "active_profile_hero") {
                            val accent = cs.primary
                            Surface(
                                shape = RoundedCornerShape(rd(32.dp)),
                                color = cs.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth().testTag("active_profile_hero_card"),
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .background(
                                            Brush.horizontalGradient(
                                                listOf(accent.copy(alpha = 0.18f), Color.Transparent),
                                            ),
                                        )
                                        .padding(20.dp),
                                ) {
                                    Column(Modifier.fillMaxWidth()) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            ProfileAvatar(active, 64.dp)
                                            Spacer(Modifier.width(14.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    active.name,
                                                    style = MaterialTheme.typography.headlineSmall,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Spacer(Modifier.height(2.dp))
                                                Text(
                                                    "Currently browsing with this profile".t,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = cs.onSurfaceVariant,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            Spacer(Modifier.width(8.dp))
                                            FilledTonalButton(
                                                onClick = { editor = ProfileEditorMode.Edit(active) },
                                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                                modifier = Modifier.heightIn(min = 48.dp).testTag("edit_active_profile_button"),
                                            ) {
                                                MIcon(Sym.Edit, null, Modifier.size(18.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text(
                                                    "Edit".t,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                )
                                            }
                                        }
                                        Spacer(Modifier.height(14.dp))
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Surface(shape = CircleShape, color = cs.primaryContainer) {
                                                Text(
                                                    "Active".t,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = cs.onPrimaryContainer,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                                )
                                            }
                                            if (active.locked) {
                                                Surface(shape = CircleShape, color = cs.secondaryContainer) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                                    ) {
                                                        MIcon(Sym.Lock, null, Modifier.size(14.dp), tint = cs.onSecondaryContainer)
                                                        Spacer(Modifier.width(5.dp))
                                                        Text(
                                                            "Locked".t,
                                                            style = MaterialTheme.typography.labelMedium,
                                                            color = cs.onSecondaryContainer,
                                                            maxLines = 1,
                                                            softWrap = false,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        item { SectionLabel("All profiles".t) }

                        itemsIndexed(allProfiles, key = { _, p -> p.id }) { index, p ->
                            val isCurrent = p.id == Prefs.profile
                            val topCorner = if (index == 0) rd(24.dp) else rd(8.dp)
                            val bottomCorner = if (index == allProfiles.lastIndex) rd(24.dp) else rd(8.dp)
                            Surface(
                                shape = RoundedCornerShape(
                                    topStart = topCorner,
                                    topEnd = topCorner,
                                    bottomStart = bottomCorner,
                                    bottomEnd = bottomCorner,
                                ),
                                color = if (isCurrent) cs.surfaceContainerHighest else cs.surfaceContainerHigh,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = if (index == allProfiles.lastIndex) 0.dp else 3.dp)
                                    .clip(
                                        RoundedCornerShape(
                                            topStart = topCorner,
                                            topEnd = topCorner,
                                            bottomStart = bottomCorner,
                                            bottomEnd = bottomCorner,
                                        ),
                                    )
                                    .clickable {
                                        if (!isCurrent) {
                                            activity.openProfile(p) {
                                                Browser.host?.snack("Switched to %s".t(p.name))
                                                onSwitched()
                                            }
                                        }
                                    }
                                    .testTag("profile_row_${p.id}"),
                            ) {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 72.dp)
                                        .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    ProfileAvatar(p, 46.dp)
                                    Spacer(Modifier.width(14.dp))
                                    Column(Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                p.name,
                                                style = MaterialTheme.typography.titleMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false),
                                            )
                                            if (p.locked) {
                                                MIcon(
                                                    Sym.Lock,
                                                    "Locked".t,
                                                    Modifier.padding(start = 6.dp).size(16.dp),
                                                    tint = cs.onSurfaceVariant,
                                                )
                                            }
                                        }
                                        Text(
                                            text = buildString {
                                                append(
                                                    if (isCurrent) "In use".t
                                                    else "Tap to switch".t,
                                                )
                                                if (p.locked) append(" · " + "Locked".t)
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (isCurrent) cs.primary else cs.onSurfaceVariant,
                                        )
                                    }
                                    if (isCurrent) {
                                        Box(
                                            Modifier
                                                .padding(end = 4.dp)
                                                .size(32.dp)
                                                .clip(CircleShape)
                                                .background(cs.primaryContainer),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            MIcon(Sym.Check, "In use".t, Modifier.size(18.dp), tint = cs.onPrimaryContainer)
                                        }
                                    }
                                    IconButton(
                                        onClick = { editor = ProfileEditorMode.Edit(p) },
                                        modifier = Modifier.testTag("profile_edit_button_${p.id}"),
                                    ) {
                                        MIcon(Sym.Edit, "Edit %s".t(p.name), tint = cs.onSurfaceVariant)
                                    }
                                    if (p.id != 0 && !isCurrent) {
                                        IconButton(
                                            onClick = { deleting = p },
                                            modifier = Modifier.testTag("profile_delete_button_${p.id}"),
                                        ) {
                                            MIcon(Sym.Delete, "Delete %s".t(p.name), tint = cs.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }

                        if (allProfiles.size < Profiles.MAX) {
                            item {
                                Spacer(Modifier.height(14.dp))
                                Button(
                                    onClick = { editor = ProfileEditorMode.Create },
                                    shape = CircleShape,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 52.dp)
                                        .testTag("add_profile_button"),
                                ) {
                                    MIcon(Sym.Add, null, Modifier.size(20.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Add profile".t)
                                }
                            }
                        }

                        item { SectionLabel("How profiles work".t) }
                        item {
                            SettingBlock("Separate browsing, shared settings".t, 0, 1) {
                                Text(
                                    "Each profile keeps its own open tabs, history, cookies, and website sign-ins, and can have its own biometric lock. App settings, saved passwords, pinned sites, and spaces stay shared.".t,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            ProfileEditorMode.Create, is ProfileEditorMode.Edit -> {
                val target = (mode as? ProfileEditorMode.Edit)?.profile
                ProfileEditorFullScreen(
                    activity = activity,
                    profile = target,
                    isActive = isActive && editor != ProfileEditorMode.Closed,
                    onCancel = { editor = ProfileEditorMode.Closed },
                    onSaved = { editor = ProfileEditorMode.Closed },
                    onRequestDelete = { p ->
                        editor = ProfileEditorMode.Closed
                        deleting = p
                    },
                )
            }
        }
    }

    deleting?.let { p ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            icon = { MIcon(Sym.Delete, null, tint = cs.error) },
            title = { Text("Delete %s?".t(p.name)) },
            text = { Text("Its tabs, history, cookies and sign-ins are erased. This can't be undone.".t) },
            confirmButton = {
                TextButton(
                    onClick = {
                        val delete = { Profiles.delete(activity, p.id); deleting = null }
                        // A locked profile can't be erased without authentication.
                        if (p.locked && activity.canAuthenticate()) {
                            activity.authenticate("Delete %s".t(p.name), "Confirm it's you".t) { ok -> if (ok) delete() }
                        } else {
                            delete()
                        }
                    },
                    modifier = Modifier.testTag("profile_confirm_delete_button"),
                ) { Text("Delete".t, color = cs.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text("Cancel".t) }
            },
            properties = arkDialogProperties(),
        )
    }
}

@Composable
private fun ProfileEditorFullScreen(
    activity: MainActivity,
    profile: Profiles.Profile?,
    isActive: Boolean,
    onCancel: () -> Unit,
    onSaved: () -> Unit,
    onRequestDelete: (Profiles.Profile) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val themeColorArgb = cs.primary.toArgb()
    val scope = rememberCoroutineScope()
    var name by remember(profile?.id) { mutableStateOf(profile?.name ?: "") }
    var photo by remember(profile?.id) { mutableLongStateOf(profile?.photo ?: 0L) }
    var pending by remember(profile?.id) { mutableStateOf(false) }
    var loadingPhoto by remember(profile?.id) { mutableStateOf(false) }
    var symbol by remember(profile?.id) { mutableStateOf(profile?.symbol ?: "") }
    var kind by remember(profile?.id) { mutableIntStateOf(if (photo != 0L) 2 else if (symbol.isNotBlank()) 1 else 0) }
    var lock by remember(profile?.id) { mutableStateOf(profile?.locked ?: false) }
    val canLock = activity.canAuthenticate()

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        activity.ownSheet(false)
        if (uri == null) return@rememberLauncherForActivityResult
        loadingPhoto = true
        scope.launch {
            val t = withContext(Dispatchers.IO) { Profiles.importPhoto(activity, PENDING_PHOTO, uri) }
            loadingPhoto = false
            if (t != null) {
                photo = t
                pending = true
            } else {
                Browser.host?.snack("Couldn't open that picture".t)
            }
        }
    }

    val close = {
        if (pending) Profiles.removePhoto(activity, PENDING_PHOTO)
        onCancel()
    }

    val saveProfile = {
        val saved = profile?.copy(name = name.trim(), color = themeColorArgb) ?: Profiles.add(name, themeColorArgb)
        if (saved != null) {
            val pendingFile = Profiles.photoFile(activity, PENDING_PHOTO)
            val stamp = when {
                kind != 2 || photo == 0L -> {
                    Profiles.removePhoto(activity, saved.id)
                    0L
                }
                pending && pendingFile.renameTo(Profiles.photoFile(activity, saved.id).also { it.delete() }) -> photo
                pending -> 0L
                else -> photo
            }
            if (pending) Profiles.removePhoto(activity, PENDING_PHOTO)
            Profiles.update(saved.copy(photo = stamp, symbol = if (kind == 1) symbol else "", locked = lock))
            activity.applyWindowSecurity()
            WindowSecurityPolicy.reapplyAllActiveActivities(isPrivateTabActive = Browser.current?.private == true)
        }
        pending = false
        onSaved()
    }

    val preview = (profile ?: Profiles.Profile(PENDING_PHOTO, "", themeColorArgb))
        .copy(name = name.ifBlank { "Profile".t }, color = themeColorArgb, photo = if (kind == 2) photo else 0L, symbol = if (kind == 1) symbol else "")

    FullScreen(
        title = if (profile == null) "New profile".t else "Edit profile".t,
        onBack = close,
        handleBack = isActive,
        actions = {
            Button(
                onClick = saveProfile,
                enabled = name.isNotBlank() && !loadingPhoto,
                modifier = Modifier.heightIn(min = 48.dp).testTag("profile_save_button"),
            ) {
                Text(if (profile == null) "Create".t else "Save".t)
            }
        },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, bottom = 48.dp),
        ) {
            // Live avatar preview hero card
            Surface(
                shape = RoundedCornerShape(rd(32.dp)),
                color = cs.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(cs.primary.copy(alpha = 0.20f), Color.Transparent),
                            ),
                        )
                        .padding(vertical = 24.dp, horizontal = 20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(contentAlignment = Alignment.Center) {
                            ProfileAvatar(preview, 88.dp, fileId = if (pending) PENDING_PHOTO else preview.id)
                            if (loadingPhoto) LoadingIndicator(Modifier.size(44.dp))
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(
                            name.trim().ifBlank { "New profile".t },
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (lock) {
                            Spacer(Modifier.height(4.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                MIcon(Sym.Lock, null, Modifier.size(14.dp), tint = cs.primary)
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    "Locked".t,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.primary,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // Name & Avatar style card
            Surface(
                shape = RoundedCornerShape(rd(28.dp)),
                color = cs.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(18.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(24) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        label = { Text("Name".t) },
                        placeholder = { Text("Work, School, Kids…".t) },
                        modifier = Modifier.fillMaxWidth().testTag("profile_name_input"),
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        "Avatar style".t,
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(bottom = 10.dp),
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        val kinds = listOf("Letter".t, "Symbol".t, "Picture".t)
                        kinds.forEachIndexed { i, label ->
                            ToggleButton(
                                checked = i == kind,
                                onCheckedChange = { kind = i },
                                shapes = when (i) {
                                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                    kinds.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp),
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("profile_kind_$i"),
                            ) { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }

                    when (kind) {
                        0 -> Text(
                            "Shows the first letter of the name.".t,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                        1 -> {
                            OutlinedTextField(
                                value = symbol,
                                onValueChange = { symbol = lastGrapheme(it) },
                                singleLine = true,
                                shape = RoundedCornerShape(16.dp),
                                label = { Text("Emoji or symbol".t) },
                                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag("profile_symbol_input"),
                                supportingText = { Text("One emoji, letter or sign from your keyboard".t) },
                            )
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(top = 8.dp),
                            ) {
                                items(PROFILE_SYMBOLS) { s ->
                                    Box(
                                        Modifier
                                            .size(48.dp)
                                            .clip(CircleShape)
                                            .background(if (s == symbol) cs.secondaryContainer else cs.surfaceContainerHighest)
                                            .selectable(s == symbol, role = Role.RadioButton) { symbol = s },
                                        contentAlignment = Alignment.Center,
                                    ) { Text(s, fontSize = TextUnit(20f, TextUnitType.Sp)) }
                                }
                            }
                        }
                        else -> {
                            Spacer(Modifier.height(12.dp))
                            FilledTonalButton(
                                enabled = !loadingPhoto,
                                modifier = Modifier.heightIn(min = 48.dp).testTag("profile_pick_picture_button"),
                                onClick = {
                                    activity.ownSheet(true)
                                    runCatching {
                                        pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                    }.onFailure { activity.ownSheet(false) }
                                },
                            ) {
                                MIcon(Sym.Image, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(if (photo == 0L) "Choose a picture".t else "Choose another picture".t)
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Profile lock card
            Surface(
                shape = RoundedCornerShape(rd(28.dp)),
                color = cs.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(rd(28.dp)))
                    .toggleable(lock, enabled = canLock || lock, role = Role.Switch) { on ->
                        if (!canLock) lock = false
                        else activity.authenticate(
                            if (on) "Lock this profile".t else "Remove this profile's lock".t,
                            "Confirm it's you".t,
                        ) { ok -> if (ok) lock = on }
                    }
                    .testTag("profile_lock_toggle"),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Lock this profile".t, style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            if (canLock || lock) {
                                "Fingerprint, face or your screen lock to open it. It locks again when you leave Ark or switch profile.".t
                            } else {
                                "Set up a screen lock or fingerprint in Android settings first.".t
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    Switch(lock, null, enabled = canLock || lock)
                }
            }

            // Destructive Delete action when editing a non-default, non-active profile
            if (profile != null && profile.id != 0 && profile.id != Prefs.profile) {
                Spacer(Modifier.height(18.dp))
                OutlinedButton(
                    onClick = {
                        if (pending) Profiles.removePhoto(activity, PENDING_PHOTO)
                        onRequestDelete(profile)
                    },
                    shape = CircleShape,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag("profile_editor_delete_button"),
                ) {
                    MIcon(Sym.Delete, null, Modifier.size(18.dp), tint = cs.error)
                    Spacer(Modifier.width(8.dp))
                    Text("Delete profile".t, color = cs.error)
                }
            }
        }
    }
}
