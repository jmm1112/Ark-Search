package dev.vis.ark.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.AdaptiveIconDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import dev.vis.ark.MainActivity
import dev.vis.ark.R
import dev.vis.ark.data.Prefs
import dev.vis.ark.ui.AppIcons
import dev.vis.ark.ui.currentAccentForIcons
import dev.vis.ark.ui.currentDynamicForIcons
import dev.vis.ark.ui.isAppDark
import dev.vis.ark.ui.resolveArkColorScheme

internal data class WidgetPalette(
    val surfaceBg: Int,
    val pillBg: Int,
    val fg: Int,
    val hint: Int,
    val accent: Int,
    val tileBg: Int,
    val onTile: Int,
    val stroke: Int,
)

internal fun buildWidgetPalette(
    scheme: ColorScheme,
    dark: Boolean,
    oled: Boolean,
): WidgetPalette {
    val surfaceBg = when {
        dark && oled -> 0xFF0A0A0C.toInt()
        dark -> scheme.surfaceContainerHigh.toArgb()
        else -> scheme.surfaceContainerLow.toArgb()
    }
    val pillBg = when {
        dark && oled -> 0xFF141418.toInt()
        dark -> scheme.surfaceContainerHighest.toArgb()
        else -> scheme.surfaceContainerLowest.toArgb()
    }
    val strokeAlpha = if (dark) 0x52 else 0x44
    val stroke = (scheme.outlineVariant.toArgb() and 0x00FFFFFF) or (strokeAlpha shl 24)
    return WidgetPalette(
        surfaceBg = surfaceBg,
        pillBg = pillBg,
        fg = scheme.onSurface.toArgb(),
        hint = scheme.onSurfaceVariant.toArgb(),
        accent = scheme.primary.toArgb(),
        tileBg = scheme.primaryContainer.toArgb(),
        onTile = scheme.onPrimaryContainer.toArgb(),
        stroke = stroke,
    )
}

internal object WidgetTheme {
    fun resolve(ctx: Context): Pair<WidgetPalette, Int> {
        Prefs.init(ctx)
        val dark = isAppDark(ctx)
        val scheme = resolveArkColorScheme(ctx, dark)
        val palette = buildWidgetPalette(scheme, dark, Prefs.oled)
        val iconRes = AppIcons.styleMipmapRes(
            style = Prefs.appIcon,
            accent = currentAccentForIcons(),
            dynamicColor = currentDynamicForIcons(),
            themeMode = Prefs.themeMode,
            primaryArgb = scheme.primary.toArgb(),
        )
        return palette to iconRes
    }

    /** Renders the currently selected adaptive or static app icon into a crisp circular bitmap. */
    fun renderAppIcon(ctx: Context, iconRes: Int, sizePx: Int = 96): Bitmap? = runCatching {
        val drawable = ContextCompat.getDrawable(ctx, iconRes) ?: return null
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val clip = Path().apply {
            addCircle(sizePx / 2f, sizePx / 2f, sizePx / 2f, Path.Direction.CW)
        }
        canvas.clipPath(clip)
        if (drawable is AdaptiveIconDrawable) {
            // Zoom cleanly past the 18dp adaptive safe-zone margin so the circle fills edge-to-edge.
            val inset = (sizePx * 0.21f).toInt()
            drawable.setBounds(-inset, -inset, sizePx + inset, sizePx + inset)
        } else {
            drawable.setBounds(0, 0, sizePx, sizePx)
        }
        drawable.draw(canvas)
        // Subtle inner ring for dark-on-dark or light-on-light contrast.
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
            color = 0x26FFFFFF
        }
        canvas.drawCircle(sizePx / 2f, sizePx / 2f, (sizePx / 2f) - 1f, ring)
        bmp
    }.getOrNull()

    fun applyBackgroundTint(views: RemoteViews, viewId: Int, color: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            views.setColorStateList(viewId, "setBackgroundTintList", ColorStateList.valueOf(color))
        }
    }

    fun refreshAll(ctx: Context) {
        val appCtx = ctx.applicationContext
        val mgr = AppWidgetManager.getInstance(appCtx) ?: return
        runCatching {
            val searchIds = mgr.getAppWidgetIds(ComponentName(appCtx, SearchWidget::class.java))
            if (searchIds.isNotEmpty()) SearchWidget().onUpdate(appCtx, mgr, searchIds)
        }
        runCatching {
            val pinIds = mgr.getAppWidgetIds(ComponentName(appCtx, PinsWidget::class.java))
            if (pinIds.isNotEmpty()) PinsWidget().onUpdate(appCtx, mgr, pinIds)
        }
    }
}

