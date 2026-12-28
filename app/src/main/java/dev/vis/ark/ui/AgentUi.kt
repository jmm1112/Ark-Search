@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import kotlin.math.roundToInt
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.focus.onFocusChanged
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import dev.vis.ark.browser.AgentPolicy
import dev.vis.ark.browser.AgentRunner
import dev.vis.ark.browser.Browser
import dev.vis.ark.data.Prefs
import dev.vis.ark.t

/**
 * Pure helper computing `Settings › AI` item count based on progressive-disclosure policy toggles.
 */
internal fun aiSectionRowCount(
    showAiMaster: Boolean,
    aiEnabled: Boolean,
    showBrowseDepth: Boolean,
    agentEnabled: Boolean,
): Int = when {
    !showAiMaster -> 1
    !aiEnabled -> 2
    else -> 7 + (if (showBrowseDepth) 1 else 0) + (if (agentEnabled) 4 else 0)
}

/**
 * Pure target mode for [VoiceSearchOverlay] when deciding between normal Search vs Page Agent.
 */
internal enum class VoiceTarget { SEARCH, AGENT_NORMAL, AGENT_AUTO }

internal fun resolveInitialVoiceTarget(
    allowAgent: Boolean,
    isPrivate: Boolean,
    preferAgent: Boolean,
    defaultMode: AgentPolicy.AgentMode,
): VoiceTarget {
    if (!allowAgent || isPrivate || !preferAgent) return VoiceTarget.SEARCH
    return if (defaultMode == AgentPolicy.AgentMode.Auto) VoiceTarget.AGENT_AUTO else VoiceTarget.AGENT_NORMAL
}

internal fun shouldDismissAgentDock(distanceDp: Float, velocityDp: Float): Boolean =
    velocityDp > -600f && (distanceDp >= 64f || (distanceDp >= 24f && velocityDp >= 900f))

private class DockGestures(val card: Modifier, val header: Modifier, val pull: () -> Float)

