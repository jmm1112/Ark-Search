@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.vis.ark.data.Prefs
import dev.vis.ark.data.Vault
import dev.vis.ark.security.PasswordHealth
import dev.vis.ark.security.ProtectedPasswordCsv
import dev.vis.ark.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-screen Ark-styled CSV export flow allowing AES-256 password protection via
 * either manual password entry or the built-in PasswordGeneratorScreen, re-using
 * StrengthMeterCard without UI duplication.
 */
@Composable
fun CsvExportScreen(
    loginCount: Int,
    onBack: () -> Unit,
    onExportPlain: () -> Unit,
    onExportEncrypted: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var protectWithPassword by remember { mutableStateOf(Prefs.encryptPasswordCsvExport) }
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var showGenerator by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val minLen = ProtectedPasswordCsv.MIN_PASSWORD_LENGTH
    val strength = remember(password) { PasswordHealth.evaluateStrength(password) }
    val mismatch = confirm.isNotEmpty() && confirm != password
    val tooShort = password.isNotEmpty() && password.length < minLen
    val canSubmit = !busy && (
        !protectWithPassword ||
            (password.length >= minLen && password == confirm)
        )

    fun submit() {
        if (busy) return
        errorMsg = null
        if (!protectWithPassword) {
            onExportPlain()
            return
        }
        val pw = password
        if (pw.length < minLen) {
            errorMsg = "Password must be at least %s characters".t(minLen)
            return
        }
        if (pw != confirm) {
            errorMsg = "Passwords don't match".t
            return
        }
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching { ProtectedPasswordCsv.encrypt(Vault.exportCsv(), pw) }
            }
            busy = false
            result
                .onSuccess { onExportEncrypted(it) }
                .onFailure { errorMsg = it.message ?: "Couldn't encrypt the export".t }
        }
    }

    Box(Modifier.fillMaxSize()) {
        FullScreen(
            title = "Export passwords".t,
            onBack = { if (!busy) onBack() },
            handleBack = !showGenerator && !busy,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .imePadding(),
            ) {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // Hero summary card
                    item {
                        Surface(
                            shape = RoundedCornerShape(rd(24.dp)),
                            color = cs.surfaceContainerHighest.glassy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(18.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Box(
                                    Modifier
                                        .size(46.dp)
                                        .clip(MaterialShapes.Cookie6Sided.toShape())
                                        .background(cs.primaryContainer),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    MIcon(Sym.Shield, null, tint = cs.onPrimaryContainer)
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        when (loginCount) {
                                            1 -> "1 password ready to export".t
                                            else -> "%s passwords ready to export".t(loginCount)
                                        },
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        if (protectWithPassword) {
                                            "Protected with AES-256 encryption before saving".t
                                        } else {
                                            "Standard Chrome & Firefox compatible CSV".t
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }

                    // Synced preference toggle
                    item {
                        ToggleRow(
                            title = "Protect CSV with password".t,
                            subtitle = "Encrypt this CSV file with a password you choose".t,
                            checked = protectWithPassword,
                            index = 0,
                            count = 1,
                            enabled = !busy,
                            modifier = Modifier.testTag("csv_export_encrypt_toggle"),
                            onChange = { on ->
                                protectWithPassword = on
                                Prefs.encryptPasswordCsvExport = on
                                errorMsg = null
                            },
                        )
                    }

                    item {
                        AnimatedVisibility(
                            visible = protectWithPassword,
                            enter = fadeIn() + expandVertically(),
                            exit = fadeOut() + shrinkVertically(),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(rd(24.dp)),
                                color = cs.surfaceContainerHigh.glassy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        FilledTonalButton(
                                            onClick = { showGenerator = true },
                                            enabled = !busy,
                                            shape = CircleShape,
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("csv_export_open_generator"),
                                        ) {
                                            MIcon(Sym.Password, null, Modifier.size(18.dp))
                                            Spacer(Modifier.width(8.dp))
                                            FitText("Generate password".t)
                                        }
                                        FilledTonalIconButton(
                                            onClick = {
                                                val pw = PasswordHealth.generate()
                                                password = pw
                                                confirm = pw
                                                showPassword = true
                                                errorMsg = null
                                            },
                                            enabled = !busy,
                                            modifier = Modifier
                                                .size(48.dp)
                                                .testTag("csv_export_quick_generate"),
                                        ) {
                                            MIcon(Sym.Refresh, "Quick generate".t)
                                        }
                                    }

                                    OutlinedTextField(
                                        value = password,
                                        onValueChange = { password = it; errorMsg = null },
                                        enabled = !busy,
                                        label = { Text("Export password".t) },
                                        leadingIcon = { MIcon(Sym.Lock, null) },
                                        singleLine = true,
                                        isError = tooShort,
                                        shape = RoundedCornerShape(rd(18.dp)),
                                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                                        keyboardOptions = KeyboardOptions(
                                            keyboardType = KeyboardType.Password,
                                            autoCorrectEnabled = false,
                                            imeAction = ImeAction.Next,
                                        ),
                                        trailingIcon = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                IconButton(onClick = { showPassword = !showPassword }) {
                                                    MIcon(
                                                        if (showPassword) Sym.VisibilityHidden else Sym.Visibility,
                                                        if (showPassword) "Hide".t else "Show".t,
                                                    )
                                                }
                                                if (password.isNotEmpty()) {
                                                    IconButton(onClick = { copySecret(ctx, "Password".t, password, true) }) {
                                                        MIcon(Sym.ContentCopy, "Copy password".t)
                                                    }
                                                }
                                            }
                                        },
                                        supportingText = {
                                            Text(
                                                if (tooShort) "At least %s characters".t(minLen)
                                                else "Keep this password safe: you'll need it to import this CSV".t,
                                            )
                                        },
                                        modifier = Modifier.fillMaxWidth().testTag("csv_export_password_input"),
                                    )

                                    if (password.isNotEmpty()) {
                                        StrengthMeterCard(password = password)
                                        if (password.length >= minLen && strength.score0to100 < 55) {
                                            Text(
                                                "Tip: try a longer or generated password for stronger protection".t,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = cs.tertiary,
                                            )
                                        }
                                    }

                                    OutlinedTextField(
                                        value = confirm,
                                        onValueChange = { confirm = it; errorMsg = null },
                                        enabled = !busy,
                                        label = { Text("Confirm password".t) },
                                        leadingIcon = { MIcon(Sym.Lock, null) },
                                        singleLine = true,
                                        isError = mismatch,
                                        shape = RoundedCornerShape(rd(18.dp)),
                                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                                        keyboardOptions = KeyboardOptions(
                                            keyboardType = KeyboardType.Password,
                                            autoCorrectEnabled = false,
                                            imeAction = ImeAction.Done,
                                        ),
                                        keyboardActions = KeyboardActions(onDone = { if (canSubmit) submit() }),
                                        supportingText = if (mismatch) ({ Text("Passwords don't match".t) }) else null,
                                        modifier = Modifier.fillMaxWidth().testTag("csv_export_confirm_input"),
                                    )
                                }
                            }
                        }
                    }

                    item {
                        AnimatedVisibility(
                            visible = !protectWithPassword,
                            enter = fadeIn() + expandVertically(),
                            exit = fadeOut() + shrinkVertically(),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(rd(20.dp)),
                                color = cs.errorContainer.copy(alpha = 0.72f),
                                contentColor = cs.onErrorContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    MIcon(Sym.LockOpen, null, tint = cs.onErrorContainer)
                                    Text(
                                        "Unencrypted CSV files can be read by any app or person who opens them.".t,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onErrorContainer,
                                    )
                                }
                            }
                        }
                    }

                    errorMsg?.let { err ->
                        item {
                            Surface(
                                shape = RoundedCornerShape(rd(18.dp)),
                                color = cs.errorContainer,
                                contentColor = cs.onErrorContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    err,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                )
                            }
                        }
                    }

                    if (busy) {
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                                Text(
                                    "Encrypting CSV…".t,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                // Sticky bottom pill bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(cs.surface)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onBack,
                        enabled = !busy,
                        shape = CircleShape,
                        modifier = Modifier.weight(0.85f).heightIn(min = 52.dp),
                    ) {
                        FitText("Cancel".t)
                    }
                    Button(
                        onClick = ::submit,
                        enabled = canSubmit,
                        shape = CircleShape,
                        modifier = Modifier.weight(1.35f).heightIn(min = 52.dp).testTag("csv_export_submit_button"),
                    ) {
                        MIcon(Sym.Download, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        FitText(
                            if (protectWithPassword) "Export encrypted CSV".t
                            else "Export unencrypted CSV".t,
                        )
                    }
                }
            }
        }

        if (showGenerator) {
            PasswordGeneratorScreen(
                primaryActionLabel = "Use password".t,
                onBack = { showGenerator = false },
                onUse = {
                    password = it
                    confirm = it
                    showPassword = true
                    errorMsg = null
                    showGenerator = false
                },
            )
        }
    }
}

