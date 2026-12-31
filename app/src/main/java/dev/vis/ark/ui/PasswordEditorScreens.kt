@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.vis.ark.net.Net
import dev.vis.ark.data.Vault
import dev.vis.ark.security.PasswordHealth
import dev.vis.ark.t
import kotlin.math.roundToInt

private enum class GenMode(val label: String) {
    RANDOM("Random"),
    PASSPHRASE("Passphrase"),
    PIN("PIN"),
}

private fun colorizePassword(
    password: String,
    letterColor: Color,
    digitColor: Color,
    symbolColor: Color,
): AnnotatedString = buildAnnotatedString {
    password.forEach { ch ->
        val color = when {
            ch.isDigit() -> digitColor
            !ch.isLetter() -> symbolColor
            else -> letterColor
        }
        pushStyle(SpanStyle(color = color))
        append(ch)
        pop()
    }
}

@Composable
internal fun StrengthMeterCard(
    password: String,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val strength = remember(password) { PasswordHealth.evaluateStrength(password) }
    val crackTime = remember(strength.entropyBits) { PasswordHealth.estimateCrackTime(strength.entropyBits) }
    val accent by animateColorAsState(
        when {
            strength.score0to100 >= 80 -> cs.primary
            strength.score0to100 >= 55 -> cs.secondary
            strength.score0to100 >= 35 -> cs.tertiary
            else -> cs.error
        },
        label = "strength_color",
    )
    val badgeBg by animateColorAsState(
        when {
            strength.score0to100 >= 80 -> cs.primaryContainer
            strength.score0to100 >= 55 -> cs.secondaryContainer
            strength.score0to100 >= 35 -> cs.tertiaryContainer
            else -> cs.errorContainer
        },
        label = "strength_bg",
    )
    val badgeFg by animateColorAsState(
        when {
            strength.score0to100 >= 80 -> cs.onPrimaryContainer
            strength.score0to100 >= 55 -> cs.onSecondaryContainer
            strength.score0to100 >= 35 -> cs.onTertiaryContainer
            else -> cs.onErrorContainer
        },
        label = "strength_fg",
    )

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LinearWavyProgressIndicator(
            progress = { (strength.score0to100 / 100f).coerceIn(0.05f, 1f) },
            color = accent,
            trackColor = cs.surfaceContainerHighest,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(shape = CircleShape, color = badgeBg) {
                Text(
                    "${strength.label.t} · ${strength.score0to100}%",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = badgeFg,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            Text(
                "${strength.entropyBits.roundToInt()} ${"bits".t} · ${crackTime.t}",
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * Full-screen Ark-styled password generator supporting Random, Passphrase, and PIN modes,
 * entropy & crack-time estimation, color-coded characters, quick presets, and in-memory history.
 */
@Composable
fun PasswordGeneratorScreen(
    primaryActionLabel: String,
    onBack: () -> Unit,
    onUse: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    var mode by remember { mutableStateOf(GenMode.RANDOM) }
    var opts by remember { mutableStateOf(PasswordHealth.GeneratorOptions()) }
    var generated by remember { mutableStateOf(PasswordHealth.generate(opts)) }
    val history = remember { mutableStateListOf<String>() }

    fun regen(next: PasswordHealth.GeneratorOptions = opts, recordPrevious: Boolean = true) {
        if (recordPrevious && generated.isNotEmpty() && history.firstOrNull() != generated) {
            history.add(0, generated)
            if (history.size > 5) history.removeAt(history.lastIndex)
        }
        opts = next
        generated = PasswordHealth.generate(next)
    }

    fun selectMode(nextMode: GenMode) {
        mode = nextMode
        regen(
            opts.copy(
                passphrase = nextMode == GenMode.PASSPHRASE,
                pinMode = nextMode == GenMode.PIN,
            ),
            recordPrevious = true,
        )
    }

    val activeClassCount = listOf(opts.uppercase, opts.lowercase, opts.digits, opts.symbols).count { it }

    FullScreen(
        title = "Password generator".t,
        onBack = onBack,
        handleBack = true,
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
                // Hero preview card
                item {
                    Surface(
                        shape = RoundedCornerShape(rd(24.dp)),
                        color = cs.surfaceContainerHighest.glassy,
                        modifier = Modifier.fillMaxWidth().testTag("generator_preview_card"),
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    Modifier
                                        .size(40.dp)
                                        .clip(MaterialShapes.Cookie6Sided.toShape())
                                        .background(cs.primaryContainer),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    MIcon(Sym.Password, null, Modifier.size(20.dp), tint = cs.onPrimaryContainer)
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        when (mode) {
                                            GenMode.RANDOM -> "Random password".t
                                            GenMode.PASSPHRASE -> "Memorable passphrase".t
                                            GenMode.PIN -> "Numeric PIN".t
                                        },
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "Generated locally with SecureRandom".t,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                FilledTonalIconButton(
                                    onClick = { regen() },
                                    modifier = Modifier.size(48.dp).testTag("generator_refresh_button"),
                                ) {
                                    MIcon(Sym.Refresh, "Regenerate".t)
                                }
                            }

                            Surface(
                                shape = RoundedCornerShape(rd(18.dp)),
                                color = cs.surfaceContainerLowest,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                AnimatedContent(
                                    targetState = generated,
                                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                                    label = "generated_password",
                                ) { value ->
                                    Text(
                                        text = colorizePassword(
                                            password = value,
                                            letterColor = cs.onSurface,
                                            digitColor = cs.primary,
                                            symbolColor = cs.tertiary,
                                        ),
                                        style = MaterialTheme.typography.titleLarge.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 18.dp)
                                            .testTag("generator_output_text"),
                                    )
                                }
                            }

                            StrengthMeterCard(password = generated)
                        }
                    }
                }

                // Connected pill mode selector: Random | Passphrase | PIN
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                    ) {
                        GenMode.entries.forEachIndexed { idx, m ->
                            ToggleButton(
                                checked = mode == m,
                                onCheckedChange = { if (mode != m) selectMode(m) },
                                shapes = when (idx) {
                                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                    GenMode.entries.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("generator_mode_${m.name.lowercase()}"),
                            ) {
                                FitText(m.label.t)
                            }
                        }
                    }
                }

                // Mode-specific controls
                when (mode) {
                    GenMode.RANDOM -> {
                        item {
                            Surface(
                                shape = RoundedCornerShape(rd(22.dp)),
                                color = cs.surfaceContainerHigh.glassy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text("Length".t, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                                        Surface(shape = CircleShape, color = cs.primaryContainer) {
                                            Text(
                                                "${opts.length}",
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                color = cs.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                            )
                                        }
                                    }
                                    Slider(
                                        value = opts.length.toFloat(),
                                        onValueChange = { regen(opts.copy(length = it.roundToInt()), recordPrevious = false) },
                                        valueRange = 8f..64f,
                                        modifier = Modifier.testTag("generator_length_slider"),
                                    )
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        items(listOf(12, 16, 20, 24, 32, 48)) { presetLen ->
                                            FilterChip(
                                                selected = opts.length == presetLen,
                                                onClick = { regen(opts.copy(length = presetLen)) },
                                                shape = CircleShape,
                                                colors = FilterChipDefaults.filterChipColors(
                                                    selectedContainerColor = cs.primaryContainer,
                                                    selectedLabelColor = cs.onPrimaryContainer,
                                                ),
                                                label = { Text("$presetLen", maxLines = 1, softWrap = false) },
                                                modifier = Modifier.heightIn(min = 48.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        item { SectionLabel("Characters".t) }
                        item {
                            ToggleRow(
                                title = "Uppercase (A–Z)".t,
                                checked = opts.uppercase,
                                index = 0,
                                count = 5,
                                enabled = !opts.uppercase || activeClassCount > 1,
                                onChange = { regen(opts.copy(uppercase = it)) },
                            )
                        }
                        item {
                            ToggleRow(
                                title = "Lowercase (a–z)".t,
                                checked = opts.lowercase,
                                index = 1,
                                count = 5,
                                enabled = !opts.lowercase || activeClassCount > 1,
                                onChange = { regen(opts.copy(lowercase = it)) },
                            )
                        }
                        item {
                            ToggleRow(
                                title = "Numbers (0–9)".t,
                                checked = opts.digits,
                                index = 2,
                                count = 5,
                                enabled = !opts.digits || activeClassCount > 1,
                                onChange = { regen(opts.copy(digits = it)) },
                            )
                        }
                        item {
                            ToggleRow(
                                title = "Symbols (!@#\$%)".t,
                                checked = opts.symbols,
                                index = 3,
                                count = 5,
                                enabled = !opts.symbols || activeClassCount > 1,
                                onChange = { regen(opts.copy(symbols = it)) },
                            )
                        }
                        item {
                            ToggleRow(
                                title = "Avoid ambiguous".t,
                                subtitle = "Exclude 0, O, o, 1, l, I, |".t,
                                checked = opts.avoidAmbiguous,
                                index = 4,
                                count = 5,
                                onChange = { regen(opts.copy(avoidAmbiguous = it)) },
                            )
                        }
                    }

                    GenMode.PASSPHRASE -> {
                        item {
                            Surface(
                                shape = RoundedCornerShape(rd(22.dp)),
                                color = cs.surfaceContainerHigh.glassy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text("Words".t, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                                        Surface(shape = CircleShape, color = cs.primaryContainer) {
                                            Text(
                                                "${opts.wordCount}",
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                color = cs.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                            )
                                        }
                                    }
                                    Slider(
                                        value = opts.wordCount.toFloat(),
                                        onValueChange = { regen(opts.copy(wordCount = it.roundToInt()), recordPrevious = false) },
                                        valueRange = 3f..8f,
                                        steps = 4,
                                    )
                                    Text("Separator".t, style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                                    ) {
                                        val seps = listOf("-" to "-", "." to ".", "_" to "_", " " to "Space".t)
                                        seps.forEachIndexed { idx, (sep, label) ->
                                            ToggleButton(
                                                checked = opts.separator == sep,
                                                onCheckedChange = { regen(opts.copy(separator = sep)) },
                                                shapes = when (idx) {
                                                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                                    seps.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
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

                        item { SectionLabel("Passphrase options".t) }
                        item {
                            ToggleRow(
                                title = "Capitalize words".t,
                                checked = opts.capitalizeWords,
                                index = 0,
                                count = 3,
                                onChange = { regen(opts.copy(capitalizeWords = it)) },
                            )
                        }
                        item {
                            ToggleRow(
                                title = "Include number".t,
                                checked = opts.addNumber,
                                index = 1,
                                count = 3,
                                onChange = { regen(opts.copy(addNumber = it)) },
                            )
                        }
                        item {
                            ToggleRow(
                                title = "Add symbol".t,
                                checked = opts.addSymbol,
                                index = 2,
                                count = 3,
                                onChange = { regen(opts.copy(addSymbol = it)) },
                            )
                        }
                    }

                    GenMode.PIN -> {
                        item {
                            Surface(
                                shape = RoundedCornerShape(rd(22.dp)),
                                color = cs.surfaceContainerHigh.glassy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text("Digits".t, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                                        Surface(shape = CircleShape, color = cs.primaryContainer) {
                                            Text(
                                                "${opts.pinLength}",
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                color = cs.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                            )
                                        }
                                    }
                                    Slider(
                                        value = opts.pinLength.toFloat(),
                                        onValueChange = { regen(opts.copy(pinLength = it.roundToInt()), recordPrevious = false) },
                                        valueRange = 4f..12f,
                                        steps = 7,
                                    )
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        items(listOf(4, 6, 8, 10, 12)) { presetLen ->
                                            FilterChip(
                                                selected = opts.pinLength == presetLen,
                                                onClick = { regen(opts.copy(pinLength = presetLen)) },
                                                shape = CircleShape,
                                                colors = FilterChipDefaults.filterChipColors(
                                                    selectedContainerColor = cs.primaryContainer,
                                                    selectedLabelColor = cs.onPrimaryContainer,
                                                ),
                                                label = { Text("$presetLen", maxLines = 1, softWrap = false) },
                                                modifier = Modifier.heightIn(min = 48.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // In-memory recent generated passwords (cleared on exit)
                if (history.isNotEmpty()) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SectionLabel("Recent".t, Modifier.weight(1f))
                            TextButton(
                                onClick = { history.clear() },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("generator_clear_recent_button"),
                            ) {
                                MIcon(Sym.DeleteSweep, null, Modifier.size(18.dp), tint = cs.error)
                                Spacer(Modifier.width(6.dp))
                                Text("Clear all".t, color = cs.error, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                    itemsIndexed(history) { idx, old ->
                        Surface(
                            shape = segmentShape(idx, history.size),
                            color = cs.surfaceContainerLow.glassy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 2.dp)
                                .clip(segmentShape(idx, history.size))
                                .clickable { generated = old },
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    old,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = { copySecret(ctx, "Password".t, old, sensitive = true) },
                                    modifier = Modifier.size(48.dp).testTag("generator_copy_recent_$idx"),
                                ) {
                                    MIcon(Sym.ContentCopy, "Copy".t, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
                                }
                                IconButton(
                                    onClick = { if (idx in history.indices) history.removeAt(idx) },
                                    modifier = Modifier.size(48.dp).testTag("generator_delete_recent_$idx"),
                                ) {
                                    MIcon(Sym.Delete, "Delete".t, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }

            // Sticky bottom pill action bar
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(cs.surface)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Button(
                    onClick = { onUse(generated) },
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("generator_use_button"),
                ) {
                    MIcon(
                        if (primaryActionLabel == "Copy password".t) Sym.ContentCopy else Sym.Check,
                        null,
                        Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    FitText(primaryActionLabel)
                }
            }
        }
    }
}

/**
 * Full-screen Ark-styled Add / Edit password screen with live strength indicator,
 * fixed visibility & password generator icons, and direct link to the full-screen generator.
 */
@Composable
fun LoginEditorScreen(
    login: Vault.Login?,
    onBack: () -> Unit,
    onOpenSite: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    var site by remember { mutableStateOf(login?.origin ?: "https://") }
    var user by remember { mutableStateOf(login?.username ?: "") }
    var pass by remember { mutableStateOf(login?.password ?: "") }
    var show by remember { mutableStateOf(login == null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var showGenerator by remember { mutableStateOf(false) }

    val origin = runCatching {
        val u = android.net.Uri.parse(if ("://" in site) site.trim() else "https://${site.trim()}")
        if (u.host.isNullOrBlank()) null else "${u.scheme}://${u.authority}"
    }.getOrNull()

    Box(Modifier.fillMaxSize()) {
        FullScreen(
            title = if (login == null) "Add password".t else login.host,
            onBack = onBack,
            handleBack = !showGenerator,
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
                    // Ark hero header card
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
                                if (login != null) {
                                    Favicon(Net.faviconFor(login.host), login.host, 46.dp)
                                } else {
                                    Box(
                                        Modifier
                                            .size(46.dp)
                                            .clip(MaterialShapes.Cookie6Sided.toShape())
                                            .background(cs.primaryContainer),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        MIcon(Sym.Lock, null, tint = cs.onPrimaryContainer)
                                    }
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        if (login == null) "Save a new login".t else login.host,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        if (login == null) "Stored encrypted on this device".t
                                        else login.username.ifBlank { "(no username)".t },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }

                    // Grouped fields card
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
                                if (login == null) {
                                    OutlinedTextField(
                                        value = site,
                                        onValueChange = { site = it },
                                        label = { Text("Website".t) },
                                        placeholder = { Text("https://example.com") },
                                        leadingIcon = { MIcon(Sym.Public, null) },
                                        singleLine = true,
                                        shape = RoundedCornerShape(rd(18.dp)),
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                                        modifier = Modifier.fillMaxWidth().testTag("login_editor_site_input"),
                                    )
                                }

                                OutlinedTextField(
                                    value = user,
                                    onValueChange = { user = it },
                                    label = { Text("Username".t) },
                                    leadingIcon = { MIcon(Sym.Person, null) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(rd(18.dp)),
                                    trailingIcon = if (user.isNotEmpty()) {
                                        {
                                            IconButton(onClick = { copySecret(ctx, "Username".t, user, false) }) {
                                                MIcon(Sym.ContentCopy, "Copy username".t)
                                            }
                                        }
                                    } else null,
                                    modifier = Modifier.fillMaxWidth().testTag("login_editor_user_input"),
                                )

                                OutlinedTextField(
                                    value = pass,
                                    onValueChange = { pass = it },
                                    label = { Text("Password".t) },
                                    leadingIcon = { MIcon(Sym.Lock, null) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(rd(18.dp)),
                                    visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                    trailingIcon = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            IconButton(
                                                onClick = { show = !show },
                                                modifier = Modifier.testTag("login_editor_toggle_visibility"),
                                            ) {
                                                MIcon(
                                                    if (show) Sym.VisibilityHidden else Sym.Visibility,
                                                    if (show) "Hide".t else "Show".t,
                                                )
                                            }
                                            if (pass.isNotEmpty()) {
                                                IconButton(onClick = { copySecret(ctx, "Password".t, pass, true) }) {
                                                    MIcon(Sym.ContentCopy, "Copy password".t)
                                                }
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth().testTag("login_editor_password_input"),
                                )

                                // Dedicated Ark pill password generator row with proper Sym.Password icon
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    FilledTonalButton(
                                        onClick = { showGenerator = true },
                                        shape = CircleShape,
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("login_editor_open_generator"),
                                    ) {
                                        MIcon(Sym.Password, null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(8.dp))
                                        FitText("Generate password".t)
                                    }
                                    FilledTonalIconButton(
                                        onClick = {
                                            pass = PasswordHealth.generate()
                                            show = true
                                        },
                                        modifier = Modifier.size(48.dp).testTag("login_editor_quick_generate"),
                                    ) {
                                        MIcon(Sym.Refresh, "Quick generate".t)
                                    }
                                }

                                if (pass.isNotEmpty()) {
                                    Spacer(Modifier.height(2.dp))
                                    StrengthMeterCard(password = pass)
                                }
                            }
                        }
                    }

                    // Edit-mode actions: Open site & Delete
                    if (login != null) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedButton(
                                    onClick = onOpenSite,
                                    shape = CircleShape,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                ) {
                                    MIcon(Sym.OpenInNew, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    FitText("Open site".t)
                                }
                                OutlinedButton(
                                    onClick = { confirmDelete = true },
                                    shape = CircleShape,
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.error),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("login_editor_delete_button"),
                                ) {
                                    MIcon(Sym.Delete, null, Modifier.size(18.dp), tint = cs.error)
                                    Spacer(Modifier.width(6.dp))
                                    FitText("Delete".t)
                                }
                            }
                        }
                    }
                }

                // Bottom Save pill bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(cs.surface)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onBack,
                        shape = CircleShape,
                        modifier = Modifier.weight(0.9f).heightIn(min = 52.dp),
                    ) {
                        FitText("Cancel".t)
                    }
                    Button(
                        onClick = {
                            Vault.upsertLogin(
                                origin ?: return@Button,
                                user,
                                pass,
                                login?.formActionOrigin,
                                login?.httpRealm,
                                login?.guid,
                            )
                            onBack()
                        },
                        enabled = origin != null && pass.isNotEmpty(),
                        shape = CircleShape,
                        modifier = Modifier.weight(1.3f).heightIn(min = 52.dp).testTag("login_editor_save_button"),
                    ) {
                        MIcon(Sym.Check, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        FitText("Save".t)
                    }
                }
            }
        }

        if (showGenerator) {
            PasswordGeneratorScreen(
                primaryActionLabel = "Use password".t,
                onBack = { showGenerator = false },
                onUse = {
                    pass = it
                    show = true
                    showGenerator = false
                },
            )
        }
    }

    if (confirmDelete && login != null) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete this password?".t) },
        text = { Text("%s on %s".t(login.username.ifBlank { "(no username)".t }, login.host)) },
        confirmButton = {
            TextButton({ Vault.deleteLogin(login.guid); confirmDelete = false; onBack() }) {
                Text("Delete".t, color = cs.error)
            }
        },
        dismissButton = { TextButton({ confirmDelete = false }) { Text("Cancel".t) } },
        properties = arkDialogProperties(),
    )
}
