@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package dev.vis.ark.ui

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Engine
import dev.vis.ark.data.Prefs
import dev.vis.ark.t

/**
 * Full-screen Secure DNS (DNS over HTTPS) settings page.
 * Preserves unsaved custom resolver input across configuration changes and validates https:// URLs.
 */
@Composable
fun SecureDnsScreen(onBack: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    var selected by rememberSaveable { mutableIntStateOf(Prefs.doh) }
    var custom by rememberSaveable { mutableStateOf(Prefs.dohCustom.ifBlank { "https://" }) }
    val isCustom = selected == Engine.DOH_CUSTOM
    val validCustom = Engine.validDoh(custom)
    val showError = isCustom && !validCustom && custom.length > 8

    fun applyCustom() {
        if (!validCustom) return
        Prefs.dohCustom = custom.trim()
        Prefs.doh = Engine.DOH_CUSTOM
        Engine.applySettings()
        Browser.host?.snack("Custom Secure DNS applied".t)
        onBack()
    }

    FullScreen("Secure DNS".t, onBack) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .imePadding()
                .navigationBarsPadding()
                .padding(bottom = 36.dp),
        ) {
            Text(
                "DNS over HTTPS encrypts your domain lookups so your network provider or local Wi-Fi cannot easily see or tamper with which sites you visit.".t,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )

            SectionLabel("Resolver".t)
            val totalRows = Engine.DOH.size + 1
            Engine.DOH.forEachIndexed { i, d ->
                val active = selected == i
                Surface(
                    shape = segmentShape(i, totalRows),
                    color = if (active) cs.primaryContainer else cs.surfaceContainerHighest,
                    contentColor = if (active) cs.onPrimaryContainer else cs.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 2.dp)
                        .clip(segmentShape(i, totalRows))
                        .selectable(selected = active, role = Role.RadioButton) {
                            selected = i
                            Prefs.doh = i
                            Engine.applySettings()
                        }
                        .testTag("doh_option_$i"),
                ) {
                    Row(
                        Modifier.heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = active,
                            onClick = null,
                            colors = RadioButtonDefaults.colors(
                                selectedColor = cs.onPrimaryContainer,
                                unselectedColor = cs.onSurfaceVariant,
                            ),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(if (d.uri == null) "Off".t else d.name, style = MaterialTheme.typography.titleMedium)
                            Text(
                                d.uri ?: "Uses Android's network or Private DNS setting".t,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (active) cs.onPrimaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            Surface(
                shape = segmentShape(Engine.DOH.size, totalRows),
                color = if (isCustom) cs.primaryContainer else cs.surfaceContainerHighest,
                contentColor = if (isCustom) cs.onPrimaryContainer else cs.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 2.dp)
                    .clip(segmentShape(Engine.DOH.size, totalRows))
                    .selectable(selected = isCustom, role = Role.RadioButton) { selected = Engine.DOH_CUSTOM }
                    .testTag("doh_option_custom"),
            ) {
                Row(
                    Modifier.heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = isCustom,
                        onClick = null,
                        colors = RadioButtonDefaults.colors(
                            selectedColor = cs.onPrimaryContainer,
                            unselectedColor = cs.onSurfaceVariant,
                        ),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Custom".t, style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (Prefs.doh == Engine.DOH_CUSTOM && Prefs.dohCustom.isNotBlank()) Prefs.dohCustom
                            else "Enter your own DNS-over-HTTPS endpoint".t,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isCustom) cs.onPrimaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (isCustom) {
                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = custom,
                    onValueChange = { custom = it.trim() },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    label = { Text("Resolver URL".t) },
                    isError = showError,
                    supportingText = {
                        Text(
                            if (showError) "Needs a full https:// address with a valid host".t
                            else "e.g. https://dns.example.com/dns-query".t,
                        )
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { applyCustom() }),
                    modifier = Modifier.fillMaxWidth().testTag("doh_custom_url_input"),
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    enabled = validCustom,
                    onClick = ::applyCustom,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("doh_apply_custom_button"),
                ) {
                    Text("Use this resolver".t)
                }
            }

            SectionLabel("How it works".t)
            Surface(
                shape = RoundedCornerShape(rd(28.dp)),
                color = cs.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "Ark uses TRR-first mode: lookups go to your chosen HTTPS resolver first and fall back to the system resolver if the server cannot answer (such as on captive Wi-Fi portals).".t,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(20.dp),
                )
            }
        }
    }
}
