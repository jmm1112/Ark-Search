@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package dev.vis.ark.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.vis.ark.MainActivity
import dev.vis.ark.browser.Browser
import dev.vis.ark.data.Backup
import dev.vis.ark.data.DomainRules
import dev.vis.ark.data.Prefs
import dev.vis.ark.data.Saved
import dev.vis.ark.data.Vault
import dev.vis.ark.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Decides when to gently remind the user to export a fresh encrypted .arkbackup. */
object BackupReminderPolicy {
    private const val STALE_AFTER_MS = 30L * 24 * 60 * 60 * 1000L
    private const val SNOOZE_MS = 7L * 24 * 60 * 60 * 1000L

    fun shouldShow(
        itemCount: Int,
        lastBackupAt: Long,
        changesSinceBackup: Int,
        dismissedAt: Long,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (itemCount < 3) return false
        if (dismissedAt > 0L && nowMs - dismissedAt < SNOOZE_MS) return false
        return lastBackupAt <= 0L || changesSinceBackup >= 5 || (nowMs - lastBackupAt) > STALE_AFTER_MS
    }

    fun currentItemCount(): Int {
        Saved.load()
        dev.vis.ark.data.Spaces.load()
        return Vault.logins.size + Saved.list.size + Prefs.pins.size + DomainRules.all().size + dev.vis.ark.data.Spaces.list.size
    }

    fun formatAgo(atMs: Long, nowMs: Long = System.currentTimeMillis()): String {
        if (atMs <= 0L) return ""
        val elapsed = (nowMs - atMs).coerceAtLeast(0L)
        val hours = elapsed / (60L * 60 * 1000L)
        val days = hours / 24L
        return when {
            hours < 1L -> "Just now".t
            days < 1L -> "%sh ago".t(hours)
            else -> "%sd ago".t(days)
        }
    }
}

/**
 * Full-screen Encrypted Backup & Restore page.
 * Preserves password inputs and mode across configuration changes and prevents dismissing while busy.
 */
