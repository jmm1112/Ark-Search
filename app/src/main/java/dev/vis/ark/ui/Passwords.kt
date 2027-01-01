@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.vis.ark.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import dev.vis.ark.MainActivity
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Req
import dev.vis.ark.data.Prefs
import dev.vis.ark.data.Vault
import dev.vis.ark.net.Net
import dev.vis.ark.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.Autocomplete

// ======================================================================= prompts from web pages

/** Dialogs for saved passwords, cards, addresses, passkeys and "Sign in with…". Returns false if [req] isn't one. */
@Composable
fun CredentialPrompt(req: Req, done: () -> Unit): Boolean {
    when (req) {
        is Req.LoginSave -> {
            val opt = req.p.options.first()
            val l = opt.value
            AlertDialog(
                onDismissRequest = { req.r.complete(req.p.dismiss()); done() },
                icon = { MIcon(Sym.Password, null) },
                title = { Text(if (req.update) "Update password for %s?".t(req.host) else "Save password for %s?".t(req.host)) },
                text = {
                    Column {
                        l.username?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
                        Text("•".repeat((l.password?.length ?: 8).coerceIn(6, 16)), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.size(8.dp))
                        Text("Saved passwords are encrypted on this phone and filled in for you next time.".t, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                confirmButton = {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                        Button({ req.r.complete(req.p.confirm(opt)); done(); Browser.host?.snack(if (req.update) "Password updated".t else "Password saved".t) }, Modifier.fillMaxWidth()) {
                            Text(if (req.update) "Update".t else "Save".t)
                        }
                        TextButton({ req.r.complete(req.p.dismiss()); done() }, Modifier.fillMaxWidth()) { Text("Not now".t) }
                        if (!req.update) TextButton({ Prefs.setNeverSave(req.host, true); req.r.complete(req.p.dismiss()); done() }, Modifier.fillMaxWidth()) {
                            Text("Never for this site".t)
                        }
                    }
                },
                properties = arkDialogProperties(dismissOnClickOutside = false),
            )
        }

        is Req.LoginSelect -> PickList(
            title = "Sign in to %s".t(req.host),
            icon = Sym.Password,
            items = req.p.options.toList(),
            label = { o ->
                if (o.hint and Autocomplete.SelectOption.Hint.GENERATED != 0) "Use a strong password".t to (o.value.password ?: "")
                else (o.value.username?.takeIf { it.isNotBlank() } ?: "(no username)".t) to Vault.hostOf(o.value.origin)
            },
            onPick = { o -> req.r.complete(req.p.confirm(o)); done() },
            onCancel = { req.r.complete(req.p.dismiss()); done() },
        )

        is Req.CardSave -> {
            val opt = req.p.options.first()
            val c = opt.value
            AlertDialog(
                onDismissRequest = { req.r.complete(req.p.dismiss()); done() },
                icon = { MIcon(Sym.Lock, null) },
                title = { Text("Save this card?".t) },
                text = { Text("%s •••• %s".t(Vault.brandOf(c.number.orEmpty()), c.number.orEmpty().filter { it.isDigit() }.takeLast(4)) + expiry(c.expirationMonth, c.expirationYear) + "\n\n" + "Stored encrypted on this phone. Ark asks for your fingerprint or screen lock before filling it in.".t) },
                confirmButton = { TextButton({ req.r.complete(req.p.confirm(opt)); done() }) { Text("Save".t) } },
                dismissButton = { TextButton({ req.r.complete(req.p.dismiss()); done() }) { Text("Not now".t) } },
                properties = arkDialogProperties(),
            )
        }

        is Req.CardSelect -> PickList(
            title = "Fill a payment card".t,
            icon = Sym.Lock,
            items = req.p.options.toList(),
            label = { o -> "%s •••• %s".t(Vault.brandOf(o.value.number.orEmpty()), o.value.number.orEmpty().filter { it.isDigit() }.takeLast(4)) to (o.value.name.orEmpty() + expiry(o.value.expirationMonth, o.value.expirationYear)) },
            onPick = { o ->
                done()
                val host = Browser.host
                if (host == null) req.r.complete(req.p.dismiss())
                else host.verifyUser("Fill your card".t) { ok -> req.r.complete(if (ok) req.p.confirm(o) else req.p.dismiss()) }
            },
            onCancel = { req.r.complete(req.p.dismiss()); done() },
        )

        is Req.AddressSave -> {
            val opt = req.p.options.first()
            val a = Vault.Address("", Vault.addressFields(opt.value))
            AlertDialog(
                onDismissRequest = { req.r.complete(req.p.dismiss()); done() },
                icon = { MIcon(Sym.LocationOn, null) },
                title = { Text("Save this address?".t) },
                text = { Text(a.label + "\n\n" + "Ark can fill it in on forms next time.".t) },
                confirmButton = { TextButton({ req.r.complete(req.p.confirm(opt)); done() }) { Text("Save".t) } },
                dismissButton = { TextButton({ req.r.complete(req.p.dismiss()); done() }) { Text("Not now".t) } },
                properties = arkDialogProperties(),
            )
        }

        is Req.AddressSelect -> PickList(
            title = "Fill an address".t,
            icon = Sym.LocationOn,
            items = req.p.options.toList(),
            label = { o -> Vault.Address("", Vault.addressFields(o.value)).let { it.label to it["email"] } },
            onPick = { o -> req.r.complete(req.p.confirm(o)); done() },
            onCancel = { req.r.complete(req.p.dismiss()); done() },
        )

        is Req.RelatedOrigin -> AlertDialog(
            onDismissRequest = { req.r.complete(req.p.confirm(AllowOrDeny.DENY)); done() },
            icon = { MIcon(Sym.Fingerprint, null) },
            title = { Text(if (req.p.isCreate) "Create a passkey for %s?".t(req.p.rpId) else "Use your %s passkey?".t(req.p.rpId)) },
            text = { Text("%s says it belongs to %s and wants to use the same passkey.".t(Vault.hostOf(req.p.origin), req.p.rpId)) },
            confirmButton = { TextButton({ req.r.complete(req.p.confirm(AllowOrDeny.ALLOW)); done() }) { Text("Continue".t) } },
            dismissButton = { TextButton({ req.r.complete(req.p.confirm(AllowOrDeny.DENY)); done() }) { Text("Cancel".t) } },
            properties = arkDialogProperties(),
        )

        is Req.IdpProvider -> PickList(
            title = "Sign in with".t,
            icon = Sym.Public,
            items = req.p.providers.toList(),
            label = { it.name to it.domain },
            onPick = { req.r.complete(req.p.confirm(it.id)); done() },
            onCancel = { req.r.complete(req.p.dismiss()); done() },
        )

        is Req.IdpAccount -> PickList(
            title = "Sign in with %s".t(req.p.provider.name),
            icon = Sym.Public,
            items = req.p.accounts.toList(),
            label = { it.name to it.email },
            onPick = { req.r.complete(req.p.confirm(it.id)); done() },
            onCancel = { req.r.complete(req.p.dismiss()); done() },
        )

        is Req.IdpPolicy -> AlertDialog(
            onDismissRequest = { req.r.complete(req.p.confirm(false)); done() },
            icon = { MIcon(Sym.Public, null) },
            title = { Text("Sign in to %s with %s?".t(req.p.host, req.p.providerDomain)) },
            text = {
                Column {
                    Text("%s will share your name, email address and profile picture with %s.".t(req.p.providerDomain, req.p.host))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        req.p.privacyPolicyUrl?.let { u -> TextButton({ Browser.open(u, inNewTab = true) }) { Text("Privacy policy".t) } }
                        req.p.termsOfServiceUrl?.let { u -> TextButton({ Browser.open(u, inNewTab = true) }) { Text("Terms".t) } }
                    }
                }
            },
            confirmButton = { TextButton({ req.r.complete(req.p.confirm(true)); done() }) { Text("Continue".t) } },
            dismissButton = { TextButton({ req.r.complete(req.p.confirm(false)); done() }) { Text("Cancel".t) } },
            properties = arkDialogProperties(),
        )

        else -> return false
    }
    return true
}

internal fun expiry(m: String?, y: String?) = if (!m.isNullOrBlank() && !y.isNullOrBlank()) " · ${m.padStart(2, '0')}/${y.takeLast(2)}" else ""

@Composable
private fun <T> PickList(title: String, icon: String, items: List<T>, label: (T) -> Pair<String, String>, onPick: (T) -> Unit, onCancel: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onCancel,
        icon = { MIcon(icon, null) },
        title = { Text(title) },
        text = {
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                items.forEachIndexed { i, it ->
                    val (a, b) = label(it)
                    Surface(onClick = { onPick(it) }, shape = segmentShape(i, items.size), color = cs.surfaceContainerHighest, modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
                        Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
                            Text(a, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (b.isNotBlank()) Text(b, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onCancel) { Text("Cancel".t) } },
        properties = arkDialogProperties(),
    )
}

/**
 * Saved logins for the focused sign-in field, as a bar above the keyboard (like Chrome's keyboard accessory).
 * Unlike a dialog it never takes the field's focus, so typing keeps working; × hides it for the rest of the page.
 */
@Composable
fun LoginBar(req: Req.LoginSelect, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val glass = LocalGlass.current != null
    val barShape = RoundedCornerShape(28.dp)
    val barBg = cs.surfaceContainerHigh
    Surface(
        shape = barShape,
        color = if (glass) Color.Transparent else barBg,
        shadowElevation = if (glass) 0.dp else 6.dp,
        border = if (glass) glassPopupBorder(alpha = 0.44f, dark = isAppDark()) else null,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .then(if (glass) Modifier.glass(barBg, barShape) else Modifier),
    ) {
        CompositionLocalProvider(LocalInGlass provides glass) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)) {
                MIcon(Sym.Password, null, tint = cs.primary)
                Spacer(Modifier.width(10.dp))
                LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(req.p.options.toList()) { o ->
                        val generated = o.hint and Autocomplete.SelectOption.Hint.GENERATED != 0
                        val (pillBg, pillFg) = primaryBadgeColors(cs)
                        Surface(onClick = { Browser.pickLogin(o) }, shape = CircleShape, color = pillBg, contentColor = pillFg) {
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                                Text(
                                    if (generated) "Use a strong password".t else o.value.username?.takeIf { it.isNotBlank() } ?: "(no username)".t,
                                    style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                if (!generated) Text(Vault.hostOf(o.value.origin), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            }
                        }
                    }
                }
                IconButton(onClick = { Browser.closeLoginOffer() }) { MIcon(Sym.Close, "Don't suggest on this page".t, tint = cs.onSurfaceVariant) }
            }
        }
    }
}