/** The header is a direct drag handle. Scrollable answers consume their own gestures first. */
@Composable
private fun rememberDockGestures(runId: Long): DockGestures {
    val density = LocalDensity.current.density
    val motion = MaterialTheme.motionScheme
    val label = when (AgentRunner.state) {
        AgentRunner.State.Completed, AgentRunner.State.Cancelled, AgentRunner.State.Failed -> "Dismiss".t
        else -> "Stop".t
    }
    var pull by remember(runId) { mutableFloatStateOf(0f) }
    fun close() {
        if (AgentRunner.runId == runId) AgentRunner.cancelAll(silent = true)
    }
    val connection = remember(runId, density, motion) {
        object : NestedScrollConnection {
            private var scrolled = false
            private var revision = 0

            fun drag(delta: Float) {
                revision++
                pull = (pull + delta).coerceAtLeast(0f)
            }

            suspend fun release(velocity: Float) {
                if (pull <= 0f) return
                if (shouldDismissAgentDock(pull / density, velocity / density)) {
                    close()
                    return
                }
                val released = revision
                animate(pull, 0f, animationSpec = motion.fastSpatialSpec()) { value, _ ->
                    // A short pull can still be springing back when a new swipe begins.
                    if (revision == released) pull = value.coerceAtLeast(0f)
                }
            }

            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y >= 0f || pull == 0f) return Offset.Zero
                val delta = maxOf(-pull, available.y)
                drag(delta)
                return Offset(0f, delta)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                if (consumed.y != 0f) scrolled = true
                if (scrolled || available.y <= 0f) return Offset.Zero
                drag(available.y)
                return Offset(0f, available.y)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                scrolled = false
                if (pull <= 0f) return Velocity.Zero
                release(available.y)
                return available
            }
        }
    }
    val card = Modifier.offset { IntOffset(0, pull.roundToInt()) }
        .nestedScroll(connection)
        .semantics { dismiss(label) { close(); true } }
    val header = Modifier.draggable(
        rememberDraggableState { connection.drag(it) },
        Orientation.Vertical,
        onDragStopped = { connection.release(it) },
    )
    return DockGestures(card, header, pull = { pull })
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun AgentFloatingDock(
    onVoiceRedirect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val st = AgentRunner.state
    if (st == AgentRunner.State.Idle) return

    var showSteps by remember(AgentRunner.runId) { mutableStateOf(false) }
    val isAuto = AgentRunner.mode == AgentPolicy.AgentMode.Auto
    val gestures = rememberDockGestures(AgentRunner.runId)

    val glass = LocalGlass.current != null
    val cardShape = RoundedCornerShape(rd(26.dp))
    val cardColor = cs.surfaceContainerHigh
    val dockScroll = rememberScrollState()
    val dockScope = rememberCoroutineScope()
    val imeOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val isPrivateRun = AgentRunner.isPrivateRun

    Surface(
        shape = cardShape,
        color = if (glass) Color.Transparent else cardColor,
        contentColor = cs.onSurface,
        tonalElevation = if (glass) 0.dp else 6.dp,
        shadowElevation = if (glass) 0.dp else 10.dp,
        border = BorderStroke(
            width = 1.dp,
            color = if (isAuto) cs.primary.copy(alpha = 0.55f) else cs.outlineVariant.copy(alpha = if (glass) 0.45f else 0.65f),
        ),
        modifier = modifier
            .widthIn(max = 520.dp)
            .fillMaxWidth()
            .then(gestures.card)
            .then(
                if (glass) {
                    Modifier.glass(
                        color = cardColor,
                        shape = cardShape,
                        fade = if (Prefs.glassFade) ({ GLASS_FADE_DP }) else null,
                        frame = gestures.pull,
                        clipFade = true,
                    )
                } else {
                    Modifier
                },
            )
            .testTag("agent_floating_dock"),
    ) {
        CompositionLocalProvider(LocalInGlass provides glass) {
        Column(
            Modifier.heightIn(max = if (imeOpen) 290.dp else 500.dp)
                .verticalScroll(dockScroll)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Box(
                Modifier.align(Alignment.CenterHorizontally).size(32.dp, 4.dp)
                    .background(cs.onSurfaceVariant.copy(alpha = 0.4f), CircleShape),
            )
            Spacer(Modifier.height(8.dp))
            // Give progress the whole card width. Long site names yield space before the counters.
            Row(
                Modifier.fillMaxWidth().then(gestures.header).clickable { showSteps = !showSteps },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (isAuto) cs.primaryContainer else cs.surfaceContainerHighest.glassy,
                    ) {
                        Text(
                            if (isAuto) "Autopilot".t else "Guided".t,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = if (isAuto) cs.onPrimaryContainer else cs.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                    if (isPrivateRun) {
                        Surface(
                            shape = CircleShape,
                            color = cs.tertiaryContainer,
                        ) {
                            Text(
                                "Incognito".t,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = cs.onTertiaryContainer,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                    if (AgentRunner.stepNumber > 0) {
                        Text(
                            "Steps (%s)".t(AgentRunner.stepNumber),
                            modifier = Modifier.testTag("agent_step_count"),
                            maxLines = 1, softWrap = false,
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    val planTotal = AgentRunner.taskPlan.size
                    if (planTotal > 0) {
                        val planDone = AgentRunner.taskPlan.count { it.status == AgentPolicy.TaskStepStatus.DONE }
                        Text(
                            "· %s/%s".t(planDone, planTotal),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                            color = cs.primary,
                            maxLines = 1, softWrap = false,
                            modifier = Modifier.testTag("agent_checklist_progress"),
                        )
                    }
                }
                if (AgentRunner.activeTabLabel.isNotBlank()) {
                    Text(
                        AgentRunner.activeTabLabel,
                        modifier = Modifier.weight(1f).padding(start = 10.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { showSteps = !showSteps }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(MaterialShapes.Cookie9Sided.toShape())
                        .background(if (isAuto) cs.primary else cs.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    if (st == AgentRunner.State.Running) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.2.dp,
                            color = if (isAuto) cs.onPrimary else cs.onPrimaryContainer,
                        )
                    } else {
                        MIcon(
                            Sym.Bolt,
                            null,
                            Modifier.size(18.dp),
                            tint = if (isAuto) cs.onPrimary else cs.onPrimaryContainer,
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    modifier = Modifier.weight(1f),
                    text = when (st) {
                        AgentRunner.State.Completed -> "Task complete".t
                        AgentRunner.State.Failed -> "Task stopped".t
                        AgentRunner.State.PausedForUser -> "Paused".t
                        else -> AgentRunner.currentStatus.ifBlank { AgentRunner.goal }
                    },
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = cs.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (st == AgentRunner.State.Running) {
                    IconButton(onClick = onVoiceRedirect, modifier = Modifier.size(48.dp).testTag("agent_mic_redirect")) {
                        MIcon(Sym.Mic, "Speak".t, Modifier.size(20.dp), tint = cs.primary)
                    }
                    IconButton(onClick = { AgentRunner.pause() }, modifier = Modifier.size(48.dp).testTag("agent_pause_button")) {
                        MIcon(Sym.Pause, "Pause".t, Modifier.size(20.dp), tint = cs.onSurface)
                    }
                }
            }

            if (st == AgentRunner.State.Running) {
                Spacer(Modifier.height(6.dp))
                LinearWavyProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(6.dp),
                    color = cs.primary,
                )
            }

            // Waiting for explicit user approval (Normal actions, Payment/Order wall, Destructive/APK wall)
            AgentRunner.pendingConfirm?.takeIf { st == AgentRunner.State.WaitingConfirm }?.let { confirm ->
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(rd(18.dp)),
                    color = cs.surfaceContainer.glassy,
                    border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.45f)),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(
                            confirm.title,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = cs.onSurface,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            confirm.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        ) {
                            OutlinedButton(
                                onClick = { AgentRunner.denyPending() },
                                modifier = Modifier.testTag("agent_confirm_deny"),
                            ) {
                                Text("Deny".t)
                            }
                            Button(
                                onClick = { AgentRunner.approvePending() },
                                modifier = Modifier.testTag("agent_confirm_approve"),
                            ) {
                                Text("Approve".t)
                            }
                        }
                    }
                }
            }

            // Paused for login, OTP, CAPTCHA, external UPI payment app, or user pause
            if (st == AgentRunner.State.PausedForUser) {
                var reply by remember(AgentRunner.runId, AgentRunner.stepNumber) { mutableStateOf("") }
                Spacer(Modifier.height(10.dp))
                val hi = updateHighlightColors(cs)
                Surface(
                    shape = RoundedCornerShape(rd(18.dp)),
                    color = hi.cardBg.glassy,
                    contentColor = hi.cardFg,
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(
                            AgentRunner.pauseReason ?: "Paused".t,
                            style = MaterialTheme.typography.bodySmall,
                            color = hi.cardFg,
                        )
                        if (AgentRunner.providerIssue) {
                            TextButton(
                                onClick = { AgentRunner.onOpenScreen?.invoke("ai") },
                                colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = hi.cardFg),
                                modifier = Modifier.testTag("agent_ai_settings"),
                            ) { Text("AI settings".t) }
                        }
                        if (AgentRunner.awaitingAnswer) {
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = reply,
                                onValueChange = { reply = it.take(500) },
                                label = { Text("Reply to AI".t) },
                                supportingText = { Text("Never share passwords, codes or payment details.".t) },
                                maxLines = 3,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onFocusChanged { fs ->
                                        if (fs.isFocused) dockScope.launch { delay(180); dockScroll.animateScrollTo(dockScroll.maxValue) }
                                    }
                                    .testTag("agent_clarification"),
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        ) {
                            TextButton(
                                onClick = { AgentRunner.cancelAll(silent = true) },
                                colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = hi.cardFg),
                                modifier = Modifier.testTag("agent_take_over"),
                            ) {
                                Text("Take over".t)
                            }
                            val extUri = AgentRunner.pendingConfirm?.takeIf { it.isExternalScheme }?.externalUri
                            if (extUri != null) {
                                Button(
                                    onClick = {
                                        AgentRunner.approvePending()
                                        AgentRunner.cancelAll(silent = true)
                                    },
                                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = hi.badgeBg, contentColor = hi.badgeFg),
                                    modifier = Modifier.testTag("agent_open_external_app"),
                                ) {
                                    Text("Open app".t)
                                }
                            } else if (AgentRunner.awaitingAnswer && reply.isNotBlank()) {
                                Button(
                                    onClick = { AgentRunner.answerQuestion(reply) },
                                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = hi.badgeBg, contentColor = hi.badgeFg),
                                    modifier = Modifier.testTag("agent_answer_question"),
                                ) {
                                    Text("Send".t)
                                }
                            } else {
                                Button(
                                    onClick = { AgentRunner.resume() },
                                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = hi.badgeBg, contentColor = hi.badgeFg),
                                    modifier = Modifier.testTag("agent_resume_button"),
                                ) {
                                    Text("Resume".t)
                                }
                            }
                        }
                    }
                }
            }

            // Completed / Failed footer
            if (st == AgentRunner.State.Completed || st == AgentRunner.State.Failed || st == AgentRunner.State.Cancelled) {
                val ctx = LocalContext.current
                var followUpText by remember(AgentRunner.runId) { mutableStateOf("") }
                Spacer(Modifier.height(8.dp))
                val msg = when (st) {
                    AgentRunner.State.Completed -> AgentRunner.finalAnswer
                    AgentRunner.State.Failed -> AgentRunner.error
                    else -> null
                }
                if (!msg.isNullOrBlank()) {
                    Text(
                        msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (st == AgentRunner.State.Failed) cs.error else cs.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 210.dp)
                            .verticalScroll(rememberScrollState())
                            .testTag("agent_result_text")
                            .padding(vertical = 2.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                }
                if (AgentRunner.resultLinks.isNotEmpty()) {
                    androidx.compose.foundation.layout.FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(max = 148.dp)
                            .verticalScroll(rememberScrollState()).padding(bottom = 8.dp),
                    ) {
                        AgentRunner.resultLinks.forEach { link ->
                            val isCopy = link.kind == "copy"
                            Surface(
                                onClick = {
                                    if (isCopy) {
                                        val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                        cm?.setPrimaryClip(android.content.ClipData.newPlainText("Ark AI", link.copyText))
                                        Browser.host?.snack("Copied".t)
                                    } else if (link.url.isNotBlank()) {
                                        Browser.open(link.url, inNewTab = true, private = false)
                                    }
                                },
                                shape = CircleShape,
                                color = cs.surfaceContainerHighest.glassy,
                                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.7f)),
                            ) {
                                Row(
                                    Modifier.heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    MIcon(
                                        if (isCopy) Sym.ContentCopy else Sym.OpenInNew,
                                        null,
                                        Modifier.size(14.dp),
                                        tint = cs.primary,
                                    )
                                    Text(
                                        if (isCopy) link.label.t else link.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = cs.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
                if (st == AgentRunner.State.Completed) {
                    val submitFollowUp: () -> Unit = {
                        val q = followUpText.trim()
                        if (q.isNotEmpty()) {
                            followUpText = ""
                            AgentRunner.continueGoal(q)
                        }
                    }
                    OutlinedTextField(
                        value = followUpText,
                        onValueChange = { followUpText = it },
                        placeholder = { Text("Ask follow-up…".t, style = MaterialTheme.typography.bodySmall) },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall,
                        shape = RoundedCornerShape(rd(18.dp)),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { submitFollowUp() }),
                        trailingIcon = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (followUpText.isBlank()) {
                                    IconButton(
                                        onClick = onVoiceRedirect,
                                        modifier = Modifier.size(34.dp).testTag("agent_followup_mic"),
                                    ) {
                                        MIcon(Sym.Mic, "Speak".t, Modifier.size(18.dp), tint = cs.primary)
                                    }
                                } else {
                                    IconButton(
                                        onClick = submitFollowUp,
                                        modifier = Modifier.size(34.dp).testTag("agent_followup_send"),
                                    ) {
                                        MIcon(Sym.ArrowForward, "Send".t, Modifier.size(18.dp), tint = cs.primary)
                                    }
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp)
                            .onFocusChanged { fs ->
                                if (fs.isFocused) dockScope.launch { delay(180); dockScroll.animateScrollTo(dockScroll.maxValue) }
                            }
                            .testTag("agent_followup_input"),
                    )
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    if (AgentRunner.logs.isNotEmpty() || AgentRunner.taskPlan.isNotEmpty()) {
                        TextButton(onClick = { showSteps = !showSteps }) {
                            Text(if (showSteps) "Hide steps".t else "Steps (%s)".t(AgentRunner.logs.size))
                        }
                    }
                    FilledTonalButton(
                        onClick = { AgentRunner.cancelAll(silent = true) },
                        modifier = Modifier.testTag("agent_done_dismiss"),
                    ) {
                        Text(if (st == AgentRunner.State.Completed) "Done".t else "Dismiss".t)
                    }
                }
            }

            // Expandable recent steps & quick mode switch (Normal <-> Auto)
            AnimatedVisibility(
                visible = showSteps,
                enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
            ) {
                Column(Modifier.padding(top = 10.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Agent mode".t, style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(AgentPolicy.AgentMode.Normal to "Guided".t, AgentPolicy.AgentMode.Auto to "Autopilot".t).forEach { (m, label) ->
                                val selected = AgentRunner.mode == m
                                Surface(
                                    onClick = { AgentRunner.switchMode(m) },
                                    shape = CircleShape,
                                    color = if (selected) cs.primary else cs.surfaceContainerHighest.glassy,
                                    contentColor = if (selected) cs.onPrimary else cs.onSurface,
                                ) {
                                    Text(
                                        label,
                                        style = MaterialTheme.typography.labelMedium,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    )
                                }
                            }
                        }
                    }
                    if (AgentRunner.taskPlan.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Task checklist".t,
                            style = MaterialTheme.typography.labelLarge,
                            color = cs.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(4.dp))
                        Column(
                            Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            AgentRunner.taskPlan.forEach { item ->
                                val isDone = item.status == AgentPolicy.TaskStepStatus.DONE
                                val isActive = item.status == AgentPolicy.TaskStepStatus.IN_PROGRESS
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    when {
                                        isDone -> MIcon(Sym.Check, null, Modifier.size(14.dp), tint = cs.primary)
                                        isActive -> Box(Modifier.size(8.dp).clip(CircleShape).background(cs.primary))
                                        else -> Box(Modifier.size(8.dp).clip(CircleShape).background(cs.outlineVariant))
                                    }
                                    Text(
                                        item.title,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                        ),
                                        color = when {
                                            isActive -> cs.onSurface
                                            isDone -> cs.primary
                                            else -> cs.onSurfaceVariant
                                        },
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                    if (AgentRunner.logs.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 150.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            AgentRunner.logs.forEach { log ->
                                Text(
                                    "${log.step}. ${log.summary}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (log.ok) cs.onSurfaceVariant else cs.error,
                                )
                            }
                        }
                    }
                }
            }
        }
        }
    }
}

