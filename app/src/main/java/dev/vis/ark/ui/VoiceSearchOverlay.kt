@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import dev.vis.ark.Lang
import dev.vis.ark.MainActivity
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Active voice search / agent request held by [ArkRoot]. */
data class VoiceSearchRequest(
    val private: Boolean = false,
    val newTab: Boolean = true,
    val onResult: (String) -> Unit,
    val allowAgent: Boolean = false,
    val initialAgentTarget: Boolean = false,
    val initialAgentMode: dev.vis.ark.browser.AgentPolicy.AgentMode = dev.vis.ark.browser.AgentRunner.defaultMode(),
    val onAgentResult: ((String, dev.vis.ark.browser.AgentPolicy.AgentMode) -> Unit)? = null,
    val openId: Long = System.nanoTime(),
)

/**
 * Normalizes Android [SpeechRecognizer.onRmsChanged] dB values (typically roughly -2 dB quiet room
 * to ~10 dB loud speech) into a clean `[0f, 1f]` visual energy factor.
 */
internal fun normalizeVoiceRms(rmsdB: Float): Float =
    ((rmsdB + 1.5f) / 11.5f).coerceIn(0f, 1f)

/**
 * Computes the vertical coordinate of a curved Arc-Search-style dome wave at [xFraction] (`0f..1f`).
 *
 * The dome peaks smoothly near [peakCenter] (curving gracefully downward toward both left and right
 * screen edges by [archDrop]), layered with a live voice-reactive multi-harmonic undulation.
 */
internal fun computeWaveY(
    xFraction: Float,
    baseY: Float,
    amplitude: Float,
    phase: Float,
    frequency: Float,
    secondaryPhase: Float,
    archDrop: Float = 0f,
    peakCenter: Float = 0.5f,
): Float {
    val dx = (xFraction - peakCenter) * 2f
    val domeOffset = archDrop * dx * dx
    val angle1 = xFraction * frequency * 2f * PI.toFloat() + phase
    val angle2 = xFraction * (frequency * 1.75f) * 2f * PI.toFloat() - secondaryPhase
    return baseY + domeOffset + amplitude * (0.68f * sin(angle1) + 0.32f * cos(angle2))
}

/**
 * Clamps a normalized gaze direction `([gazeX], [gazeY])` inside an elliptical travel region
 * `([maxOffsetX], [maxOffsetY])` so animated eyes stay balanced inside the dome face.
 */
internal fun voiceEyeGazeOffset(
    gazeX: Float,
    gazeY: Float,
    maxOffsetX: Float,
    maxOffsetY: Float,
): Pair<Float, Float> {
    val mag = hypot(gazeX, gazeY)
    val nx = if (mag > 1f) gazeX / mag else gazeX
    val ny = if (mag > 1f) gazeY / mag else gazeY
    return (nx * maxOffsetX) to (ny * maxOffsetY)
}

private enum class VoicePhase {
    RequestingPermission,
    Listening,
    Finishing,
    Error,
    PermissionDenied,
}

/**
 * Builds the vertical translucent veil coating the live webpage behind [VoiceSearchOverlay],
 * tinted with the active theme's wave palette so the page stays clearly visible underneath
 * while feeling softly bathed in the wavy animation's glow (Arc Search style).
 */
internal fun voiceOverlayVeilColors(
    frontWaveColor: Color,
    midWaveColor: Color,
    frontWaveDeep: Color,
    dark: Boolean,
): List<Color> = if (dark) {
    listOf(
        lerp(Color.Black, frontWaveDeep, 0.34f).copy(alpha = 0.42f),
        lerp(Color.Black, frontWaveColor, 0.36f).copy(alpha = 0.48f),
        lerp(frontWaveDeep, midWaveColor, 0.32f).copy(alpha = 0.62f),
    )
} else {
    listOf(
        lerp(Color.Black, frontWaveDeep, 0.42f).copy(alpha = 0.20f),
        lerp(frontWaveDeep, frontWaveColor, 0.48f).copy(alpha = 0.28f),
        lerp(frontWaveColor, midWaveColor, 0.30f).copy(alpha = 0.40f),
    )
}

