@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.ProxyConfig
import dev.vis.ark.data.Prefs
import dev.vis.ark.t

@Composable
fun ProxySettingsScreen(onBack: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    var enabled by remember { mutableStateOf(Prefs.proxyMode != ProxyConfig.MODE_OFF) }
    var protocol by remember {
        mutableIntStateOf(
            if (Prefs.proxyMode == ProxyConfig.MODE_SOCKS5) ProxyConfig.MODE_SOCKS5 else ProxyConfig.MODE_HTTP,
        )
    }
    var host by remember { mutableStateOf(Prefs.proxyHost) }
    var portText by remember { mutableStateOf(Prefs.proxyPort.takeIf { it in 1..65535 }?.toString() ?: "8080") }
    var bypass by remember { mutableStateOf(Prefs.proxyBypass) }
    var user by remember { mutableStateOf(ProxyConfig.username()) }
    var pass by remember { mutableStateOf(ProxyConfig.password()) }
    var showPass by remember { mutableStateOf(false) }

    val parsedPort = portText.toIntOrNull() ?: 0
    val valid = ProxyConfig.isValidConfig(protocol, host, parsedPort)

    FullScreen("Proxy".t, onBack) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.navigationBarsPadding().imePadding(),
        ) {
            item {
                ToggleRow(
                    title = "Use proxy".t,
                    subtitle = if (enabled) (if (protocol == ProxyConfig.MODE_SOCKS5) "SOCKS5" else "HTTP") else "Off".t,
                    checked = enabled,
                    index = 0,
                    count = 1,
                    modifier = Modifier.testTag("proxy_enabled_toggle"),
                    onChange = { on ->
                        enabled = on
                        if (!on && Prefs.proxyMode != ProxyConfig.MODE_OFF) {
                            Prefs.proxyMode = ProxyConfig.MODE_OFF
                            ProxyConfig.apply()
                            Browser.host?.snack("Proxy turned off".t)
                        }
                    },
                )
            }

            item {
                Surface(
                    shape = RoundedCornerShape(rd(20.dp)),
                    color = cs.surfaceContainerHigh.glassy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "Applies immediately to Ark's downloads, metadata fetches, and updates. Credentials stay encrypted on this device and are excluded from sync and backups. Note: web page traffic inside GeckoView uses the system network stack.".t,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }

            item {
                AnimatedVisibility(
                    visible = enabled,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically(),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                        ) {
                            val protocols = listOf(
                                ProxyConfig.MODE_HTTP to "HTTP",
                                ProxyConfig.MODE_SOCKS5 to "SOCKS5",
                            )
                            protocols.forEachIndexed { idx, (m, label) ->
                                ToggleButton(
                                    checked = protocol == m,
                                    onCheckedChange = { protocol = m },
                                    shapes = if (idx == 0) {
                                        ButtonGroupDefaults.connectedLeadingButtonShapes()
                                    } else {
                                        ButtonGroupDefaults.connectedTrailingButtonShapes()
                                    },
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("proxy_mode_$m"),
                                ) {
                                    FitText(label)
                                }
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(
                                value = host,
                                onValueChange = { host = it },
                                label = { Text("Host".t) },
                                placeholder = { Text("127.0.0.1") },
                                singleLine = true,
                                shape = RoundedCornerShape(rd(18.dp)),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                                modifier = Modifier.fillMaxWidth().testTag("proxy_host_input"),
                            )
                            OutlinedTextField(
                                value = portText,
                                onValueChange = { portText = it.filter(Char::isDigit).take(5) },
                                label = { Text("Port".t) },
                                isError = parsedPort !in 1..65535,
                                singleLine = true,
                                shape = RoundedCornerShape(rd(18.dp)),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth().testTag("proxy_port_input"),
                            )
                            OutlinedTextField(
                                value = user,
                                onValueChange = { user = it },
                                label = { Text("Username (optional)".t) },
                                singleLine = true,
                                shape = RoundedCornerShape(rd(18.dp)),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = pass,
                                onValueChange = { pass = it },
                                label = { Text("Password (optional)".t) },
                                singleLine = true,
                                visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    if (pass.isNotEmpty()) {
                                        IconButton(onClick = { showPass = !showPass }) {
                                            MIcon(
                                                if (showPass) Sym.VisibilityHidden else Sym.Visibility,
                                                if (showPass) "Hide password".t else "Show password".t,
                                            )
                                        }
                                    }
                                },
                                shape = RoundedCornerShape(rd(18.dp)),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = bypass,
                                onValueChange = { bypass = it },
                                label = { Text("Bypass list".t) },
                                placeholder = { Text("localhost, 127.0.0.1, *.local") },
                                singleLine = true,
                                shape = RoundedCornerShape(rd(18.dp)),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        Spacer(Modifier.height(4.dp))
                        Button(
                            onClick = {
                                Prefs.proxyMode = protocol
                                Prefs.proxyHost = host.trim()
                                Prefs.proxyPort = if (parsedPort in 1..65535) parsedPort else 8080
                                Prefs.proxyBypass = bypass.trim()
                                ProxyConfig.saveCredentials(user, pass)
                                ProxyConfig.apply()
                                Browser.host?.snack("Proxy saved: %s".t(ProxyConfig.summary()))
                                onBack()
                            },
                            enabled = valid,
                            shape = CircleShape,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag("proxy_save_button"),
                        ) {
                            FitText("Save".t)
                        }
                    }
                }
            }
        }
    }
}