/**
 * Compact dialog for launching a typed or spoken agent instruction with explicit Normal / Auto mode selection.
 */
@Composable
fun AgentTaskDialog(
    initialMode: AgentPolicy.AgentMode,
    onDismiss: () -> Unit,
    onVoice: (AgentPolicy.AgentMode) -> Unit,
    onStart: (String, AgentPolicy.AgentMode) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var goalText by remember { mutableStateOf("") }
    var chosenMode by remember { mutableStateOf(initialMode) }

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = arkDialogProperties(),
        icon = { MIcon(Sym.Bolt, null, tint = cs.primary) },
        title = { Text("Browser agent".t) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = goalText,
                    onValueChange = { goalText = it },
                    placeholder = { Text("Describe what Ark should do…".t) },
                    singleLine = false,
                    maxLines = 3,
                    trailingIcon = {
                        IconButton(onClick = { onDismiss(); onVoice(chosenMode) }) {
                            MIcon(Sym.Mic, "Voice".t, tint = cs.primary)
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("agent_task_input"),
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(
                        AgentPolicy.AgentMode.Normal to "Guided".t,
                        AgentPolicy.AgentMode.Auto to "Autopilot".t,
                    ).forEach { (m, title) ->
                        val selected = chosenMode == m
                        Surface(
                            onClick = { chosenMode = m },
                            shape = CircleShape,
                            color = if (selected) cs.primaryContainer else cs.surfaceContainer,
                            border = BorderStroke(1.dp, if (selected) cs.primary else cs.outlineVariant),
                            modifier = Modifier.weight(1f),
                        ) {
                            Box(Modifier.padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                                Text(
                                    title,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (selected) cs.onPrimaryContainer else cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val clean = goalText.trim()
                    if (clean.isNotEmpty()) {
                        onDismiss()
                        onStart(clean, chosenMode)
                    }
                },
                enabled = goalText.trim().isNotEmpty(),
                colors = ButtonDefaults.buttonColors(),
                modifier = Modifier.testTag("agent_task_start"),
            ) {
                Text("Start".t)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel".t) }
        },
    )
}