// ======================================================================= Settings › Passwords

private enum class VaultTab { Passwords, Cards, Addresses }

fun copySecret(ctx: android.content.Context, label: String, text: String, sensitive: Boolean) {
    val cm = ctx.getSystemService(ClipboardManager::class.java) ?: return
    val clip = ClipData.newPlainText(label, text)
    if (sensitive && Build.VERSION.SDK_INT >= 24) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true)
        }
    }
    cm.setPrimaryClip(clip)
    if (Build.VERSION.SDK_INT < 33) Browser.host?.snack("%s copied".t(label))
}

@Composable
fun PasswordsScreen(activity: MainActivity, onBack: () -> Unit, onOpenTab: () -> Unit = onBack) {
    val cs = MaterialTheme.colorScheme
    var unlocked by remember { mutableStateOf(!activity.canAuthenticate()) }
    var tab by remember { mutableStateOf(VaultTab.Passwords) }
    var query by remember { mutableStateOf("") }
    var cardQuery by remember { mutableStateOf("") }
    var addressQuery by remember { mutableStateOf("") }
    var focusedSearchTab by remember { mutableStateOf<VaultTab?>(null) }
    var openLogin by remember { mutableStateOf<Vault.Login?>(null) }
    var addLogin by remember { mutableStateOf(false) }
    var editCard by remember { mutableStateOf<Vault.Card?>(null) }
    var addAddress by remember { mutableStateOf<Vault.Address?>(null) }
    var neverDialog by remember { mutableStateOf(false) }
    var passkeyHelp by remember { mutableStateOf(false) }
    var showGenerator by remember { mutableStateOf(false) }
    var showExportCsv by remember { mutableStateOf(false) }
    var pendingEncryptedCsv by remember { mutableStateOf<Pair<String, String>?>(null) } // fileName to content
    var healthFilter by remember { mutableStateOf(0) } // 0 = All, 1 = Weak, 2 = Reused
    val v = Vault.version.intValue
    val audit = remember(v) { dev.vis.ark.security.PasswordHealth.audit(Vault.loginsSnapshot()) }
    val hasSubScreen = openLogin != null || addLogin || editCard != null || addAddress != null ||
        showGenerator || showExportCsv || pendingEncryptedCsv != null
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val imeOpen = WindowInsets.ime.getBottom(density) > 0
    val showHealthFilters = Vault.logins.isNotEmpty() && !audit.healthy
    val searchScrollTopOffsetPx = with(density) { 8.dp.roundToPx() }

    LaunchedEffect(Unit) { if (!unlocked) activity.verifyUser("Show saved passwords".t) { unlocked = it } }
    LaunchedEffect(tab) { focusedSearchTab = null }
    LaunchedEffect(focusedSearchTab, imeOpen, tab, showHealthFilters) {
        if (focusedSearchTab != tab || !imeOpen) return@LaunchedEffect
        val targetIndex = when (tab) {
            VaultTab.Passwords -> if (showHealthFilters) 18 else 17
            VaultTab.Cards -> 4
            VaultTab.Addresses -> 4
        }
        // Let IME inset padding shrink the LazyColumn viewport before scrolling the search bar up.
        kotlinx.coroutines.delay(80)
        listState.animateScrollToItem(index = targetIndex, scrollOffset = -searchScrollTopOffsetPx)
    }

    Box(Modifier.fillMaxSize()) {
    FullScreen("Passwords".t, onBack, handleBack = !hasSubScreen, actions = {
        if (unlocked) IconButton(onClick = {
            when (tab) {
                VaultTab.Passwords -> addLogin = true
                VaultTab.Cards -> editCard = Vault.Card("", "", "", "", "")
                VaultTab.Addresses -> addAddress = Vault.Address("", emptyMap())
            }
        }) { MIcon(Sym.Add, "Add".t) }
    }) {
        if (!unlocked) {
            Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                MIcon(Sym.Lock, null, Modifier.size(48.dp), tint = cs.primary)
                Spacer(Modifier.size(16.dp))
                Text("Your passwords are locked".t, style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.size(16.dp))
                Button({ activity.verifyUser("Show saved passwords".t) { unlocked = it } }) { Text("Unlock".t) }
            }
            return@FullScreen
        }
        @Suppress("UNUSED_EXPRESSION") v
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                bottom = if (imeOpen) 16.dp else 48.dp,
            ),
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
        ) {
            item {
                ChoiceGroup("Show".t, listOf("Passwords".t, "Cards".t, "Addresses".t), tab.ordinal, index = 0, count = 1) { tab = VaultTab.entries[it] }
            }
            when (tab) {
                VaultTab.Passwords -> {
                    item { SectionLabel("Ark password manager".t) }
                    item {
                        ToggleRow(
                            "Use Ark's password manager".t, Prefs.arkPasswords, 0, 6,
                            if (Prefs.arkPasswords) "Turn off to use another app (Bitwarden, 1Password, Proton Pass…) instead".t
                            else "Off: your autofill app fills sign-in forms. Passwords saved in Ark stay here".t,
                        ) { on ->
                            Prefs.arkPasswords = on
                            // Another password manager reaches pages through Android autofill, so make sure that's on.
                            if (!on && !Prefs.systemAutofill) { Prefs.systemAutofill = true; Browser.viewEpoch++ }
                            dev.vis.ark.browser.Engine.applySettings()
                        }
                    }
                    val ark = Prefs.arkPasswords
                    item { ToggleRow("Offer to save passwords".t, Prefs.savePasswords, 1, 6, "After you sign in to a site".t, enabled = ark) { Prefs.savePasswords = it } }
                    item { ToggleRow("Fill in saved passwords".t, Prefs.fillLogins, 2, 6, "Pick an account when you tap a sign-in field".t, enabled = ark) { Prefs.fillLogins = it; dev.vis.ark.browser.Engine.applySettings() } }
                    item { ToggleRow("Suggest strong passwords".t, Prefs.suggestPasswords, 3, 6, "On sign-up and change-password forms".t, enabled = ark) { Prefs.suggestPasswords = it; dev.vis.ark.browser.Engine.applySettings() } }
                    item {
                        ToggleRow(
                            "Protect CSV exports with a password".t,
                            Prefs.encryptPasswordCsvExport,
                            4,
                            6,
                            "Encrypt exported CSV files with AES-256 and a password you choose".t,
                            modifier = Modifier.testTag("passwords_encrypt_csv_toggle"),
                        ) { Prefs.encryptPasswordCsvExport = it }
                    }
                    item {
                        val n = Prefs.neverSave.size
                        ClickRow("Never saved".t, if (n == 0) "No sites".t else if (n == 1) "1 site".t else "%s sites".t(n), 5, 6) { neverDialog = true }
                    }

                    item { SectionLabel("Passkeys & other password managers".t) }
                    item {
                        ToggleRow(
                            "Android autofill in pages".t, Prefs.systemAutofill, 0, 5,
                            "Let your autofill service (Google, Bitwarden, 1Password, Proton Pass, Samsung Pass…) fill sign-in forms".t,
                        ) { Prefs.systemAutofill = it; Browser.viewEpoch++ }
                    }
                    item {
                        ClickRow("Autofill service".t, "Choose which password manager fills apps and pages".t, 1, 5) {
                            val i = Intent(android.provider.Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE).setData(android.net.Uri.parse("package:${activity.packageName}"))
                            runCatching { activity.startActivity(i) }.onFailure { runCatching { activity.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) } }
                        }
                    }
                    item {
                        ClickRow(
                            "Passkeys".t,
                            if (Build.VERSION.SDK_INT >= 34) "Sites use the passkey apps you pick in Android, like Bitwarden or 1Password. Google's own only opens for browsers Google has approved.".t
                            else "On this Android version passkeys only come from Google, which doesn't let Ark use them".t,
                            2, 5,
                        ) {
                            val i = if (Build.VERSION.SDK_INT >= 34) Intent("android.settings.CREDENTIAL_PROVIDER").setData(android.net.Uri.parse("package:${activity.packageName}"))
                            else Intent(android.provider.Settings.ACTION_SETTINGS)
                            runCatching { activity.startActivity(i) }.onFailure { runCatching { activity.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) } }
                        }
                    }
                    item {
                        ClickRow("Passkey not working?".t, "\"Browser signature does not match\" in Bitwarden and similar errors".t, 3, 5) { passkeyHelp = true }
                    }
                    item {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        ) {
                            androidx.compose.material3.FilledTonalButton(
                                onClick = {
                                    activity.pickFiles(arrayOf("text/csv", "text/comma-separated-values", "text/plain", "application/csv", "application/vnd.ms-excel", "*/*"), false, false) { uris ->
                                        val u = uris?.firstOrNull() ?: return@pickFiles
                                        Thread {
                                            val bytes = runCatching {
                                                activity.contentResolver.openInputStream(u)?.use { it.readBytes() }
                                            }.getOrNull()
                                            val fileName = runCatching {
                                                activity.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                                                    if (c.moveToFirst()) c.getString(0) else null
                                                }
                                            }.getOrNull() ?: u.lastPathSegment.orEmpty()
                                            activity.runOnUiThread {
                                                when {
                                                    bytes == null || bytes.isEmpty() ->
                                                        Browser.host?.snack("Couldn't read that file".t)
                                                    dev.vis.ark.security.ProtectedPasswordCsv.isProtected(bytes) ->
                                                        pendingEncryptedCsv = fileName to bytes.toString(Charsets.UTF_8)
                                                    !dev.vis.ark.security.ProtectedPasswordCsv.looksLikePlainTextCsv(bytes) ->
                                                        Browser.host?.snack("This file isn't a supported passwords CSV.".t)
                                                    else -> {
                                                        val n = Vault.importCsv(bytes.toString(Charsets.UTF_8))
                                                        Browser.host?.snack(
                                                            when (n) {
                                                                0 -> "No passwords found in that file".t
                                                                1 -> "Imported 1 password".t
                                                                else -> "Imported %s passwords".t(n)
                                                            },
                                                        )
                                                    }
                                                }
                                            }
                                        }.start()
                                    }
                                },
                                shape = CircleShape,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("passwords_import_csv_button"),
                            ) {
                                MIcon(Sym.Upload, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                FitText("Import CSV".t)
                            }
                            androidx.compose.material3.OutlinedButton(
                                onClick = {
                                    activity.verifyUser("Export passwords".t) { ok -> if (ok) showExportCsv = true }
                                },
                                enabled = Vault.logins.isNotEmpty(),
                                shape = CircleShape,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("passwords_export_csv_button"),
                            ) {
                                MIcon(Sym.Download, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                FitText("Export CSV".t)
                            }
                        }
                    }

                    // Password health check & generator card (100% offline, local only)
                    item { SectionLabel("Password tools".t) }
                    item {
                        Surface(
                            shape = RoundedCornerShape(rd(22.dp)),
                            color = cs.surfaceContainerHigh.glassy,
                            modifier = Modifier.fillMaxWidth().testTag("password_health_card"),
                        ) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    MIcon(
                                        if (audit.healthy) Sym.Shield else Sym.LockOpen,
                                        null,
                                        tint = if (audit.healthy) cs.primary else cs.error,
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            when {
                                                audit.totalChecked == 0 -> "No passwords to check yet".t
                                                audit.healthy -> "All %s passwords look strong".t(audit.totalChecked)
                                                else -> "Health score: %s%%".t(audit.score0to100)
                                            },
                                            style = MaterialTheme.typography.titleSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            if (audit.totalChecked == 0) "Checked on this device. Nothing is sent online.".t
                                            else "%s weak · %s reused (checked locally)".t(audit.weakGuids.size, audit.reusedGuids.size),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    androidx.compose.material3.FilledTonalButton(
                                        onClick = { showGenerator = true },
                                        shape = CircleShape,
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("passwords_generator_button"),
                                    ) {
                                        MIcon(Sym.Password, null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        FitText("Generate password".t)
                                    }
                                }
                            }
                        }
                    }

                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SectionLabel("Saved (%s)".t(Vault.logins.size), Modifier.weight(1f))
                        }
                    }
                    if (showHealthFilters) item {
                        val healthOptions = listOf(
                            0 to "${"All".t} (${Vault.logins.size})",
                            1 to "${"Weak".t} (${audit.weakGuids.size})",
                            2 to "${"Reused".t} (${audit.reusedGuids.size})",
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                        ) {
                            healthOptions.forEachIndexed { pos, (idx, label) ->
                                ToggleButton(
                                    checked = healthFilter == idx,
                                    onCheckedChange = { healthFilter = idx },
                                    colors = arkGlassToggleButtonColors(),
                                    shapes = when (pos) {
                                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                        healthOptions.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("password_filter_$idx"),
                                ) {
                                    FitText(label)
                                }
                            }
                        }
                    }
                    item(key = "passwords_search_bar") {
                        SettingsSearchBar(
                            query = query,
                            onQueryChange = { query = it },
                            placeholder = "Search passwords…".t,
                            useGlassy = true,
                            inputTestTag = "passwords_search_input",
                            clearTestTag = "passwords_search_clear",
                            onFocusChange = { focused ->
                                if (focused) focusedSearchTab = VaultTab.Passwords
                                else if (focusedSearchTab == VaultTab.Passwords) focusedSearchTab = null
                            },
                            modifier = Modifier.padding(bottom = 10.dp),
                        )
                    }
                    val trimmedQuery = query.trim()
                    val list = Vault.logins.filter { l ->
                        val matchesQuery = trimmedQuery.isEmpty() ||
                            l.host.contains(trimmedQuery, true) ||
                            l.origin.contains(trimmedQuery, true) ||
                            l.username.contains(trimmedQuery, true)
                        val matchesHealth = when (healthFilter) {
                            1 -> l.guid in audit.weakGuids
                            2 -> l.guid in audit.reusedGuids
                            else -> true
                        }
                        matchesQuery && matchesHealth
                    }.sortedWith(compareBy({ it.host }, { it.username }))
                    itemsIndexed(list, key = { _, l -> l.guid }) { i, l ->
                        val issues = audit.issuesByGuid[l.guid].orEmpty()
                        val isReused = dev.vis.ark.security.PasswordHealth.Issue.REUSED in issues
                        val isWeak = issues.any { it != dev.vis.ark.security.PasswordHealth.Issue.REUSED }
                        Surface(onClick = { openLogin = l }, shape = segmentShape(i, list.size), color = cs.surfaceContainerLow.glassy, modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
                            Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Favicon(Net.faviconFor(l.host), l.host, 40.dp)
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(l.host, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            l.username.ifBlank { "(no username)".t },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (isWeak || isReused) {
                                            Surface(shape = CircleShape, color = cs.errorContainer) {
                                                Text(
                                                    if (isWeak) "Weak".t else "Reused".t,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = cs.onErrorContainer,
                                                    maxLines = 1,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                                IconButton(onClick = { copySecret(activity, "Password".t, l.password, true) }) { MIcon(Sym.ContentCopy, "Copy password".t, tint = cs.onSurfaceVariant) }
                            }
                        }
                    }
                    if (Vault.logins.isEmpty()) item {
                        Text("When you sign in to a site, Ark offers to save the password here. You can also import them from another browser or password manager.".t, color = cs.onSurfaceVariant, modifier = Modifier.padding(16.dp))
                    } else if (list.isEmpty()) item {
                        Text("No passwords match your search.".t, color = cs.onSurfaceVariant, modifier = Modifier.padding(16.dp))
                    }
                }

                VaultTab.Cards -> {
                    item { SectionLabel("Payment methods".t) }
                    item { ToggleRow("Save and fill payment cards".t, Prefs.autofillCards, 0, 1, "Ark asks for your fingerprint or screen lock before filling a card".t) { Prefs.autofillCards = it; dev.vis.ark.browser.Engine.applySettings() } }
                    item { SectionLabel("Cards (%s)".t(Vault.cards.size)) }
                    item(key = "cards_search_bar") {
                        SettingsSearchBar(
                            query = cardQuery,
                            onQueryChange = { cardQuery = it },
                            placeholder = "Search cards…".t,
                            useGlassy = true,
                            inputTestTag = "cards_search_input",
                            clearTestTag = "cards_search_clear",
                            onFocusChange = { focused ->
                                if (focused) focusedSearchTab = VaultTab.Cards
                                else if (focusedSearchTab == VaultTab.Cards) focusedSearchTab = null
                            },
                            modifier = Modifier.padding(bottom = 10.dp),
                        )
                    }
                    val trimmedCardQuery = cardQuery.trim()
                    val filteredCards = Vault.cards.filter { c ->
                        if (trimmedCardQuery.isEmpty()) true
                        else {
                            val digitsQuery = trimmedCardQuery.filter { it.isDigit() }
                            c.brand.contains(trimmedCardQuery, true) ||
                                c.name.contains(trimmedCardQuery, true) ||
                                c.last4.contains(trimmedCardQuery, true) ||
                                "${c.expMonth}/${c.expYear}".contains(trimmedCardQuery, true) ||
                                expiry(c.expMonth, c.expYear).contains(trimmedCardQuery, true) ||
                                (digitsQuery.length >= 2 && c.number.filter { it.isDigit() }.contains(digitsQuery))
                        }
                    }
                    itemsIndexed(filteredCards, key = { _, c -> c.guid }) { i, c ->
                        Surface(onClick = { editCard = c }, shape = segmentShape(i, filteredCards.size), color = cs.surfaceContainerLow.glassy, modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
                            Row(Modifier.padding(start = 18.dp, end = 4.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("%s •••• %s".t(c.brand, c.last4), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val cardSub = listOfNotNull(
                                        c.name.trim().ifBlank { null },
                                        expiry(c.expMonth, c.expYear).removePrefix(" · ").ifBlank { null },
                                    ).joinToString(" · ")
                                    if (cardSub.isNotBlank()) {
                                        Text(cardSub, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                IconButton(onClick = { Vault.deleteCard(c.guid) }) { MIcon(Sym.Delete, "Delete".t, tint = cs.onSurfaceVariant) }
                            }
                        }
                    }
                    if (Vault.cards.isEmpty()) {
                        item { Text("Cards you enter on checkout pages can be saved here.".t, color = cs.onSurfaceVariant, modifier = Modifier.padding(16.dp)) }
                    } else if (filteredCards.isEmpty()) {
                        item { Text("No cards match your search.".t, color = cs.onSurfaceVariant, modifier = Modifier.padding(16.dp)) }
                    }
                }

                VaultTab.Addresses -> {
                    item { SectionLabel("Addresses".t) }
                    item { ToggleRow("Save and fill addresses".t, Prefs.autofillAddresses, 0, 1, "Shipping, billing, phone and email".t) { Prefs.autofillAddresses = it; dev.vis.ark.browser.Engine.applySettings() } }
                    item { SectionLabel("Saved (%s)".t(Vault.addresses.size)) }
                    item(key = "addresses_search_bar") {
                        SettingsSearchBar(
                            query = addressQuery,
                            onQueryChange = { addressQuery = it },
                            placeholder = "Search addresses…".t,
                            useGlassy = true,
                            inputTestTag = "addresses_search_input",
                            clearTestTag = "addresses_search_clear",
                            onFocusChange = { focused ->
                                if (focused) focusedSearchTab = VaultTab.Addresses
                                else if (focusedSearchTab == VaultTab.Addresses) focusedSearchTab = null
                            },
                            modifier = Modifier.padding(bottom = 10.dp),
                        )
                    }
                    val trimmedAddressQuery = addressQuery.trim()
                    val filteredAddresses = Vault.addresses.filter { a ->
                        if (trimmedAddressQuery.isEmpty()) true
                        else a.label.contains(trimmedAddressQuery, true) ||
                            a.fields.values.any { it.contains(trimmedAddressQuery, true) }
                    }
                    itemsIndexed(filteredAddresses, key = { _, a -> a.guid }) { i, a ->
                        Surface(onClick = { addAddress = a }, shape = segmentShape(i, filteredAddresses.size), color = cs.surfaceContainerLow.glassy, modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
                            Row(Modifier.padding(start = 18.dp, end = 4.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(a.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(listOf(a["email"], a["tel"]).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                IconButton(onClick = { Vault.deleteAddress(a.guid) }) { MIcon(Sym.Delete, "Delete".t, tint = cs.onSurfaceVariant) }
                            }
                        }
                    }
                    if (Vault.addresses.isEmpty()) {
                        item { Text("Addresses you fill in on forms can be saved here.".t, color = cs.onSurfaceVariant, modifier = Modifier.padding(16.dp)) }
                    } else if (filteredAddresses.isEmpty()) {
                        item { Text("No addresses match your search.".t, color = cs.onSurfaceVariant, modifier = Modifier.padding(16.dp)) }
                    }
                }
            }
        }
    }

    editCard?.let { c ->
        CardEditorScreen(
            card = c.takeIf { it.guid.isNotBlank() },
            onBack = { editCard = null },
        )
    }
    addAddress?.let { a ->
        AddressEditorScreen(
            address = a,
            onBack = { addAddress = null },
        )
    }
    openLogin?.let { l ->
        LoginEditorScreen(
            login = l,
            onBack = { openLogin = null },
            onOpenSite = { Browser.open(l.origin, inNewTab = true); onOpenTab() },
        )
    }
    if (addLogin) {
        LoginEditorScreen(
            login = null,
            onBack = { addLogin = false },
            onOpenSite = {},
        )
    }
    if (showGenerator) {
        PasswordGeneratorScreen(
            primaryActionLabel = "Copy password".t,
            onBack = { showGenerator = false },
            onUse = {
                copySecret(activity, "Password".t, it, true)
                showGenerator = false
            },
        )
    }
    if (showExportCsv) {
        CsvExportScreen(
            loginCount = Vault.logins.size,
            onBack = { showExportCsv = false },
            onExportPlain = {
                showExportCsv = false
                activity.exportPasswords(Vault.exportCsv(), encrypted = false)
            },
            onExportEncrypted = { protectedText ->
                showExportCsv = false
                activity.exportPasswords(protectedText, encrypted = true)
            },
        )
    }
    pendingEncryptedCsv?.let { (fileName, protectedText) ->
        CsvImportPasswordScreen(
            fileName = fileName,
            protectedText = protectedText,
            onBack = { pendingEncryptedCsv = null },
            onImported = { count ->
                pendingEncryptedCsv = null
                Browser.host?.snack(
                    if (count == 1) "Imported 1 password".t
                    else "Imported %s passwords".t(count),
                )
            },
        )
    }
    if (passkeyHelp) {
        val check = remember { signingCheck(activity) }
        AlertDialog(
            onDismissRequest = { passkeyHelp = false },
            icon = { MIcon(Sym.Password, null) },
            title = { Text("Passkeys in other apps".t) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    when {
                        check == null -> Text("Couldn't read Ark's signature on this phone.".t)
                        check.rotated -> {
                            Text("This phone still remembers the signing key Ark used before version 1.6.0.".t)
                            Text(
                                "Bitwarden and other password apps check a browser against its oldest key, so they will refuse ".t +
                                    "passkeys from Ark until Ark is installed fresh: export your passwords (Import or export), ".t +
                                    "uninstall Ark, install the latest version from GitHub, then import them again.".t,
                            )
                        }
                        else -> {
                            Text("Ark's signature on this phone is fine.".t)
                            Text(
                                "If Bitwarden says the browser signature doesn't match, it remembers Ark from an older version. ".t +
                                    "In Bitwarden, open Settings › Autofill › Passkey management › Privileged apps, remove Ark from ".t +
                                    "\"Trusted by You\", then use the passkey again and trust Ark when Bitwarden asks.".t,
                            )
                        }
                    }
                    Text(
                        "Passkeys saved in Google Password Manager, and security keys, go through Google. It only answers browsers on its own list, and Ark isn't on it. Use another way to sign in, or keep the passkey in an app like Bitwarden (Android 14 or newer).".t,
                    )
                    if (check != null) Text(
                        "Ark's SHA-256 fingerprint:\n%s".t(check.current),
                        style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = cs.onSurfaceVariant,
                    )
                }
            },
            confirmButton = { TextButton({ passkeyHelp = false }) { Text("OK".t) } },
            dismissButton = check?.let { c -> { TextButton({ copySecret(activity, "Fingerprint".t, c.current, sensitive = false) }) { Text("Copy fingerprint".t) } } },
            properties = arkDialogProperties(),
        )
    }

    if (neverDialog) AlertDialog(
        onDismissRequest = { neverDialog = false },
        title = { Text("Never saved".t) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                if (Prefs.neverSave.isEmpty()) Text("Sites where you tap “Never for this site” show up here.".t)
                Prefs.neverSave.toList().forEach { site ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(site, Modifier.weight(1f))
                        IconButton(onClick = { Prefs.setNeverSave(site, false) }) { MIcon(Sym.Close, "Remove".t) }
                    }
                }
            }
        },
        confirmButton = { TextButton({ neverDialog = false }) { Text("Done".t) } },
        properties = arkDialogProperties(),
    )
    }
}

/**
 * Ark's signing identity as password apps see it. androidx CallingAppInfo (used by Bitwarden and others to
 * check browsers) compares the OLDEST key in the signing history, while the browser is trusted by its CURRENT
 * key, so a phone that still keeps the 1.6.0 key rotation can never pass that check.
 */
private class SigningCheck(val current: String, val rotated: Boolean)

private fun signingCheck(ctx: android.content.Context): SigningCheck? = runCatching {
    if (Build.VERSION.SDK_INT < 28) return@runCatching null
    val info = ctx.packageManager.getPackageInfo(ctx.packageName, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
        ?: return@runCatching null
    fun fp(sig: android.content.pm.Signature) = java.security.MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
        .joinToString(":") { "%02X".format(it) }
    val current = fp(info.apkContentsSigners.first())
    val oldest = if (info.hasMultipleSigners()) current else info.signingCertificateHistory?.firstOrNull()?.let { fp(it) } ?: current
    SigningCheck(current, oldest != current)
}.getOrNull()