@Composable
fun BackupScreen(activity: MainActivity, onBack: () -> Unit, isActive: Boolean = true) {
    val cs = MaterialTheme.colorScheme
    var mode by rememberSaveable { mutableIntStateOf(0) } // 0: create, 1: restore
    var password by rememberSaveable { mutableStateOf("") }
    var again by rememberSaveable { mutableStateOf("") }
    var showPassword by rememberSaveable { mutableStateOf(false) }
    var restoreBytes by remember { mutableStateOf<ByteArray?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var skippedRestoreNotice by remember { mutableStateOf<Backup.RestoreSummary?>(null) }
    val scope = rememberCoroutineScope()

    val saving = mode == 0
    val canSubmit = if (saving) {
        password.length >= 8 && password == again
    } else {
        restoreBytes != null && password.isNotEmpty()
    }

    // Prevent leaving mid-encryption/restore or accidentally dismissing skipped-profile warning.
    BackHandler(enabled = isActive && (busy || skippedRestoreNotice != null)) {}

    val showReminder = BackupReminderPolicy.shouldShow(
        itemCount = BackupReminderPolicy.currentItemCount(),
        lastBackupAt = Prefs.lastBackupAt,
        changesSinceBackup = Prefs.lastBackupChanges,
        dismissedAt = Prefs.backupReminderDismissedAt,
    )

    FullScreen("Encrypted backup".t, onBack = { if (!busy) onBack() }) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .imePadding()
                .navigationBarsPadding()
                .padding(bottom = 36.dp),
        ) {
            if (showReminder) {
                val hi = updateHighlightColors(cs)
                Surface(
                    shape = RoundedCornerShape(rd(24.dp)),
                    color = hi.cardBg,
                    contentColor = hi.cardFg,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp).testTag("backup_reminder_card"),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            if (Prefs.lastBackupAt <= 0L) "No backup exported yet".t else "Changes waiting for backup".t,
                            style = MaterialTheme.typography.titleMedium,
                            color = hi.cardFg,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Protect your bookmarks, passwords and spaces in a password-locked .arkbackup file.".t,
                            style = MaterialTheme.typography.bodySmall,
                            color = hi.cardFg.copy(alpha = 0.85f),
                        )
                        Spacer(Modifier.height(10.dp))
                        Row {
                            if (!saving) {
                                androidx.compose.material3.TextButton(
                                    onClick = { mode = 0; error = null },
                                    colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = hi.cardFg),
                                ) { Text("Create backup".t) }
                            }
                            androidx.compose.material3.TextButton(
                                onClick = { Prefs.backupReminderDismissedAt = System.currentTimeMillis() },
                                colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = hi.cardFg),
                                modifier = Modifier.testTag("backup_reminder_dismiss_button"),
                            ) { Text("Remind later".t) }
                        }
                    }
                }
            }

            ChoiceGroup(
                title = "Action".t,
                options = listOf("Create backup".t, "Restore backup".t),
                selected = mode,
                enabled = !busy,
                index = 0,
                count = 1,
            ) { next ->
                if (next != mode) {
                    mode = next
                    password = ""
                    again = ""
                    error = null
                }
            }

            if (Prefs.lastBackupAt > 0L) {
                Text(
                    "Last backup: %s".t(BackupReminderPolicy.formatAgo(Prefs.lastBackupAt)),
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
                )
            } else {
                Spacer(Modifier.height(14.dp))
            }

            Surface(
                shape = RoundedCornerShape(rd(28.dp)),
                color = cs.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(18.dp), verticalAlignment = Alignment.Top) {
                    MIcon(if (saving) Sym.Backup else Sym.Upload, null, Modifier.size(24.dp), tint = cs.primary)
                    Spacer(Modifier.width(14.dp))
                    Text(
                        if (saving) {
                            "Saves your settings, custom search engines, profiles, spaces, pins, open tabs, history, and saved passwords, cards, and addresses into one encrypted file. Website sign-ins (cookies) aren't included. If you forget the password, the backup cannot be recovered.".t
                        } else {
                            "Settings are replaced with the backup's settings; passwords, history, and tabs are merged into what's on this device. Ark restarts automatically after restoring.".t
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                    )
                }
            }

            if (!saving) {
                SectionLabel("Backup file".t)
                Surface(
                    shape = RoundedCornerShape(rd(28.dp)),
                    color = cs.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.padding(start = 18.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (restoreBytes != null) "Backup file loaded".t else "No file chosen yet".t,
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                restoreBytes?.let {
                                    android.text.format.Formatter.formatShortFileSize(activity, it.size.toLong())
                                } ?: "Select an .arkbackup file to decrypt".t,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        FilledTonalButton(
                            enabled = !busy,
                            onClick = {
                                error = null
                                activity.openBackup { bytes ->
                                    if (bytes == null) error = "Couldn't read that file".t
                                    else {
                                        restoreBytes = bytes
                                        password = ""
                                    }
                                }
                            },
                            modifier = Modifier.testTag("choose_backup_file_button"),
                        ) {
                            Text(if (restoreBytes == null) "Choose file".t else "Change".t)
                        }
                    }
                }
            }

            SectionLabel("Encryption password".t)
            OutlinedTextField(
                value = password,
                onValueChange = { password = it; error = null },
                enabled = !busy,
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                label = { Text("Backup password".t) },
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                    imeAction = if (saving) ImeAction.Next else ImeAction.Done,
                ),
                trailingIcon = {
                    if (password.isNotEmpty()) {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            MIcon(if (showPassword) Sym.VisibilityHidden else Sym.Visibility, if (showPassword) "Hide password".t else "Show password".t)
                        }
                    }
                },
                supportingText = if (saving) ({ Text("At least 8 characters".t) }) else null,
                modifier = Modifier.fillMaxWidth().testTag("backup_password_input"),
            )

            if (saving) {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = again,
                    onValueChange = { again = it; error = null },
                    enabled = !busy,
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    label = { Text("Confirm password".t) },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done,
                    ),
                    isError = again.isNotEmpty() && again != password,
                    supportingText = if (again.isNotEmpty() && again != password) ({ Text("Passwords don't match".t) }) else null,
                    modifier = Modifier.fillMaxWidth().testTag("backup_password_confirm_input"),
                )
            }

            error?.let { err ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = cs.errorContainer,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                ) {
                    Text(
                        err,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }

            if (busy) {
                Spacer(Modifier.height(14.dp))
                LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                Text(
                    if (saving) "Encrypting backup…".t else "Decrypting and restoring…".t,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            Spacer(Modifier.height(24.dp))
            Button(
                enabled = canSubmit && !busy,
                onClick = {
                    error = null
                    val pw = password
                    if (saving) {
                        val runExport = {
                            busy = true
                            Browser.saveNow(sync = true)
                            scope.launch(Dispatchers.Default) {
                                val r = runCatching { Backup.export(activity, pw) }
                                withContext(Dispatchers.Main) {
                                    busy = false
                                    r.onSuccess { bytes ->
                                        activity.saveBackup(bytes)
                                        onBack()
                                    }.onFailure {
                                        error = "Couldn't make the backup: %s".t(it.message ?: "")
                                    }
                                }
                            }
                        }
                        // A backup holds every profile's tabs and history, so locked profiles are confirmed first.
                        dev.vis.ark.data.Profiles.load()
                        if (dev.vis.ark.data.Profiles.list.any { it.locked } && activity.canAuthenticate()) {
                            activity.authenticate("Back up locked profiles".t, "Confirm it's you".t) { ok -> if (ok) runExport() }
                        } else {
                            runExport()
                        }
                    } else {
                        busy = true
                        val data = restoreBytes ?: run { busy = false; return@Button }
                        Browser.saveNow(sync = true)
                        Browser.frozen = true
                        scope.launch(Dispatchers.Default) {
                            val r = runCatching { Backup.restoreWithSummary(activity, data, pw) }
                            withContext(Dispatchers.Main) {
                                busy = false
                                r.onSuccess { summary ->
                                    if (summary.skippedProfiles.isNotEmpty()) {
                                        skippedRestoreNotice = summary
                                    } else {
                                        Browser.host?.snack("Restored %s. Restarting…".t(summary.message))
                                        delay(1_200)
                                        activity.restartArk()
                                    }
                                }.onFailure {
                                    Browser.frozen = false
                                    error = it.message ?: "Couldn't restore backup".t
                                }
                            }
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("backup_submit_button"),
            ) {
                Text(if (saving) "Save encrypted backup".t else "Restore backup".t)
            }
        }
    }

    skippedRestoreNotice?.let { summary ->
        val skippedNames = summary.skippedProfiles.joinToString(", ")
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Backup restored with skipped profiles".t) },
            text = {
                Text(
                    "Restored %s.\n\nSkipped profile(s) because all 5 profile slots are full: %s.\n\nTheir tabs, history, and photo were not added to Personal.".t(
                        summary.message,
                        skippedNames,
                    ),
                    modifier = Modifier.testTag("backup_skipped_dialog_text"),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        skippedRestoreNotice = null
                        activity.restartArk()
                    },
                    modifier = Modifier.testTag("backup_skipped_restart_button"),
                ) {
                    Text("Restart".t)
                }
            },
        )
    }
}
