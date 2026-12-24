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

    /** Renders Ark Search's exact 5-layer woven "A" + U-curve logo into a square bitmap. */
    fun renderWovenLogoMark(
        heroColor: Int,
        backLegColor: Int,
        shadowColor: Int,
        sizePx: Int = 96,
    ): Bitmap {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawWovenLogo(canvas, heroColor, backLegColor, shadowColor, 0f, 0f, sizePx.toFloat(), 0.90f)
        return bmp
    }

    /**
     * Renders a strict 1:1 rounded-square Ark Logo widget tile obeying light, dark, and OLED dark
     * palettes with the active dynamic woven "A" + U-curve centered inside.
     */
    fun renderWovenLogoTile(
        bgColor: Int,
        strokeColor: Int,
        heroColor: Int,
        backLegColor: Int,
        shadowColor: Int,
        sizePx: Int = 320,
    ): Bitmap {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val s = sizePx.toFloat()
        val inset = s * 0.02f
        val radius = s * 0.25f
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = bgColor
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (s * 0.012f).coerceAtLeast(1.5f)
            color = strokeColor
        }
        canvas.drawRoundRect(inset, inset, s - inset, s - inset, radius, radius, bgPaint)
        canvas.drawRoundRect(inset, inset, s - inset, s - inset, radius, radius, strokePaint)
        drawWovenLogo(canvas, heroColor, backLegColor, shadowColor, 0f, 0f, s, 0.66f)
        return bmp
    }

    private fun drawWovenLogo(
        canvas: Canvas,
        heroColor: Int,
        backLegColor: Int,
        shadowColor: Int,
        originX: Float,
        originY: Float,
        boxSize: Float,
        scaleFraction: Float,
    ) {
        val unit = (boxSize * scaleFraction) / 64f
        val centerOffX = originX + (boxSize - 64f * unit) / 2f
        val centerOffY = originY + (boxSize - 64f * unit) / 2f
        val tx = -21.55f
        val ty = -21.96f
        val sw = 12.38f

        canvas.save()
        canvas.translate(centerOffX, centerOffY)
        canvas.scale(unit, unit)
        canvas.translate(tx, ty)

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = sw
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        val leftLeg = Path().apply {
            moveTo(35.02f, 71.06f)
            lineTo(49.61f, 36.86f)
        }
        val rightLeg = Path().apply {
            moveTo(49.61f, 36.86f)
            lineTo(64.87f, 71.06f)
        }
        val rightShadow = Path().apply {
            moveTo(47.28f, 37.90f)
            lineTo(62.54f, 72.10f)
        }
        val uCurve = Path().apply {
            moveTo(30.50f, 51.80f)
            cubicTo(40.20f, 72.50f, 67.80f, 72.50f, 76.60f, 43.50f)
        }
        val uShadow = Path().apply {
            moveTo(30.50f, 54.20f)
            cubicTo(40.20f, 74.90f, 67.80f, 74.90f, 76.60f, 45.90f)
        }
        val leftClip = Path().apply {
            strokePaint.getFillPath(leftLeg, this)
        }
        val uClip = Path().apply {
            strokePaint.getFillPath(uCurve, this)
        }

        // 1. Recessed left leg
        strokePaint.color = backLegColor
        canvas.drawPath(leftLeg, strokePaint)

        // 2. U-curve contact shadow clipped to left leg
        canvas.save()
        canvas.clipPath(leftClip)
        strokePaint.color = shadowColor
        canvas.drawPath(uShadow, strokePaint)
        canvas.restore()

        // 3. Sweeping U-curve (same solid primary color as right leg)
        strokePaint.color = heroColor
        canvas.drawPath(uCurve, strokePaint)

        // 4. Right-leg shadow strictly on the LEFT side (toward the left leg)
        canvas.save()
        canvas.clipPath(leftClip)
        strokePaint.color = shadowColor
        canvas.drawPath(rightShadow, strokePaint)
        canvas.restore()

        canvas.save()
        canvas.clipPath(uClip)
        strokePaint.color = shadowColor
        canvas.drawPath(rightShadow, strokePaint)
        canvas.restore()

        // 5. Solid opaque front right leg
        strokePaint.color = heroColor
        canvas.drawPath(rightLeg, strokePaint)

        canvas.restore()
    }

    /** Resolves exact (hero, backLeg, shadow) colors matching the app's active dynamic theme. */
    fun resolveLogoColors(palette: WidgetPalette, dark: Boolean): Triple<Int, Int, Int> {
        val hero = palette.accent
        val back = if (dark) {
            blendColor(hero, 0xFF000000.toInt(), 0.28f)
        } else {
            blendColor(hero, 0xFF000000.toInt(), 0.24f)
        }
        val shadow = if (dark) 0x62000000 else 0x3A4D0B0A
        return Triple(hero, back, shadow)
    }

    private fun blendColor(a: Int, b: Int, t: Float): Int {
        val inv = 1f - t
        val r = (((a shr 16) and 0xFF) * inv + ((b shr 16) and 0xFF) * t).toInt()
        val g = (((a shr 8) and 0xFF) * inv + ((b shr 8) and 0xFF) * t).toInt()
        val bl = ((a and 0xFF) * inv + (b and 0xFF) * t).toInt()
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
    }

    fun applyBackgroundTint(views: RemoteViews, viewId: Int, color: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            views.setColorStateList(viewId, "setBackgroundTintList", ColorStateList.valueOf(color))
        }
    }

    fun refreshAll(ctx: Context) {
        val appCtx = ctx.applicationContext
        val mgr = AppWidgetManager.getInstance(appCtx) ?: return
        runCatching {
            val logoIds = mgr.getAppWidgetIds(ComponentName(appCtx, LogoWidget::class.java))
            if (logoIds.isNotEmpty()) LogoWidget().onUpdate(appCtx, mgr, logoIds)
        }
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

/**
 * Flexible 1:1 square Arc Search-style logo shortcut widget. Follows the app's dynamic theme
 * colors and switches cleanly to dark or OLED dark surfaces during dark mode.
 */
class LogoWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        val (palette, _) = WidgetTheme.resolve(ctx)
        val dark = isAppDark(ctx)
        val (hero, back, shadow) = WidgetTheme.resolveLogoColors(palette, dark)
        val density = ctx.resources.displayMetrics.density
        val launch = PendingIntent.getActivity(
            ctx,
            2,
            Intent(ctx, MainActivity::class.java)
                .setAction(MainActivity.ACTION_NEW_TAB)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        for (id in ids) {
            val opts = mgr.getAppWidgetOptions(id)
            val minW = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 110)
            val minH = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110)
            val minSide = minOf(minW, minH).coerceAtLeast(40)
            val targetPx = (minSide * density).toInt().coerceIn(192, 512)
            val tileBmp = runCatching {
                WidgetTheme.renderWovenLogoTile(
                    bgColor = palette.pillBg,
                    strokeColor = palette.stroke,
                    heroColor = hero,
                    backLegColor = back,
                    shadowColor = shadow,
                    sizePx = targetPx,
                )
            }.getOrNull()
            val padPx = ((minSide * 0.03f).coerceIn(2f, 10f) * density).toInt()
            val v = RemoteViews(ctx.packageName, R.layout.widget_logo)
            v.setViewPadding(R.id.widget_logo_root, padPx, padPx, padPx, padPx)
            if (tileBmp != null) {
                v.setImageViewBitmap(R.id.widget_logo_image, tileBmp)
            } else {
                v.setImageViewResource(R.id.widget_logo_image, R.drawable.widget_logo_mark)
            }
            v.setOnClickPendingIntent(R.id.widget_logo_root, launch)
            v.setOnClickPendingIntent(R.id.widget_logo_image, launch)
            mgr.updateAppWidget(id, v)
        }
    }

    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, newOptions: Bundle) {
        onUpdate(ctx, mgr, intArrayOf(id))
    }

    companion object {
        fun refresh(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx) ?: return
            val ids = runCatching { mgr.getAppWidgetIds(ComponentName(ctx, LogoWidget::class.java)) }.getOrNull() ?: return
            if (ids.isNotEmpty()) LogoWidget().onUpdate(ctx, mgr, ids)
        }
    }
}

/** Minimalist Arc Search-style centered Easy Search pill wearing the dynamic woven Ark mark. */
class SearchWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        val (palette, _) = WidgetTheme.resolve(ctx)
        val dark = isAppDark(ctx)
        val (hero, back, shadow) = WidgetTheme.resolveLogoColors(palette, dark)
        val markBmp = runCatching { WidgetTheme.renderWovenLogoMark(hero, back, shadow, 96) }.getOrNull()
        val v = RemoteViews(ctx.packageName, R.layout.widget_search)
        WidgetTheme.applyBackgroundTint(v, R.id.widget_search_stroke, palette.stroke)
        WidgetTheme.applyBackgroundTint(v, R.id.widget_search_root, palette.pillBg)
        v.setTextColor(R.id.widget_search_text, palette.hint)
        if (markBmp != null) {
            v.setImageViewBitmap(R.id.widget_search_logo, markBmp)
        } else {
            v.setImageViewResource(R.id.widget_search_logo, R.drawable.widget_search_logo_mark)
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