/** Slim, dynamic-theme home-screen search pill wearing the currently selected Ark launcher icon. */
class SearchWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        val (palette, iconRes) = WidgetTheme.resolve(ctx)
        val iconBmp = WidgetTheme.renderAppIcon(ctx, iconRes, 96)
        val v = RemoteViews(ctx.packageName, R.layout.widget_search)
        WidgetTheme.applyBackgroundTint(v, R.id.widget_search_stroke, palette.stroke)
        WidgetTheme.applyBackgroundTint(v, R.id.widget_search_root, palette.pillBg)
        v.setTextColor(R.id.widget_search_text, palette.hint)
        v.setInt(R.id.widget_search_glyph, "setColorFilter", palette.accent)
        if (iconBmp != null) {
            v.setImageViewBitmap(R.id.widget_search_app_icon, iconBmp)
        } else {
            v.setImageViewResource(R.id.widget_search_app_icon, iconRes)
        }
        val launch = PendingIntent.getActivity(
            ctx,
            1,
            Intent(ctx, MainActivity::class.java)
                .setAction(MainActivity.ACTION_NEW_TAB)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        v.setOnClickPendingIntent(R.id.widget_search_stroke, launch)
        v.setOnClickPendingIntent(R.id.widget_search_root, launch)
        mgr.updateAppWidget(ids, v)
    }

    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, newOptions: Bundle) {
        onUpdate(ctx, mgr, intArrayOf(id))
    }

    companion object {
        fun refresh(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx) ?: return
            val ids = runCatching { mgr.getAppWidgetIds(ComponentName(ctx, SearchWidget::class.java)) }.getOrNull() ?: return
            if (ids.isNotEmpty()) SearchWidget().onUpdate(ctx, mgr, ids)
        }
    }
}

/** Compact, dynamic-theme grid of pinned sites. Refreshed whenever pins, theme, or app icon change. */
class PinsWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        val (palette, iconRes) = WidgetTheme.resolve(ctx)
        val iconBmp = WidgetTheme.renderAppIcon(ctx, iconRes, 64)
        for (id in ids) {
            val v = RemoteViews(ctx.packageName, R.layout.widget_pins)
            WidgetTheme.applyBackgroundTint(v, R.id.widget_pins_stroke, palette.stroke)
            WidgetTheme.applyBackgroundTint(v, R.id.widget_pins_root, palette.surfaceBg)
            v.setTextColor(R.id.widget_pins_title, palette.accent)
            v.setTextColor(R.id.widget_pins_empty, palette.hint)
            if (iconBmp != null) {
                v.setImageViewBitmap(R.id.widget_pins_app_icon, iconBmp)
            } else {
                v.setImageViewResource(R.id.widget_pins_app_icon, iconRes)
            }
            v.setRemoteAdapter(
                R.id.widget_pins_grid,
                Intent(ctx, PinsWidgetService::class.java)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .also { it.data = Uri.parse(it.toUri(Intent.URI_INTENT_SCHEME)) },
            )
            v.setEmptyView(R.id.widget_pins_grid, R.id.widget_pins_empty)
            val template = PendingIntent.getActivity(
                ctx,
                3,
                Intent(ctx, MainActivity::class.java)
                    .setAction(Intent.ACTION_VIEW)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            v.setPendingIntentTemplate(R.id.widget_pins_grid, template)
            mgr.updateAppWidget(id, v)
        }
        mgr.notifyAppWidgetViewDataChanged(ids, R.id.widget_pins_grid)
    }

    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, newOptions: Bundle) {
        onUpdate(ctx, mgr, intArrayOf(id))
    }

    companion object {
        /** Called when the pins or theme change. */
        fun refresh(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx) ?: return
            val ids = runCatching { mgr.getAppWidgetIds(ComponentName(ctx, PinsWidget::class.java)) }.getOrNull() ?: return
            if (ids.isNotEmpty()) PinsWidget().onUpdate(ctx, mgr, ids)
        }
    }
}

class PinsWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory = object : RemoteViewsFactory {
        private var pins: List<dev.vis.ark.data.Pin> = emptyList()
        private var palette: WidgetPalette? = null
        override fun onCreate() { Prefs.init(applicationContext) }
        override fun onDataSetChanged() {
            pins = Prefs.pinsSnapshot(applicationContext)
            palette = WidgetTheme.resolve(applicationContext).first
        }
        override fun onDestroy() {}
        override fun getCount() = pins.size
        override fun getViewAt(position: Int): RemoteViews {
            val p = pins.getOrNull(position) ?: return RemoteViews(packageName, R.layout.widget_pin_item)
            val host = runCatching { Uri.parse(p.url).host?.removePrefix("www.") }.getOrNull().orEmpty()
            val v = RemoteViews(packageName, R.layout.widget_pin_item)
            v.setTextViewText(R.id.widget_pin_letter, (p.title.ifBlank { host }.firstOrNull { it.isLetterOrDigit() } ?: '•').uppercase())
            v.setTextViewText(R.id.widget_pin_title, p.title.ifBlank { host })
            palette?.let { pal ->
                WidgetTheme.applyBackgroundTint(v, R.id.widget_pin_letter, pal.tileBg)
                v.setTextColor(R.id.widget_pin_letter, pal.onTile)
                v.setTextColor(R.id.widget_pin_title, pal.fg)
            }
            v.setOnClickFillInIntent(R.id.widget_pin, Intent().setData(Uri.parse(p.url)))
            return v
        }
        override fun getLoadingView(): RemoteViews? = null
        override fun getViewTypeCount() = 1
        override fun getItemId(position: Int) = position.toLong()
        override fun hasStableIds() = false
    }
}
