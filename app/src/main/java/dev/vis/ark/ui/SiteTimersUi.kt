@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonShapes
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.vis.ark.data.SiteTimers
import dev.vis.ark.t

/** Gentle full-screen overlay shown when a site reaches its daily focus timer limit. */
@Composable
fun SiteTimerOverlay(
    host: String,
    limitMinutes: Int,
    onSnooze: () -> Unit,
    onCloseTab: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxSize()
            .background(cs.surface.copy(alpha = 0.96f))
            .padding(24.dp)
            .testTag("site_timer_overlay"),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(rd(28.dp)),
            color = cs.surfaceContainerHigh.glassy,
            modifier = Modifier.fillMaxWidth().widthIn(max = 460.dp),
        ) {
            Column(
                Modifier.padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .size(60.dp)
                        .clip(MaterialShapes.Cookie6Sided.toShape())
                        .background(cs.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    MIcon(Sym.Schedule, null, Modifier.size(30.dp), tint = cs.onPrimaryContainer)
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    "Daily limit reached".t,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "You've spent %s on %s today.".t(SiteTimers.formatDuration(limitMinutes * 60), host),
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(22.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onSnooze,
                        shape = CircleShape,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("site_timer_snooze_button"),
                    ) {
                        FitText("+5 min".t)
                    }
                    Button(
                        onClick = onCloseTab,
                        shape = CircleShape,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("site_timer_close_button"),
                    ) {
                        FitText("Close tab".t)
                    }
                }
            }
        }
    }
}

/**
 * Ark-styled M3 Expressive focus timer control:
 * - Segmented glass header switch (`Daily limit`) with active limit pill
 * - Connected glass `ToggleButton` presets (`10m`, `30m`, `45m`, `60m`)
 * - Expandable `Custom` pill allowing minutes-only, hours-only, or combined hours + minutes
 */