/**
 * Arc-Search-style Voice Search overlay featuring:
 * - Soft translucent backdrop keeping the dimmed browser gently visible above the dome.
 * - 3 overlapping curved-dome liquid wave layers rising smoothly from the bottom of the screen.
 * - Expressive Arc-Search pill eyes + subtle curved smile riding near the top of the front dome,
 *   glancing here and there and blinking naturally as you speak.
 * - `"Hi! How can I help?"` centered cleanly inside the dome below the eyes.
 * - Bottom Cancel (`×`) and Confirm/Done (`✓`) buttons side-by-side (with no duplicate top close button).
 */
@Composable
fun VoiceSearchOverlay(
    activity: MainActivity,
    request: VoiceSearchRequest,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val darkNeutralPrivate = request.private && isDarkNeutralPrivateTheme(Prefs.privateTheme)
    val dark = isAppDark() || darkNeutralPrivate
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val frontWaveColor = if (request.private) cs.tertiary else cs.primary
    val frontWaveDeep = lerp(frontWaveColor, Color.Black, if (dark) 0.24f else 0.16f)
    val midWaveColor = lerp(frontWaveColor, cs.secondary, 0.32f)
    val backWaveColor = lerp(frontWaveColor, Color.White, if (dark) 0.34f else 0.56f)
    val onWaveColor = if (request.private) cs.onTertiary else cs.onPrimary

    var hasAudioPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var phase by remember(request.openId) {
        mutableStateOf(if (hasAudioPerm) VoicePhase.Listening else VoicePhase.RequestingPermission)
    }
    var sessionNonce by remember(request.openId) { mutableIntStateOf(0) }
    var lastHeard by remember(request.openId) { mutableStateOf("") }
    var errorMessage by remember(request.openId) { mutableStateOf<String?>(null) }
    var targetRms by remember(request.openId) { mutableFloatStateOf(0f) }
    var smoothRms by remember(request.openId) { mutableFloatStateOf(0f) }
    var wavePhase by remember(request.openId) { mutableFloatStateOf(0f) }
    var recognizerRef by remember(request.openId) { mutableStateOf<SpeechRecognizer?>(null) }
    var submitted by remember(request.openId) { mutableStateOf(false) }
    var finishRequested by remember(request.openId) { mutableStateOf(false) }
    val canAgent = request.allowAgent && !request.private && request.onAgentResult != null
    var targetMode by remember(request.openId) {
        mutableStateOf(
            resolveInitialVoiceTarget(
                allowAgent = canAgent,
                isPrivate = request.private,
                preferAgent = request.initialAgentTarget,
                defaultMode = request.initialAgentMode,
            ),
        )
    }

    // Smooth curved-dome entrance rise from the bottom of the screen.
    val waveRise = remember(request.openId) { Animatable(0f) }
    LaunchedEffect(request.openId) {
        waveRise.animateTo(
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = 0.78f,
                stiffness = Spring.StiffnessLow,
            ),
        )
    }

    // Expressive eye state: looking here and there + natural blinks!
    val gazeX = remember(request.openId) { Animatable(0f) }
    val gazeY = remember(request.openId) { Animatable(-0.15f) }
    val eyeOpen = remember(request.openId) { Animatable(1f) }

    fun triggerBlink() {
        scope.launch {
            eyeOpen.animateTo(0.08f, tween(68, easing = FastOutSlowInEasing))
            eyeOpen.animateTo(1f, spring(dampingRatio = 0.58f, stiffness = Spring.StiffnessMedium))
        }
    }

    // Continuous playful "staring here and there" gaze choreography.
    LaunchedEffect(request.openId, phase) {
        val targets = listOf(
            -0.78f to -0.25f,
            0.80f to -0.18f,
            -0.25f to -0.62f,
            0.70f to 0.28f,
            -0.82f to 0.16f,
            0.08f to -0.45f,
            0.84f to -0.32f,
            -0.60f to 0.28f,
        )
        var step = 0
        while (true) {
            val isSpeaking = phase == VoicePhase.Listening && smoothRms > 0.22f
            val (tx, ty) = when {
                phase == VoicePhase.Error -> 0f to 0.35f
                isSpeaking -> {
                    val dart = if (step % 2 == 0) 0.34f else -0.34f
                    dart to -0.42f
                }
                else -> targets[step % targets.size]
            }
            val moveX = launch {
                gazeX.animateTo(tx, spring(dampingRatio = 0.66f, stiffness = Spring.StiffnessLow))
            }
            val moveY = launch {
                gazeY.animateTo(ty, spring(dampingRatio = 0.66f, stiffness = Spring.StiffnessLow))
            }
            moveX.join()
            moveY.join()
            step++
            delay(if (isSpeaking) 480L else (820L + (step * 270L) % 860L))
        }
    }

    // Natural periodic blinks (with occasional playful double-blink).
    LaunchedEffect(request.openId) {
        var blinkCount = 0
        while (true) {
            delay(2000L + (blinkCount * 730L) % 1800L)
            eyeOpen.animateTo(0.08f, tween(65, easing = FastOutSlowInEasing))
            eyeOpen.animateTo(1f, spring(dampingRatio = 0.60f, stiffness = Spring.StiffnessMedium))
            if (blinkCount % 3 == 1) {
                delay(130L)
                eyeOpen.animateTo(0.08f, tween(58, easing = FastOutSlowInEasing))
                eyeOpen.animateTo(1f, spring(dampingRatio = 0.60f, stiffness = Spring.StiffnessMedium))
            }
            blinkCount++
        }
    }

    fun submitQuery(raw: String) {
        val clean = raw.trim()
        if (clean.isEmpty() || submitted) return
        submitted = true
        finishRequested = false
        phase = VoicePhase.Finishing
        targetRms = 0f
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        scope.launch {
            delay(120)
            when (targetMode) {
                VoiceTarget.AGENT_NORMAL -> request.onAgentResult?.invoke(clean, dev.vis.ark.browser.AgentPolicy.AgentMode.Normal) ?: request.onResult(clean)
                VoiceTarget.AGENT_AUTO -> request.onAgentResult?.invoke(clean, dev.vis.ark.browser.AgentPolicy.AgentMode.Auto) ?: request.onResult(clean)
                VoiceTarget.SEARCH -> request.onResult(clean)
            }
            onDismiss()
        }
    }

    fun confirmSpeechDone() {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        if (lastHeard.isNotBlank()) {
            runCatching { recognizerRef?.stopListening() }
            submitQuery(lastHeard)
        } else if (phase == VoicePhase.Listening) {
            // Stop recording so Android finalizes and delivers onResults right away.
            finishRequested = true
            targetRms = 0f
            runCatching { recognizerRef?.stopListening() }
            scope.launch {
                delay(900)
                if (finishRequested && !submitted) {
                    finishRequested = false
                    if (lastHeard.isNotBlank()) submitQuery(lastHeard)
                    else {
                        phase = VoicePhase.Error
                        errorMessage = "Didn't catch that".t
                    }
                }
            }
        } else if (phase == VoicePhase.Error) {
            // Retry listening on tick tap if there was no prior speech.
            lastHeard = ""
            errorMessage = null
            phase = VoicePhase.Listening
            sessionNonce++
            triggerBlink()
        }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        activity.ownSheet(false)
        hasAudioPerm = granted
        if (granted) {
            errorMessage = null
            phase = VoicePhase.Listening
            sessionNonce++
        } else {
            phase = VoicePhase.PermissionDenied
        }
    }

    LaunchedEffect(request.openId) {
        dev.vis.ark.browser.Listen.stopBrief()
        if (!hasAudioPerm) {
            activity.ownSheet(true)
            permLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    // If the device has no headless SpeechRecognizer service, fall back transparently to the system voice dialog.
    LaunchedEffect(hasAudioPerm, request.openId) {
        if (!hasAudioPerm) return@LaunchedEffect
        val available = runCatching { SpeechRecognizer.isRecognitionAvailable(ctx) }.getOrDefault(false)
        if (!available) {
            onDismiss()
            activity.launchSystemVoiceFallback(request.onResult)
        }
    }

    // 60fps smooth RMS attack/decay & continuous fluid wave phase.
    LaunchedEffect(request.openId) {
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val dt = ((now - last) / 1e9f).coerceIn(0f, 1f / 24f)
            last = now
            val want = if (phase == VoicePhase.Listening) targetRms else 0f
            val rate = if (want > smoothRms) 14f else 6f
            smoothRms += (want - smoothRms) * (rate * dt).coerceIn(0f, 1f)
            val speed = 1.45f + smoothRms * 3.0f
            wavePhase = (wavePhase + speed * dt) % (2f * PI.toFloat() * 12f)
        }
    }

    // Headless Android SpeechRecognizer lifecycle.
    DisposableEffect(hasAudioPerm, sessionNonce, request.openId) {
        if (!hasAudioPerm || phase != VoicePhase.Listening) {
            onDispose { }
        } else {
            val available = runCatching { SpeechRecognizer.isRecognitionAvailable(ctx) }.getOrDefault(false)
            if (!available) {
                onDispose { }
            } else {
                val sr = runCatching { SpeechRecognizer.createSpeechRecognizer(ctx) }.getOrNull()
                if (sr == null) {
                    phase = VoicePhase.Error
                    errorMessage = "Voice input isn't available on this device".t
                    onDispose { }
                } else {
                    recognizerRef = sr
                    sr.setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {
                            errorMessage = null
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        }

                        override fun onBeginningOfSpeech() {
                            errorMessage = null
                        }

                        override fun onRmsChanged(rmsdB: Float) {
                            targetRms = normalizeVoiceRms(rmsdB)
                        }

                        override fun onBufferReceived(buffer: ByteArray?) = Unit

                        override fun onEndOfSpeech() {
                            targetRms = 0f
                        }

                        override fun onError(error: Int) {
                            if (submitted) return
                            targetRms = 0f
                            finishRequested = false
                            if (lastHeard.isNotBlank() && (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
                                submitQuery(lastHeard)
                                return
                            }
                            phase = VoicePhase.Error
                            errorMessage = when (error) {
                                SpeechRecognizer.ERROR_NO_MATCH,
                                SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                                -> "Didn't catch that".t
                                SpeechRecognizer.ERROR_NETWORK,
                                SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                                -> "Check your connection and try again".t
                                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is needed".t
                                else -> "Couldn't hear you right now".t
                            }
                        }

                        override fun onResults(results: Bundle?) {
                            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                            if (text.isNotEmpty()) {
                                lastHeard = text
                                submitQuery(text)
                            } else if (lastHeard.isNotBlank()) {
                                submitQuery(lastHeard)
                            } else {
                                finishRequested = false
                                phase = VoicePhase.Error
                                errorMessage = "Didn't catch that".t
                            }
                        }

                        override fun onPartialResults(partialResults: Bundle?) {
                            val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                            if (partial.isNotEmpty() && !submitted) {
                                lastHeard = partial
                                if (finishRequested) submitQuery(partial)
                            }
                        }

                        override fun onEvent(eventType: Int, params: Bundle?) = Unit
                    })

                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
                        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
                        if (Prefs.language.isNotBlank()) {
                            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Lang.locale.toLanguageTag())
                        }
                    }
                    runCatching { sr.startListening(intent) }.onFailure {
                        phase = VoicePhase.Error
                        errorMessage = "Voice input isn't available on this device".t
                    }
                    onDispose {
                        recognizerRef = null
                        runCatching { sr.cancel() }
                        runCatching { sr.destroy() }
                    }
                }
            }
        }
    }

    val noIndication = remember { MutableInteractionSource() }
    val veilBrush = remember(frontWaveColor, midWaveColor, frontWaveDeep, dark) {
        Brush.verticalGradient(
            colors = voiceOverlayVeilColors(
                frontWaveColor = frontWaveColor,
                midWaveColor = midWaveColor,
                frontWaveDeep = frontWaveDeep,
                dark = dark,
            ),
        )
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(veilBrush)
            .clickable(interactionSource = noIndication, indication = null) {
                if (phase == VoicePhase.Error) {
                    lastHeard = ""
                    errorMessage = null
                    phase = VoicePhase.Listening
                    sessionNonce++
                    triggerBlink()
                } else {
                    triggerBlink()
                }
            }
            .pointerInput(Unit) {
                detectDragGestures { change, _ -> change.consume() }
            }
            .testTag("voice_search_overlay"),
    ) {
        val fullHeight = maxHeight
        // Curved 3-layer dome occupies the lower ~47% of screen just like Arc Search!
        val waveHeight = (fullHeight * 0.47f).coerceIn(310.dp, 470.dp)

        // Subtle Private indicator badge at top-start ONLY in private mode (no top close button!).
        if (request.private) {
            Surface(
                shape = CircleShape,
                color = cs.tertiaryContainer.copy(alpha = if (dark) 0.86f else 0.94f),
                contentColor = cs.onTertiaryContainer,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 16.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AnimatedIncognitoEye(
                        closed = true,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = cs.onTertiaryContainer,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Private voice search".t, style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        // ---- Arc-Search-style 3-layer curved dome wave + expressive eyes + greeting + bottom actions
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(waveHeight)
                .align(Alignment.BottomCenter)
                .semantics {
                    contentDescription = "Voice search".t
                    role = Role.Button
                },
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("voice_three_layer_wave"),
            ) {
                val w = size.width
                val h = size.height
                val rise = waveRise.value.coerceIn(0f, 1.15f)
                val rms = smoothRms
                val p = wavePhase
                val activeEnergy = if (phase == VoicePhase.Listening) 1f else 0.35f

                val hiddenDrop = h * 0.92f
                val riseBack = (rise * 1.08f).coerceIn(0f, 1f)
                val riseMid = (rise * 1.03f).coerceIn(0f, 1f)
                val riseFront = rise.coerceIn(0f, 1f)

                // Graceful Arc-Search convex dome arch (high in the middle, curving cleanly down at edges).
                val archBase = h * 0.25f

                // Layer 1 (Back-most light translucent dome — peeking subtly on the left/right shoulders)
                val backPeak = 0.44f + 0.04f * sin(p * 0.55f)
                val backBaseY = h * (0.06f - 0.05f * rms) + hiddenDrop * (1f - riseBack)
                val backAmp = (7.dp.toPx() + 18.dp.toPx() * rms) * activeEnergy
                drawCurvedWaveLayer(
                    width = w,
                    height = h,
                    baseY = backBaseY,
                    amplitude = backAmp,
                    phase = p * 0.72f,
                    frequency = 0.75f,
                    secondaryPhase = p * 0.42f + 0.9f,
                    archDrop = archBase * 0.88f,
                    peakCenter = backPeak,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            backWaveColor.copy(alpha = if (dark) 0.58f else 0.72f),
                            midWaveColor.copy(alpha = if (dark) 0.34f else 0.44f),
                        ),
                        startY = (backBaseY - backAmp).coerceAtLeast(0f),
                        endY = h,
                    ),
                )

                // Layer 2 (Middle bright accent dome — sweeping over center-right like Arc Search)
                val midPeak = 0.56f + 0.04f * cos(p * 0.68f)
                val midBaseY = h * (0.08f - 0.05f * rms) + hiddenDrop * (1f - riseMid)
                val midAmp = (6.dp.toPx() + 16.dp.toPx() * rms) * activeEnergy
                drawCurvedWaveLayer(
                    width = w,
                    height = h,
                    baseY = midBaseY,
                    amplitude = midAmp,
                    phase = -p * 0.98f + 1.8f,
                    frequency = 0.92f,
                    secondaryPhase = p * 0.66f + 0.4f,
                    archDrop = archBase * 1.06f,
                    peakCenter = midPeak,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            midWaveColor.copy(alpha = if (dark) 0.78f else 0.84f),
                            frontWaveColor.copy(alpha = if (dark) 0.62f else 0.70f),
                        ),
                        startY = (midBaseY - midAmp).coerceAtLeast(0f),
                        endY = h,
                    ),
                )

                // Layer 3 (Front-most deep vibrant dome — holds the expressive eyes, greeting & buttons)
                val frontBaseY = h * (0.14f - 0.04f * rms) + hiddenDrop * (1f - riseFront)
                val frontAmp = (5.dp.toPx() + 13.dp.toPx() * rms) * activeEnergy
                drawCurvedWaveLayer(
                    width = w,
                    height = h,
                    baseY = frontBaseY,
                    amplitude = frontAmp,
                    phase = p * 1.18f + 3.4f,
                    frequency = 1.05f,
                    secondaryPhase = -p * 0.80f + 1.5f,
                    archDrop = archBase * 1.12f,
                    peakCenter = 0.50f,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            frontWaveColor,
                            frontWaveDeep,
                        ),
                        startY = (frontBaseY - frontAmp).coerceAtLeast(0f),
                        endY = h,
                    ),
                )

                // ---- Expressive Arc-Search pill eyes + subtle curved smile riding inside the dome crest!
                val centerCrestY = computeWaveY(
                    xFraction = 0.5f,
                    baseY = frontBaseY,
                    amplitude = frontAmp,
                    phase = p * 1.18f + 3.4f,
                    frequency = 1.05f,
                    secondaryPhase = -p * 0.80f + 1.5f,
                    archDrop = archBase * 1.12f,
                    peakCenter = 0.50f,
                )
                val faceCenterY = centerCrestY + 42.dp.toPx()
                val faceColor = onWaveColor.copy(alpha = 0.58f + 0.16f * rms)
                val eyeScale = 1f + 0.07f * rms
                val pillW = 9.dp.toPx() * eyeScale
                val pillH = (28.dp.toPx() * eyeScale * eyeOpen.value).coerceAtLeast(3.5.dp.toPx())
                val eyeSpacing = 26.dp.toPx()
                val (gxOff, gyOff) = voiceEyeGazeOffset(
                    gazeX = gazeX.value,
                    gazeY = gazeY.value,
                    maxOffsetX = 14.dp.toPx(),
                    maxOffsetY = 6.5.dp.toPx(),
                )
                val faceX = w * 0.5f + gxOff
                val eyesY = faceCenterY + gyOff

                // Two rounded vertical pill eyes glancing smoothly here and there!
                for (dir in listOf(-1f, 1f)) {
                    val cx = faceX + dir * (eyeSpacing * 0.5f)
                    drawRoundRect(
                        color = faceColor,
                        topLeft = Offset(cx - pillW * 0.5f, eyesY - pillH * 0.5f),
                        size = Size(pillW, pillH),
                        cornerRadius = CornerRadius(pillW * 0.5f, pillW * 0.5f),
                    )
                }

                // Gentle friendly Arc-style smile arc following the eyes subtly.
                val smileW = 42.dp.toPx()
                val smileY = faceCenterY + 25.dp.toPx() + gyOff * 0.45f
                val smileCx = w * 0.5f + gxOff * 0.65f
                val smileDepth = (11.dp.toPx() + 4.dp.toPx() * rms)
                val smilePath = Path().apply {
                    moveTo(smileCx - smileW * 0.5f, smileY)
                    quadraticTo(smileCx, smileY + smileDepth, smileCx + smileW * 0.5f, smileY)
                }
                drawPath(
                    path = smilePath,
                    color = faceColor,
                    style = Stroke(width = 7.dp.toPx(), cap = StrokeCap.Round),
                )
            }

            // ---- Greeting / Status text cleanly inside the dome below the expressive eyes
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 96.dp, start = 28.dp, end = 28.dp)
                    .graphicsLayer {
                        val r = waveRise.value.coerceIn(0f, 1f)
                        alpha = r
                        translationY = (1f - r) * 20.dp.toPx()
                    },
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = when (phase) {
                        VoicePhase.PermissionDenied -> 0
                        VoicePhase.Error -> 1
                        else -> 2
                    },
                    transitionSpec = {
                        fadeIn(tween(200, easing = FastOutSlowInEasing)) togetherWith
                            fadeOut(tween(140, easing = FastOutSlowInEasing))
                    },
                    label = "voiceHeader",
                ) { stage ->
                    when (stage) {
                        0 -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                "Microphone permission is needed".t,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                                color = onWaveColor,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Allow microphone access to search with your voice.".t,
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center,
                                color = onWaveColor.copy(alpha = 0.82f),
                            )
                            Spacer(Modifier.height(14.dp))
                            Button(
                                onClick = {
                                    activity.ownSheet(true)
                                    permLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = onWaveColor,
                                    contentColor = frontWaveColor,
                                ),
                                modifier = Modifier.testTag("voice_permission_retry"),
                            ) {
                                Text("Allow microphone".t)
                            }
                        }

                        1 -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                errorMessage ?: "Didn't catch that".t,
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                                textAlign = TextAlign.Center,
                                color = onWaveColor,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Tap to try again".t,
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center,
                                color = onWaveColor.copy(alpha = 0.80f),
                            )
                        }

                        else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                if (targetMode == VoiceTarget.SEARCH) "Hi! How can I help?".t else "Tell Ark what to do".t,
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.Medium,
                                    letterSpacing = (-0.2).sp,
                                ),
                                textAlign = TextAlign.Center,
                                color = onWaveColor.copy(alpha = 0.94f),
                                modifier = Modifier.testTag("voice_greeting_text"),
                            )
                            if (canAgent) {
                                Spacer(Modifier.height(12.dp))
                                Surface(
                                    shape = CircleShape,
                                    color = onWaveColor.copy(alpha = 0.16f),
                                    modifier = Modifier.testTag("voice_agent_mode_strip"),
                                ) {
                                    Row(
                                        Modifier.padding(4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        listOf(
                                            Triple(VoiceTarget.SEARCH, "Search".t, "voice_mode_search"),
                                            Triple(VoiceTarget.AGENT_NORMAL, "Guided".t, "voice_mode_normal"),
                                            Triple(VoiceTarget.AGENT_AUTO, "Autopilot".t, "voice_mode_auto"),
                                        ).forEach { (vt, label, tag) ->
                                            val sel = targetMode == vt
                                            Surface(
                                                onClick = { targetMode = vt },
                                                shape = CircleShape,
                                                color = if (sel) onWaveColor else Color.Transparent,
                                                contentColor = if (sel) frontWaveColor else onWaveColor,
                                                modifier = Modifier.testTag(tag),
                                            ) {
                                                Text(
                                                    label,
                                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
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

            // ---- Bottom Controls: Cross (×) Cancel on left + Right Tick (✓) Done right beside it!
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 22.dp)
                    .graphicsLayer {
                        val r = waveRise.value.coerceIn(0f, 1f)
                        alpha = r
                        translationY = (1f - r) * 24.dp.toPx()
                    },
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    onClick = onDismiss,
                    shape = CircleShape,
                    color = onWaveColor.copy(alpha = 0.20f),
                    contentColor = onWaveColor,
                    modifier = Modifier.size(56.dp).testTag("voice_search_cancel"),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        MIcon(Sym.Close, "Cancel".t, Modifier.size(26.dp), tint = onWaveColor)
                    }
                }

                Surface(
                    onClick = { confirmSpeechDone() },
                    shape = CircleShape,
                    color = onWaveColor,
                    contentColor = frontWaveColor,
                    shadowElevation = 4.dp,
                    modifier = Modifier.size(56.dp).testTag("voice_search_done"),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        MIcon(Sym.Check, "Search".t, Modifier.size(26.dp), tint = frontWaveColor)
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawCurvedWaveLayer(
    width: Float,
    height: Float,
    baseY: Float,
    amplitude: Float,
    phase: Float,
    frequency: Float,
    secondaryPhase: Float,
    archDrop: Float,
    peakCenter: Float,
    brush: Brush,
) {
    val steps = 56
    val path = Path()
    val startY = computeWaveY(0f, baseY, amplitude, phase, frequency, secondaryPhase, archDrop, peakCenter)
    path.moveTo(0f, startY)
    for (i in 1..steps) {
        val frac = i.toFloat() / steps
        val x = frac * width
        val y = computeWaveY(frac, baseY, amplitude, phase, frequency, secondaryPhase, archDrop, peakCenter)
        path.lineTo(x, y)
    }
    path.lineTo(width, height + 4f)
    path.lineTo(0f, height + 4f)
    path.close()
    drawPath(path = path, brush = brush)
}
