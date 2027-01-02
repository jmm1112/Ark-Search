package dev.vis.ark.ui

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.PanZoomController
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * GeckoView with pull-to-refresh and Arc-style two-finger pinch-in to summarize.
 *
 * When a finger goes down, Gecko reports whether the page is scrolled to the top, whether the page
 * itself handled the touch (maps, games and drawing apps call preventDefault), and whether it allows
 * overscrolling (CSS `overscroll-behavior: none` turns pull-to-refresh off, as in Chrome).
 *
 * For pinch-to-summarize, we track whether the user has zoomed in on the current page so zooming
 * back out behaves normally; once at 1x scale, a deliberate two-finger pinch-in smoothly drives
 * [onPinchProgress] from 0f..1f and fires [onPinchSummarize] upon release.
 */
class PullGeckoView(ctx: Context) : GeckoView(ctx) {
    /** How far the page is being pulled down, in px (0 = not pulling). */
    var onPull: (Float) -> Unit = {}
    /** The finger was lifted after pulling [distance] px. */
    var onRelease: (distance: Float) -> Unit = {}

    /** Enables or disables pull-to-refresh touch inspection (disable for embedded previews for zero input latency). */
    var pullToRefreshEnabled: Boolean = true
    /** Enables or disables two-finger pinch-in to summarize detection. */
    var pinchToSummarizeEnabled: Boolean = false
    /** Normalized 0f..1f pinch-in progress (0f when idle, 1f when ready to trigger on release). */
    var onPinchProgress: (Float) -> Unit = {}
    /** Invoked when the user releases a completed pinch-in gesture. */
    var onPinchSummarize: () -> Unit = {}

    /** Which kind of view the page is drawn in (`GeckoView.BACKEND_…`); see ArkRoot. */
    var backend = BACKEND_SURFACE_VIEW
        private set

    fun useBackend(kind: Int) {
        backend = kind
        setViewBackend(kind)
        if (kind != BACKEND_TEXTURE_VIEW) return
        // GeckoView's own TextureView listener hands the engine a "new" surface on every frame the page
        // draws, stalling scrolling badly. Only creation, resize, and destruction need forwarding.
        wrapTextureListeners()
    }

    private fun wrapTextureListeners() {
        for (i in 0 until childCount) {
            wrapTextureListenerIfNeeded(getChildAt(i))
        }
    }

    private fun wrapTextureListenerIfNeeded(child: android.view.View?) {
        if (backend != BACKEND_TEXTURE_VIEW) return
        val tv = child as? android.view.TextureView ?: return
        val own = tv.surfaceTextureListener ?: return
        if (own is Quiet) return
        tv.surfaceTextureListener = Quiet(own)
    }

    private class Quiet(
        val own: android.view.TextureView.SurfaceTextureListener,
    ) : android.view.TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(s: android.graphics.SurfaceTexture, w: Int, h: Int) =
            own.onSurfaceTextureAvailable(s, w, h)

        override fun onSurfaceTextureSizeChanged(s: android.graphics.SurfaceTexture, w: Int, h: Int) =
            own.onSurfaceTextureSizeChanged(s, w, h)

        override fun onSurfaceTextureDestroyed(s: android.graphics.SurfaceTexture): Boolean =
            own.onSurfaceTextureDestroyed(s)

