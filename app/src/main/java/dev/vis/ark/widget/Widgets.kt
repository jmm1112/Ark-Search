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
import dev.vis.ark.ui.ACCENTS
import dev.vis.ark.ui.ARK_DEFAULT_RED
import dev.vis.ark.ui.AppIcons
import dev.vis.ark.ui.ArkEmblemPalette
import dev.vis.ark.ui.colorSource
import dev.vis.ark.ui.currentAccentForIcons
import dev.vis.ark.ui.currentDynamicForIcons
import dev.vis.ark.ui.deriveArkEmblemPalette
import dev.vis.ark.ui.isAppDark
import dev.vis.ark.ui.presetArkEmblemPalette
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

    /** Renders Ark Search's Arc-style 4-tone woven emblem with creamy white sticker border into a transparent square bitmap. */
    fun renderWovenLogoMark(
        emblem: ArkEmblemPalette,
        sizePx: Int = 96,
        scaleFraction: Float = 0.94f,
    ): Bitmap {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawWovenLogo(canvas, emblem, 0f, 0f, sizePx.toFloat(), scaleFraction)
        return bmp
    }

    private fun drawWovenLogo(
        canvas: Canvas,
        emblem: ArkEmblemPalette,
        originX: Float,
        originY: Float,
        boxSize: Float,
        scaleFraction: Float,
    ) {
        val unit = (boxSize * scaleFraction) / 64f
        val centerOffX = originX + (boxSize - 64f * unit) / 2f
        val centerOffY = originY + (boxSize - 64f * unit) / 2f
        val tx = -22.00f
        val ty = -22.00f
        val sw = 11.40f
        val creamSw = 15.80f
        val rimSw = 17.40f

        canvas.save()
        canvas.translate(centerOffX, centerOffY)
        canvas.scale(unit, unit)
        canvas.translate(tx, ty)

        fun strokePaint(color: Int, width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = width
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            this.color = color
        }

        val rimPaint = strokePaint(emblem.outerRim, rimSw)
        val creamPaint = strokePaint(emblem.creamStroke, creamSw)
        val heroPaint = strokePaint(emblem.heroA, sw)
        val deepFootPaint = strokePaint(emblem.deepFoot, sw)
        val leftUPaint = strokePaint(emblem.leftU, sw)
        val rightUPaint = strokePaint(emblem.rightU, sw)
        val shadowPaint = strokePaint(emblem.shadow, sw)

        val leftLeg = Path().apply {
            moveTo(37.39f, 71.09f)
            lineTo(52.56f, 36.91f)
        }
        val leftLegTop = Path().apply {
            moveTo(40.94f, 63.12f)
            lineTo(52.56f, 36.91f)
        }
        val rightLeg = Path().apply {
            moveTo(52.56f, 36.91f)
            lineTo(67.34f, 71.09f)
        }
        val rightShadow = Path().apply {
            moveTo(50.40f, 37.85f)
            lineTo(65.19f, 72.02f)
        }
        val uFull = Path().apply {
            moveTo(32.78f, 51.89f)
            cubicTo(40.46f, 72.43f, 65.90f, 73.01f, 75.22f, 44.78f)
        }
        val uLeft = Path().apply {
            moveTo(32.78f, 51.89f)
            cubicTo(38.19f, 66.36f, 52.42f, 70.92f, 63.61f, 62.49f)
        }
        val uRight = Path().apply {
            moveTo(63.61f, 62.49f)
            cubicTo(68.30f, 58.95f, 72.46f, 53.12f, 75.22f, 44.78f)
        }
        val uShadow = Path().apply {
            moveTo(32.78f, 54.04f)
            cubicTo(40.46f, 74.58f, 65.90f, 75.16f, 75.22f, 46.93f)
        }
        val leftClip = Path().apply {
            shadowPaint.getFillPath(leftLeg, this)
        }
        val uClip = Path().apply {
            shadowPaint.getFillPath(uFull, this)
        }

        // 1. Subtle outer hairline rim so the creamy white sticker border pops cleanly on light themes.
        canvas.drawPath(leftLeg, rimPaint)
        canvas.drawPath(uFull, rimPaint)
        canvas.drawPath(rightLeg, rimPaint)

        // 2. Unified creamy warm-white sticker border.
        canvas.drawPath(leftLeg, creamPaint)
        canvas.drawPath(uFull, creamPaint)
        canvas.drawPath(rightLeg, creamPaint)

        // 3. Left leg: deep contrast foot below U-curve, hero theme A seamlessly above U-curve.
        canvas.drawPath(leftLeg, deepFootPaint)
        canvas.drawPath(leftLegTop, heroPaint)

        // 4. U-curve contact shadow clipped to left leg.
        canvas.save()
        canvas.clipPath(leftClip)
        canvas.drawPath(uShadow, shadowPaint)
        canvas.restore()

        // 5. Restored longer sweeping U-curve: vivid companion left side + soft pastel right side.
        canvas.drawPath(uRight, rightUPaint)
        canvas.drawPath(uLeft, leftUPaint)

        // 6. Right-leg contact shadow strictly on the LEFT side.
        canvas.save()
        canvas.clipPath(leftClip)
        canvas.drawPath(rightShadow, shadowPaint)
        canvas.restore()

        canvas.save()
        canvas.clipPath(uClip)
        canvas.drawPath(rightShadow, shadowPaint)
        canvas.restore()

        // 7. Solid opaque front right leg uniting into one bold hero "A".
        canvas.drawPath(rightLeg, heroPaint)

        canvas.restore()
    }

    /** Resolves the exact 4-tone Arc-style emblem palette matching the app's active theme & mode. */
    fun resolveEmblemPalette(palette: WidgetPalette, dark: Boolean): ArkEmblemPalette {
        val source = colorSource()
        val accentPref = currentAccentForIcons()
        val dynamicPref = currentDynamicForIcons()
        val stylePref = Prefs.paletteStyle
        val usePreset = stylePref == 0 && (
            source == 0 ||
                (source == 2 && (accentPref == ARK_DEFAULT_RED || accentPref in dev.vis.ark.ui.ACCENTS))
            )
        return if (usePreset) {
            presetArkEmblemPalette(
                AppIcons.resolveIconColor(accent = accentPref, dynamicColor = dynamicPref),
                dark,
            )
        } else {
            deriveArkEmblemPalette(palette.accent, dark)
        }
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
        val emblem = WidgetTheme.resolveEmblemPalette(palette, dark)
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
            val markBmp = runCatching {
                WidgetTheme.renderWovenLogoMark(
                    emblem = emblem,
                    sizePx = targetPx,
                    scaleFraction = 0.96f,
                )
            }.getOrNull()
            val padPx = ((minSide * 0.03f).coerceIn(2f, 10f) * density).toInt()
            val v = RemoteViews(ctx.packageName, R.layout.widget_logo)
            v.setViewPadding(R.id.widget_logo_root, padPx, padPx, padPx, padPx)
            if (markBmp != null) {
                v.setImageViewBitmap(R.id.widget_logo_image, markBmp)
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
        val emblem = WidgetTheme.resolveEmblemPalette(palette, dark)
        val markBmp = runCatching { WidgetTheme.renderWovenLogoMark(emblem, 96, 0.96f) }.getOrNull()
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