/**
 * Full-screen Ark-styled unlock prompt shown automatically whenever an imported CSV
 * is detected to be password-protected.
 */
@Composable
fun CsvImportPasswordScreen(
    fileName: String,
    protectedText: String,
    onBack: () -> Unit,
    onImported: (Int) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    fun unlock() {
        if (busy) return
        val pw = password
        if (pw.isEmpty()) {
            errorMsg = "Enter the password used to export this CSV".t
            return
        }
        errorMsg = null
        busy = true
        scope.launch {
            val decrypted = withContext(Dispatchers.Default) {
                runCatching { ProtectedPasswordCsv.decrypt(protectedText, pw) }
            }
            if (decrypted.isSuccess) {
                val plainCsv = decrypted.getOrNull().orEmpty()
                val importedCount = withContext(Dispatchers.IO) { Vault.importCsv(plainCsv) }
                busy = false
                if (importedCount > 0) {
                    onImported(importedCount)
                } else {
                    errorMsg = "File unlocked, but no valid logins were found inside.".t
                }
            } else {
                busy = false
                errorMsg = when (decrypted.exceptionOrNull()) {
                    is ProtectedPasswordCsv.WrongPasswordException ->
                        "Incorrect password. Check your password and try again.".t
                    is ProtectedPasswordCsv.InvalidFormatException ->
                        "This encrypted CSV file appears damaged or incomplete.".t
                    else -> "Couldn't unlock this CSV file.".t
                }
            }
        }
    }

    FullScreen(
        title = "Unlock CSV".t,
        onBack = { if (!busy) onBack() },
        handleBack = !busy,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Surface(
                        shape = RoundedCornerShape(rd(24.dp)),
                        color = cs.surfaceContainerHighest.glassy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Box(
                                Modifier
                                    .size(46.dp)
                                    .clip(MaterialShapes.Cookie6Sided.toShape())
                                    .background(cs.primaryContainer),
                                contentAlignment = Alignment.Center,
                            ) {
                                MIcon(Sym.Lock, null, tint = cs.onPrimaryContainer)
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "Encrypted CSV detected".t,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    fileName.ifBlank { "Ark passwords CSV" },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                item {
                    Surface(
                        shape = RoundedCornerShape(rd(24.dp)),
                        color = cs.surfaceContainerHigh.glassy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            OutlinedTextField(
                                value = password,
                                onValueChange = { password = it; errorMsg = null },
                                enabled = !busy,
                                label = { Text("Export password".t) },
                                leadingIcon = { MIcon(Sym.Password, null) },
                                singleLine = true,
                                isError = errorMsg != null,
                                shape = RoundedCornerShape(rd(18.dp)),
                                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    autoCorrectEnabled = false,
                                    imeAction = ImeAction.Done,
                                ),
                                keyboardActions = KeyboardActions(onDone = { unlock() }),
                                trailingIcon = {
                                    if (password.isNotEmpty()) {
                                        IconButton(onClick = { showPassword = !showPassword }) {
                                            MIcon(
                                                if (showPassword) Sym.VisibilityHidden else Sym.Visibility,
                                                if (showPassword) "Hide".t else "Show".t,
                                            )
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().testTag("csv_import_password_input"),
                            )
                        }
                    }
                }

                errorMsg?.let { err ->
                    item {
                        Surface(
                            shape = RoundedCornerShape(rd(18.dp)),
                            color = cs.errorContainer,
                            contentColor = cs.onErrorContainer,
                            modifier = Modifier.fillMaxWidth().testTag("csv_import_error_card"),
                        ) {
                            Text(
                                err,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    }
                }

                if (busy) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                            Text(
                                "Unlocking and importing…".t,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(cs.surface)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onBack,
                    enabled = !busy,
                    shape = CircleShape,
                    modifier = Modifier.weight(0.85f).heightIn(min = 52.dp),
                ) {
                    FitText("Cancel".t)
                }
                Button(
                    onClick = ::unlock,
                    enabled = !busy && password.isNotEmpty(),
                    shape = CircleShape,
                    modifier = Modifier.weight(1.35f).heightIn(min = 52.dp).testTag("csv_import_unlock_button"),
                ) {
                    MIcon(Sym.LockOpen, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    FitText("Unlock & import".t)
                }
            }
        }
    }
}