@Composable
fun SiteTimerPickerRow(
    host: String,
    currentMinutes: Int,
    usedSeconds: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    showHeaderToggle: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    val focusManager = LocalFocusManager.current
    val isEnabled = currentMinutes > 0
    val isPreset = currentMinutes in SiteTimers.PRESET_MINUTES
    val isCustomActive = isEnabled && !isPreset

    var lastChosenMinutes by remember(host) {
        mutableIntStateOf(if (currentMinutes > 0) currentMinutes else 30)
    }
    var customExpanded by remember(host) { mutableStateOf(false) }

    val initialPair = remember(host) {
        SiteTimers.toHoursAndMinutes(if (currentMinutes > 0) currentMinutes else 30)
    }
    var hoursText by remember(host) { mutableStateOf(initialPair.first.toString()) }
    var minutesText by remember(host) { mutableStateOf(initialPair.second.toString()) }

    LaunchedEffect(currentMinutes) {
        if (currentMinutes > 0) {
            lastChosenMinutes = currentMinutes
            val (h, m) = SiteTimers.toHoursAndMinutes(currentMinutes)
            hoursText = h.toString()
            minutesText = m.toString()
        }
    }

    val parsedHours = (hoursText.toIntOrNull() ?: 0).coerceIn(0, 24)
    val parsedMinutes = if (parsedHours >= 24) 0 else (minutesText.toIntOrNull() ?: 0).coerceIn(0, 59)
    val customTotalMinutes = SiteTimers.fromHoursAndMinutes(parsedHours, parsedMinutes)

    Column(modifier = modifier.fillMaxWidth()) {
        if (showHeaderToggle) {
            val headerCount = if (isEnabled) 2 else 1
            val headerShape = segmentShape(0, headerCount)
            Surface(
                shape = headerShape,
                color = cs.surfaceContainerHighest.glassy,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = if (isEnabled) 2.dp else 0.dp)
                    .clip(headerShape)
                    .toggleable(
                        value = isEnabled,
                        role = Role.Switch,
                        onValueChange = { on ->
                            focusManager.clearFocus(force = true)
                            if (on) {
                                val target = lastChosenMinutes.coerceIn(1, SiteTimers.MAX_LIMIT_MINUTES)
                                val (h, m) = SiteTimers.toHoursAndMinutes(target)
                                hoursText = h.toString()
                                minutesText = m.toString()
                                onSelect(target)
                            } else {
                                customExpanded = false
                                onSelect(0)
                            }
                        },
                    )
                    .testTag("site_timer_toggle"),
            ) {
                Row(
                    Modifier
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("Daily limit".t, style = MaterialTheme.typography.titleMedium)
                            if (isEnabled) {
                                Surface(
                                    shape = CircleShape,
                                    color = cs.primaryContainer,
                                ) {
                                    Text(
                                        SiteTimers.formatDuration(currentMinutes * 60),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = cs.onPrimaryContainer,
                                        maxLines = 1,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                            }
                        }
                        val status = if (isEnabled) {
                            "%s used today · %s limit".t(
                                SiteTimers.formatDuration(usedSeconds),
                                SiteTimers.formatDuration(currentMinutes * 60),
                            )
                        } else {
                            "Set a daily focus limit for %s".t(host)
                        }
                        Text(
                            status,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    Switch(checked = isEnabled, onCheckedChange = null)
                }
            }
        }

        AnimatedVisibility(visible = !showHeaderToggle || isEnabled) {
            val controlsShape = if (showHeaderToggle) segmentShape(1, 2) else RoundedCornerShape(rd(22.dp))
            Surface(
                shape = controlsShape,
                color = if (showHeaderToggle) cs.surfaceContainerHighest.glassy else cs.surfaceContainerHigh.glassy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (isEnabled && usedSeconds > 0) {
                        val progress = (usedSeconds.toFloat() / (currentMinutes * 60f)).coerceIn(0f, 1f)
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape),
                            color = if (progress >= 1f) cs.error else cs.primary,
                            trackColor = cs.surfaceContainerLow,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                    ) {
                        SiteTimers.PRESET_MINUTES.forEachIndexed { index, mins ->
                            ToggleButton(
                                checked = currentMinutes == mins,
                                onCheckedChange = {
                                    focusManager.clearFocus(force = true)
                                    customExpanded = false
                                    onSelect(mins)
                                },
                                colors = arkGlassToggleButtonColors(),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                                shapes = when (index) {
                                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                    SiteTimers.PRESET_MINUTES.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("site_timer_chip_$mins"),
                            ) {
                                FitText("${mins}m", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }

                    ToggleButton(
                        checked = isCustomActive || customExpanded,
                        onCheckedChange = {
                            if (!customExpanded && currentMinutes > 0) {
                                val (h, m) = SiteTimers.toHoursAndMinutes(currentMinutes)
                                hoursText = h.toString()
                                minutesText = m.toString()
                            }
                            customExpanded = !customExpanded
                        },
                        colors = arkGlassToggleButtonColors(),
                        shapes = ToggleButtonShapes(
                            shape = CircleShape,
                            pressedShape = CircleShape,
                            checkedShape = CircleShape,
                        ),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("site_timer_custom_button"),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            MIcon(Sym.Schedule, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            val customLabel = if (isCustomActive) {
                                "%s · %s".t("Custom".t, SiteTimers.formatDuration(currentMinutes * 60))
                            } else {
                                "Custom".t
                            }
                            FitText(
                                customLabel,
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Spacer(Modifier.width(6.dp))
                            MIcon(
                                if (customExpanded) Sym.KeyboardArrowUp else Sym.KeyboardArrowDown,
                                null,
                                Modifier.size(18.dp),
                            )
                        }
                    }

                    AnimatedVisibility(visible = customExpanded) {
                        Surface(
                            shape = RoundedCornerShape(rd(20.dp)),
                            color = cs.surfaceContainerLow.glassy,
                            modifier = Modifier.fillMaxWidth().testTag("site_timer_custom_panel"),
                        ) {
                            Column(
                                Modifier.fillMaxWidth().padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                DurationUnitStepperRow(
                                    label = "Hours".t,
                                    textValue = hoursText,
                                    numericValue = parsedHours,
                                    maxValue = 24,
                                    enabled = true,
                                    minusTag = "site_timer_hours_minus",
                                    inputTag = "site_timer_hours_input",
                                    plusTag = "site_timer_hours_plus",
                                    onTextChange = { raw ->
                                        val digits = raw.filter(Char::isDigit).take(2)
                                        if (digits.isEmpty()) {
                                            hoursText = ""
                                        } else {
                                            val h = digits.toInt().coerceIn(0, 24)
                                            hoursText = h.toString()
                                            if (h >= 24) minutesText = "0"
                                        }
                                    },
                                    onStep = { delta ->
                                        focusManager.clearFocus(force = true)
                                        val next = (parsedHours + delta).coerceIn(0, 24)
                                        hoursText = next.toString()
                                        if (next >= 24) minutesText = "0"
                                    },
                                )

                                DurationUnitStepperRow(
                                    label = "Minutes".t,
                                    textValue = minutesText,
                                    numericValue = parsedMinutes,
                                    maxValue = 59,
                                    enabled = parsedHours < 24,
                                    minusTag = "site_timer_minutes_minus",
                                    inputTag = "site_timer_minutes_input",
                                    plusTag = "site_timer_minutes_plus",
                                    onTextChange = { raw ->
                                        val digits = raw.filter(Char::isDigit).take(2)
                                        if (digits.isEmpty()) {
                                            minutesText = ""
                                        } else {
                                            val m = digits.toInt().coerceIn(0, 59)
                                            minutesText = m.toString()
                                        }
                                    },
                                    onStep = { delta ->
                                        focusManager.clearFocus(force = true)
                                        val next = if (delta > 0) {
                                            ((parsedMinutes / 5) + 1) * 5
                                        } else {
                                            if (parsedMinutes % 5 == 0) parsedMinutes - 5
                                            else (parsedMinutes / 5) * 5
                                        }.coerceIn(0, 59)
                                        minutesText = next.toString()
                                    },
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Box(Modifier.weight(1f)) {
                                        if (customTotalMinutes > 0) {
                                            Surface(
                                                shape = CircleShape,
                                                color = cs.secondaryContainer,
                                            ) {
                                                Text(
                                                    "Daily limit: %s".t(SiteTimers.formatDuration(customTotalMinutes * 60)),
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.Medium,
                                                    color = cs.onSecondaryContainer,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                                )
                                            }
                                        } else {
                                            Text(
                                                "Enter hours or minutes".t,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = cs.error,
                                                maxLines = 2,
                                            )
                                        }
                                    }
                                    Button(
                                        onClick = {
                                            if (customTotalMinutes > 0) {
                                                focusManager.clearFocus(force = true)
                                                customExpanded = false
                                                onSelect(customTotalMinutes)
                                            }
                                        },
                                        enabled = customTotalMinutes > 0,
                                        shape = CircleShape,
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("site_timer_custom_apply"),
                                    ) {
                                        FitText("Apply".t)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DurationUnitStepperRow(
    label: String,
    textValue: String,
    numericValue: Int,
    maxValue: Int,
    enabled: Boolean,
    minusTag: String,
    inputTag: String,
    plusTag: String,
    onTextChange: (String) -> Unit,
    onStep: (Int) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val focusManager = LocalFocusManager.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        FitText(
            label,
            style = MaterialTheme.typography.titleSmall.copy(
                color = if (enabled) cs.onSurface else cs.onSurface.copy(alpha = 0.38f),
            ),
            modifier = Modifier.weight(1f),
        )
        Surface(
            shape = CircleShape,
            color = cs.surfaceContainerHigh.glassy,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { onStep(-1) },
                    enabled = enabled && numericValue > 0,
                    modifier = Modifier.testTag(minusTag),
                ) {
                    MIcon(Sym.Remove, label, Modifier.size(18.dp))
                }
                BasicTextField(
                    value = textValue,
                    onValueChange = onTextChange,
                    enabled = enabled,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                    cursorBrush = SolidColor(cs.primary),
                    textStyle = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        color = if (enabled) cs.onSurface else cs.onSurface.copy(alpha = 0.38f),
                    ),
                    decorationBox = { inner ->
                        Box(
                            Modifier.widthIn(min = 38.dp, max = 46.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (textValue.isEmpty()) {
                                Text(
                                    "0",
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center,
                                        color = cs.onSurfaceVariant.copy(alpha = 0.55f),
                                    ),
                                )
                            }
                            inner()
                        }
                    },
                    modifier = Modifier.testTag(inputTag),
                )
                IconButton(
                    onClick = { onStep(1) },
                    enabled = enabled && numericValue < maxValue,
                    modifier = Modifier.testTag(plusTag),
                ) {
                    MIcon(Sym.Add, label, Modifier.size(18.dp))
                }
            }
        }
    }
}

private fun normalizeManualSiteInput(raw: String): String {
    val stripped = raw.trim()
        .substringAfter("://", raw.trim())
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
    return SiteTimers.normalizeHost(stripped)
}

/** Full-screen Ark Settings manager for per-site Focus timers (add, edit preset/custom, remove). */
@Composable
fun FocusTimersManagerDialog(onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val focusManager = LocalFocusManager.current
    @Suppress("UNUSED_VARIABLE")
    val timerVer = SiteTimers.version.intValue
    val limits = SiteTimers.allLimits()

    var siteInput by remember { mutableStateOf("") }
    var expandedHost by remember { mutableStateOf<String?>(null) }
    val normalizedNew = normalizeManualSiteInput(siteInput)

    PageDialog(
        onDismissRequest = onDismiss,
        icon = { MIcon(Sym.Schedule, null, tint = cs.primary) },
        title = { Text("Focus timer".t) },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(rd(24.dp)),
                    color = cs.surfaceContainerHighest.glassy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = siteInput,
                            onValueChange = { siteInput = it },
                            label = { Text("Website".t) },
                            placeholder = { Text("example.com") },
                            singleLine = true,
                            shape = CircleShape,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    if (normalizedNew.contains('.')) {
                                        if (SiteTimers.limitMinutes(normalizedNew) == 0) {
                                            SiteTimers.setLimit(normalizedNew, 30)
                                        }
                                        expandedHost = normalizedNew
                                        siteInput = ""
                                        focusManager.clearFocus(force = true)
                                    }
                                },
                            ),
                            modifier = Modifier.weight(1f).testTag("focus_timer_add_host_input"),
                        )
                        Button(
                            onClick = {
                                if (normalizedNew.isNotBlank()) {
                                    if (SiteTimers.limitMinutes(normalizedNew) == 0) {
                                        SiteTimers.setLimit(normalizedNew, 30)
                                    }
                                    expandedHost = normalizedNew
                                    siteInput = ""
                                    focusManager.clearFocus(force = true)
                                }
                            },
                            enabled = normalizedNew.contains('.'),
                            shape = CircleShape,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("focus_timer_add_host_button"),
                        ) {
                            FitText("Add".t)
                        }
                    }
                }

                if (limits.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(rd(24.dp)),
                        color = cs.surfaceContainerHighest.glassy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "No daily site limits set. Open a website, tap the shield or page menu, and choose Focus timer to set one.".t,
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(20.dp),
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        limits.forEachIndexed { index, (host, mins) ->
                            val used = SiteTimers.formatDuration(SiteTimers.usedSeconds(host))
                            val limitStr = SiteTimers.formatDuration(mins * 60)
                            val isExpanded = expandedHost == host
                            Surface(
                                shape = segmentShape(index, limits.size),
                                color = cs.surfaceContainerHighest.glassy,
                                onClick = {
                                    focusManager.clearFocus(force = true)
                                    expandedHost = if (isExpanded) null else host
                                },
                                modifier = Modifier.fillMaxWidth().testTag("focus_timer_site_$index"),
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    Row(
                                        Modifier.padding(start = 18.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                host,
                                                style = MaterialTheme.typography.titleMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                "%s used today · %s limit".t(used, limitStr),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = cs.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        MIcon(
                                            if (isExpanded) Sym.KeyboardArrowUp else Sym.KeyboardArrowDown,
                                            null,
                                            Modifier.size(20.dp),
                                            tint = cs.onSurfaceVariant,
                                        )
                                        IconButton(
                                            onClick = {
                                                if (expandedHost == host) expandedHost = null
                                                SiteTimers.setLimit(host, 0)
                                            },
                                            modifier = Modifier.testTag("focus_timer_delete_$index"),
                                        ) {
                                            MIcon(Sym.Delete, "Remove %s".t(host), tint = cs.onSurfaceVariant)
                                        }
                                    }
                                    AnimatedVisibility(visible = isExpanded) {
                                        Box(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 14.dp)) {
                                            SiteTimerPickerRow(
                                                host = host,
                                                currentMinutes = mins,
                                                usedSeconds = SiteTimers.usedSeconds(host),
                                                showHeaderToggle = false,
                                                onSelect = { newMins ->
                                                    SiteTimers.setLimit(host, newMins)
                                                    if (newMins == 0) expandedHost = null
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                shape = CircleShape,
                modifier = Modifier.heightIn(min = 48.dp).testTag("focus_timers_done_button"),
            ) {
                FitText("Done".t)
            }
        },
    )
}