        override fun onSurfaceTextureUpdated(s: android.graphics.SurfaceTexture) = Unit
    }

    private val density = ctx.resources.displayMetrics.density
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private val minStartSpanPx = 48f * density
    private val maxTriggerDeltaPx = 115f * density

    private var startY = 0f
    private var startX = 0f
    private var canPull = false
    private var pulling = false
    private var distance = 0f

    private var contentHandled = false
    private var zoomedInEstimate = 1f
    private var pinchActive = false
    private var pinchStartSpan = 0f
    private var pinchPrevSpan = 0f
    private var pinchProgress = 0f

    /** Call when switching tabs or navigating to a new page so zoom tracking starts fresh at 1x. */
    fun resetZoomEstimate() {
        zoomedInEstimate = 1f
        cancelPinch()
    }

    override fun onViewAdded(child: android.view.View?) {
        super.onViewAdded(child)
        wrapTextureListenerIfNeeded(child)
        dev.vis.ark.security.WindowSecurityPolicy.applySecureToSurfaceViews(
            child,
            dev.vis.ark.security.WindowSecurityPolicy.shouldSecureSurfaces(),
        )
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        dev.vis.ark.security.WindowSecurityPolicy.applySecureToSurfaceViews(
            this,
            dev.vis.ark.security.WindowSecurityPolicy.shouldSecureSurfaces(),
        )
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!pullToRefreshEnabled && !pinchToSummarizeEnabled) {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            return super.onTouchEvent(ev)
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startY = ev.y; startX = ev.x
                canPull = false; pulling = false; distance = 0f
                contentHandled = false
                cancelPinch()
                if (pullToRefreshEnabled) {
                    // Ask Gecko about this touch; the answer arrives before the finger has moved far.
                    onTouchEventForDetailResult(ev).accept { d ->
                        if (d == null) return@accept
                        val handled = d.handledResult() == PanZoomController.INPUT_RESULT_HANDLED_CONTENT
                        contentHandled = handled
                        canPull = !handled &&
                            d.scrollableDirections() and PanZoomController.SCROLLABLE_FLAG_TOP == 0 &&
                            d.overscrollDirections() and PanZoomController.OVERSCROLL_FLAG_VERTICAL != 0
                    }
                    return true
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                cancelPull()
                if (ev.pointerCount == 2 && pinchToSummarizeEnabled && !contentHandled) {
                    val s = span(ev)
                    if (s >= minStartSpanPx) {
                        pinchStartSpan = s
                        pinchPrevSpan = s
                        pinchActive = true
                        pinchProgress = 0f
                    }
                    // Also check whether the page itself intercepts multi-touch (e.g. interactive maps).
                    onTouchEventForDetailResult(ev).accept { d ->
                        if (d != null && d.handledResult() == PanZoomController.INPUT_RESULT_HANDLED_CONTENT) {
                            contentHandled = true
                            cancelPinch()
                        }
                    }
                    return true
                } else {
                    cancelPinch()
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (pinchActive && ev.pointerCount == 2 && pinchToSummarizeEnabled && !contentHandled) {
                    val cur = span(ev)
                    if (pinchPrevSpan > 0f && cur > 0f) {
                        val stepRatio = cur / pinchPrevSpan
                        if (stepRatio > 1.005f) {
                            // User is spreading fingers (zooming in) or backing off from a pinch-in.
                            zoomedInEstimate = (zoomedInEstimate * stepRatio).coerceIn(1f, 5f)
                            if (cur > pinchStartSpan) pinchStartSpan = cur
                            updatePinchProgress(cur)
                        } else if (zoomedInEstimate > 1.06f) {
                            // User is pinching back out from a zoomed-in view: let normal zoom-out finish first.
                            zoomedInEstimate = (zoomedInEstimate * stepRatio).coerceIn(1f, 5f)
                            pinchStartSpan = cur
                            if (pinchProgress > 0f) {
                                pinchProgress = 0f
                                onPinchProgress(0f)
                            }
                        } else {
                            zoomedInEstimate = 1f
                            updatePinchProgress(cur)
                        }
                    }
                    pinchPrevSpan = cur
                } else if (canPull && ev.pointerCount == 1) {
                    val dy = ev.y - startY
                    val dx = ev.x - startX
                    if (!pulling && dy > slop && dy > abs(dx) * 1.5f) pulling = true
                    if (pulling) {
                        distance = (dy - slop).coerceAtLeast(0f)
                        onPull(distance)
                        if (dy < 0) cancelPull()
                    }
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (pinchActive) {
                    val triggered = pinchProgress >= 1f && pinchToSummarizeEnabled && !contentHandled
                    cancelPinch()
                    if (triggered) onPinchSummarize()
                }
            }

            MotionEvent.ACTION_UP -> {
                if (pulling) onRelease(distance)
                pulling = false; canPull = false; distance = 0f
                cancelPinch()
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelPull()
                cancelPinch()
            }
        }
        return super.onTouchEvent(ev)
    }

    private fun updatePinchProgress(curSpan: Float) {
        val deadzone = slop * 1.5f
        val delta = pinchStartSpan - curSpan
        if (delta <= deadzone) {
            if (pinchProgress != 0f) {
                pinchProgress = 0f
                onPinchProgress(0f)
            }
            return
        }
        val targetDelta = min(pinchStartSpan * 0.36f, maxTriggerDeltaPx).coerceAtLeast(deadzone + 28f * density)
        val p = ((delta - deadzone) / (targetDelta - deadzone)).coerceIn(0f, 1f)
        if (p != pinchProgress) {
            pinchProgress = p
            onPinchProgress(p)
        }
    }

    private fun span(ev: MotionEvent): Float {
        if (ev.pointerCount < 2) return 0f
        return hypot(ev.getX(0) - ev.getX(1), ev.getY(0) - ev.getY(1))
    }

    private fun cancelPull() {
        if (pulling) onPull(0f)
        pulling = false; canPull = false; distance = 0f
    }

    private fun cancelPinch() {
        if (pinchProgress != 0f) onPinchProgress(0f)
        pinchActive = false
        pinchStartSpan = 0f
        pinchPrevSpan = 0f
        pinchProgress = 0f
    }
}
