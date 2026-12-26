package dev.vis.ark.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.os.Build
import android.view.View
import android.view.animation.PathInterpolator
import android.window.SplashScreenView
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.concurrent.atomic.AtomicBoolean

internal const val SPLASH_EXIT_MAX_WAIT_MS = 860L

/**
 * Computes how long [animateNativeSplashExit] should let the native Android 12+ animated vector
 * finish drawing before gliding the splash screen out into the browser UI.
 *
 * Returns `0L` when the system does not report a valid start/duration (e.g. warm starts or OEMs
 * that omit icon animation timestamps) or when the animation has already completed, and caps the
 * wait at [maxWaitMs] so launches stay snappy.
 */
internal fun computeSplashExitDelayMs(
    iconStartMillis: Long?,
    iconDurationMillis: Long?,
    nowMillis: Long,
    maxWaitMs: Long = SPLASH_EXIT_MAX_WAIT_MS,
): Long {
    if (iconStartMillis == null || iconDurationMillis == null || iconDurationMillis <= 0L) {
        return 0L
    }
    val remaining = (iconStartMillis + iconDurationMillis) - nowMillis
    return remaining.coerceIn(0L, maxWaitMs)
}

/**
 * Animates Android 12+'s single native [SplashScreenView] cleanly out into the browser UI.
 *
 * Because Android renders the self-drawing Ark `AnimatedVectorDrawable` directly inside the system
 * splash window on the remembered Light/Dark surface, synchronizing exit to the icon's remaining
 * playback time produces a true single-screen launch with zero jump, resize, or second overlay.
 */
@RequiresApi(Build.VERSION_CODES.S)
fun animateNativeSplashExit(
    splashView: SplashScreenView,
    skipAnimation: Boolean = false,
) {
    val removed = AtomicBoolean(false)
    fun finish() {
        if (removed.compareAndSet(false, true)) {
            runCatching { splashView.remove() }
        }
    }

    if (skipAnimation || !ValueAnimator.areAnimatorsEnabled()) {
        finish()
        return
    }

    val startMs = runCatching { splashView.iconAnimationStart?.toEpochMilli() }.getOrNull()
    val durationMs = runCatching { splashView.iconAnimationDuration?.toMillis() }.getOrNull()
    val holdDelay = computeSplashExitDelayMs(
        iconStartMillis = startMs,
        iconDurationMillis = durationMs,
        nowMillis = System.currentTimeMillis(),
        maxWaitMs = SPLASH_EXIT_MAX_WAIT_MS,
    )

    val exitStart = (holdDelay - 40L).coerceAtLeast(0L)
    val smoothExit = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    val smoothFade = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    val liftPx = 6f * splashView.resources.displayMetrics.density
    val animators = mutableListOf<Animator>()

    splashView.iconView?.let { icon ->
        animators += ObjectAnimator.ofFloat(icon, View.SCALE_X, 1f, 1.09f).apply {
            startDelay = exitStart
            duration = 260L
            interpolator = smoothExit
        }
        animators += ObjectAnimator.ofFloat(icon, View.SCALE_Y, 1f, 1.09f).apply {
            startDelay = exitStart
            duration = 260L
            interpolator = smoothExit
        }
        animators += ObjectAnimator.ofFloat(icon, View.TRANSLATION_Y, 0f, -liftPx).apply {
            startDelay = exitStart
            duration = 260L
            interpolator = smoothExit
        }
        animators += ObjectAnimator.ofFloat(icon, View.ALPHA, 1f, 0f).apply {
            startDelay = exitStart
            duration = 220L
            interpolator = smoothFade
        }
    }
    animators += ObjectAnimator.ofFloat(splashView, View.ALPHA, 1f, 0f).apply {
        startDelay = exitStart
        duration = 260L
        interpolator = smoothFade
    }

    runCatching {
        AnimatorSet().apply {
            playTogether(animators)
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = finish()
                override fun onAnimationCancel(animation: Animator) = finish()
            })
            start()
        }
    }.onFailure {
        finish()
    }
}

/**
 * Live themed preview of Ark's launcher icon (pure white background in Light mode, pure black in
 * Dark mode, with the theme-coloured Ark emblem inside) for Settings banners.
 */
@Composable
fun ThemedAppIconBadge(
    size: Dp = 52.dp,
    modifier: Modifier = Modifier,
) {
    val style = dev.vis.ark.data.Prefs.appIcon
    if (style > 0) {
        val res = AppIcons.styleMipmapRes(
            style = style,
            accent = currentAccentForIcons(),
            dynamicColor = currentDynamicForIcons(),
            themeMode = dev.vis.ark.data.Prefs.themeMode,
            primaryArgb = MaterialTheme.colorScheme.primary.toArgb(),
        )
        IconArt(res = res, size = size, modifier = modifier)
        return
    }
    val dark = isAppDark()
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(size * 0.31f)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(if (dark) Color.Black else Color.White)
            .border(1.dp, cs.outlineVariant.copy(alpha = if (dark) 0.45f else 0.55f), shape),
        contentAlignment = Alignment.Center,
    ) {
        ThemedArkLogo(Modifier.requiredSize(size * 1.48f))
    }
}
