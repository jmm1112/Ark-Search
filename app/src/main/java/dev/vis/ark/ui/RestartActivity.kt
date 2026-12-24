package dev.vis.ark.ui

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.WindowCompat
import dev.vis.ark.MainActivity

/**
 * Lightweight single-purpose helper running in `:restart` so Ark can cleanly terminate the
 * previous process, finalize `<activity-alias>` swaps, and relaunch the main task from foreground
 * without Android Background Activity Launch restrictions or premature task destruction.
 */
class RestartActivity : Activity() {
    private var dispatched = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bgColor = intent.getIntExtra(EXTRA_BG_COLOR, Color.BLACK)
        val textColor = intent.getIntExtra(EXTRA_TEXT_COLOR, Color.WHITE)
        val accentColor = intent.getIntExtra(EXTRA_ACCENT_COLOR, textColor)
        val isDark = intent.getBooleanExtra(EXTRA_IS_DARK, true)
        val secure = intent.getBooleanExtra(EXTRA_SECURE, false)
        val statusText = intent.getStringExtra(EXTRA_STATUS_TEXT).orEmpty().ifBlank { "Restarting…" }

        if (secure) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = bgColor
            window.navigationBarColor = bgColor
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }

        val root = FrameLayout(this).apply {
            setBackgroundColor(bgColor)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val dp40 = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 40f, resources.displayMetrics).toInt()
        val dp14 = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 14f, resources.displayMetrics).toInt()
        val spinner = ProgressBar(this).apply {
            isIndeterminate = true
            if (Build.VERSION.SDK_INT >= 21) {
                indeterminateTintList = ColorStateList.valueOf(accentColor)
            }
        }
        val label = TextView(this).apply {
            text = statusText
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            setPadding(0, dp14, 0, 0)
        }
        box.addView(spinner, LinearLayout.LayoutParams(dp40, dp40))
        box.addView(label)
        root.addView(
            box,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ),
        )
        setContentView(root)

        val handler = Handler(Looper.getMainLooper())
        handler.postDelayed({ performRestart(handler) }, 60L)
    }

    private fun performRestart(handler: Handler) {
        if (dispatched) return
        dispatched = true
        val oldPid = intent.getIntExtra(EXTRA_OLD_PID, -1)
        val targetAlias = intent.getStringExtra(EXTRA_TARGET_ALIAS).orEmpty()
        val postMessage = intent.getStringExtra(EXTRA_POST_MESSAGE)
        val skipAutoSearch = intent.getBooleanExtra(EXTRA_SKIP_AUTO_SEARCH, true)

        if (oldPid > 0 && oldPid != Process.myPid()) {
            runCatching { Process.killProcess(oldPid) }
        }

        handler.postDelayed({
            if (targetAlias.isNotBlank()) {
                val iconRes = intent.getIntExtra(EXTRA_ICON_RES, 0)
                AppIcons.finalizeTargetAlias(applicationContext, targetAlias)
                AppIcons.repointPinnedShortcuts(applicationContext, targetAlias, iconRes)
                runCatching { dev.vis.ark.widget.WidgetTheme.refreshAll(applicationContext) }
            }
            val pkg = packageName
            val fallbackComponent = ComponentName(pkg, MainActivity::class.java.name)
            val preferredComponent = targetAlias.takeIf { it.isNotBlank() }?.let { ComponentName(pkg, it) }
                ?: fallbackComponent

            fun buildLaunch(cn: ComponentName): Intent = Intent.makeRestartActivityTask(cn).apply {
                putExtra(MainActivity.EXTRA_SKIP_AUTO_SEARCH, skipAutoSearch)
                if (!postMessage.isNullOrBlank()) {
                    putExtra(MainActivity.EXTRA_RESTART_SNACK, postMessage)
                }
            }

            val preferred = buildLaunch(preferredComponent)
            val fallback = buildLaunch(fallbackComponent)
            val launched = runCatching {
                val chosen = if (preferred.resolveActivity(packageManager) != null) preferred else fallback
                startActivity(chosen)
            }.isSuccess
            if (!launched) {
                runCatching { startActivity(fallback) }
            }
            finishAndRemoveTask()
            handler.postDelayed({ Process.killProcess(Process.myPid()) }, 300L)
        }, 90L)
    }

    companion object {
        const val EXTRA_OLD_PID = "old_pid"
        const val EXTRA_TARGET_ALIAS = "target_alias"
        const val EXTRA_ICON_RES = "icon_res"
        const val EXTRA_POST_MESSAGE = "post_message"
        const val EXTRA_SKIP_AUTO_SEARCH = "skip_auto_search"
        const val EXTRA_STATUS_TEXT = "status_text"
        const val EXTRA_BG_COLOR = "bg_color"
        const val EXTRA_TEXT_COLOR = "text_color"
        const val EXTRA_ACCENT_COLOR = "accent_color"
        const val EXTRA_IS_DARK = "is_dark"
        const val EXTRA_SECURE = "secure"
    }
}
