package dev.vis.ark.ui

import android.app.Activity
import android.app.UiModeManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.Build
import dev.vis.ark.R
import dev.vis.ark.t
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Dynamic launcher icon & OS night-mode manager.
 *
 * Maps Ark's selected theme colour (Ark orange default, preset accents, Material You wallpaper
 * colour, or any custom hue) and theme mode (System / Light / Dark) to a matching adaptive launcher
 * `<activity-alias>` and persists the app night mode with [UiModeManager] (Android 12+) so both the
 * app drawer icon and the cold-start system splash screen immediately reflect the user's selected
 * colour and white/black background without flashing the default colour first.
 */
object AppIcons {

    enum class IconColor(val key: String, val hueCenter: Float) {
        ORANGE("Orange", 25f),
        AMBER("Amber", 46f),
        GREEN("Green", 124f),
        TEAL("Teal", 174f),
        BLUE("Blue", 222f),
        PURPLE("Purple", 286f),
        ROSE("Rose", 332f),
        RED("Red", 2f),
        MONO("Mono", -1f),
    }

    enum class IconStyle(val id: Int, val labelKey: String, val aliasName: String?) {
        THEME(0, "Theme", null),
        ORIGINAL(1, "Original", "dev.vis.ark.LauncherStyleOriginal"),
        LIGHT(2, "Light", "dev.vis.ark.LauncherStyleLight"),
        DARK(3, "Dark", "dev.vis.ark.LauncherStyleDark"),
        PRIDE(4, "Pride", "dev.vis.ark.LauncherStylePride"),
        BLOSSOM(5, "Blossom", "dev.vis.ark.LauncherStyleBlossom"),
        SUNSET(6, "Sunset", "dev.vis.ark.LauncherStyleSunset"),
        AURORA(7, "Aurora", "dev.vis.ark.LauncherStyleAurora"),
        GOLD(8, "Gold", "dev.vis.ark.LauncherStyleGold"),
    }

    const val STYLE_COUNT = 9

    const val DEFAULT_ALIAS = "dev.vis.ark.LauncherOrangeSystem"

    private val modeSuffixes = listOf("System", "Light", "Dark")

    /** The 27 theme-following aliases (9 colour families × System / Light / Dark). */
    val allAliases: List<String> = IconColor.entries.flatMap { color ->
        modeSuffixes.map { mode -> "dev.vis.ark.Launcher${color.key}$mode" }
    }

    /** The 8 static styled launcher aliases (Original, Light, Dark, Pride, Blossom, Sunset, Aurora, Gold). */
    val staticStyleAliases: List<String> = IconStyle.entries.mapNotNull { it.aliasName }

    /** All 35 launcher aliases managed in AndroidManifest.xml (27 theme + 8 static styles). */
    val allLauncherAliases: List<String> = allAliases + staticStyleAliases

    private var lastSyncedNightMode: Int = Int.MIN_VALUE
    private var lastSyncedSplashTheme: Int = 0

    fun iconStyle(style: Int): IconStyle =
        IconStyle.entries.getOrElse(style.coerceIn(0, STYLE_COUNT - 1)) { IconStyle.THEME }

    fun styleName(style: Int): String = iconStyle(style).labelKey.t

    /**
     * Persists the app's Light / Dark / System mode inside Android's [UiModeManager] (API 31+) so
     * the pre-process cold-start splash screen background immediately opens in pure white (Light)
     * or pure black (Dark) on the next launch.
     */
    fun syncSystemNightMode(context: Context, themeMode: Int) {
        if (Build.VERSION.SDK_INT < 31) return
        val desired = when (themeMode) {
            1 -> UiModeManager.MODE_NIGHT_NO
            2 -> UiModeManager.MODE_NIGHT_YES
            else -> UiModeManager.MODE_NIGHT_AUTO
        }
        if (lastSyncedNightMode == desired) return
        lastSyncedNightMode = desired
        runCatching {
            val umm = context.applicationContext.getSystemService(UiModeManager::class.java)
            umm?.setApplicationNightMode(desired)
        }
    }

    /**
     * Persists the colour-matched animated splash theme with Android 13+ (API 33+) so every cold
     * launch plays the native self-drawing splash in the user's selected accent colour and
     * Light/Dark/System mode. Android 12 gracefully uses the default Orange animated splash.
     */
    fun syncSplashScreenTheme(
        context: Context,
        accent: Int,
        dynamicColor: Boolean,
        themeMode: Int,
        primaryArgb: Int = 0,
        style: Int = 0,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val themeRes = splashThemeResForStyle(style, accent, dynamicColor, themeMode, primaryArgb)
        if (lastSyncedSplashTheme == themeRes) return
        val activity = findActivity(context) ?: return
        runCatching {
            activity.splashScreen.setSplashScreenTheme(themeRes)
            lastSyncedSplashTheme = themeRes
        }
    }

    private tailrec fun findActivity(context: Context): Activity? = when (context) {
        is Activity -> context
        is ContextWrapper -> findActivity(context.baseContext)
        else -> null
    }

    /** Resolves the closest icon colour family for the active Ark theme settings (default: Orange). */
    fun resolveIconColor(accent: Int, dynamicColor: Boolean, primaryArgb: Int = 0): IconColor {
        if (accent != 0) {
            return when (accent) {
                0xFFEF6C00.toInt() -> IconColor.ORANGE
                0xFF3F6FD8.toInt() -> IconColor.BLUE
                0xFF00897B.toInt() -> IconColor.TEAL
                0xFF43A047.toInt() -> IconColor.GREEN
                0xFFF9A825.toInt() -> IconColor.AMBER
                0xFFE53935.toInt() -> IconColor.RED
                0xFF8E24AA.toInt() -> IconColor.PURPLE
                0xFF8E3F63.toInt() -> IconColor.ROSE
                ARK_MONOCHROME_BLACK -> IconColor.MONO
                else -> if (SchemeGen.isMonochromeSeed(accent)) IconColor.MONO else nearestColorByHue(accent)
            }
        }
        if (dynamicColor && primaryArgb != 0) {
            return if (SchemeGen.isMonochromeSeed(primaryArgb)) IconColor.MONO else nearestColorByHue(primaryArgb)
        }
        return IconColor.ORANGE
    }

    /** Returns the fully qualified `<activity-alias>` class name for [color] and [themeMode] (0=System, 1=Light, 2=Dark). */
    fun resolveAliasClassName(color: IconColor, themeMode: Int): String {
        val modeSuffix = when (themeMode) {
            1 -> "Light"
            2 -> "Dark"
            else -> "System"
        }
        return "dev.vis.ark.Launcher${color.key}$modeSuffix"
    }

    /** Convenience overload resolving the target `<activity-alias>` directly from theme settings. */
    fun resolveAliasClassName(
        accent: Int,
        dynamicColor: Boolean,
        themeMode: Int,
        primaryArgb: Int = 0,
    ): String = resolveAliasClassName(resolveIconColor(accent, dynamicColor, primaryArgb), themeMode)

    /** Resolves the target `<activity-alias>` respecting the user's selected [style] (`0` = Theme, `1..8` = static style). */
    fun resolveAliasClassNameForStyle(
        style: Int,
        accent: Int,
        dynamicColor: Boolean,
        themeMode: Int,
        primaryArgb: Int = 0,
    ): String = iconStyle(style).aliasName ?: resolveAliasClassName(accent, dynamicColor, themeMode, primaryArgb)

    /** Returns the adaptive icon mipmap resource ID for a static style, or the theme-matched icon for `Theme`. */
    fun styleMipmapRes(
        style: Int,
        accent: Int,
        dynamicColor: Boolean,
        themeMode: Int,
        primaryArgb: Int = 0,
    ): Int = when (iconStyle(style)) {
        IconStyle.THEME -> iconMipmapRes(resolveIconColor(accent, dynamicColor, primaryArgb), themeMode)
        IconStyle.ORIGINAL -> R.mipmap.ic_icon_original
        IconStyle.LIGHT -> R.mipmap.ic_icon_light
        IconStyle.DARK -> R.mipmap.ic_icon_dark
        IconStyle.PRIDE -> R.mipmap.ic_icon_pride
        IconStyle.BLOSSOM -> R.mipmap.ic_icon_blossom
        IconStyle.SUNSET -> R.mipmap.ic_icon_sunset
        IconStyle.AURORA -> R.mipmap.ic_icon_aurora
        IconStyle.GOLD -> R.mipmap.ic_icon_gold
    }

    /** Returns the mipmap resource ID matching the active icon theme (used for pinned shortcuts, etc.). */
    fun iconMipmapRes(color: IconColor, themeMode: Int): Int = when (color) {
        IconColor.ORANGE -> when (themeMode) {
            1 -> R.mipmap.ic_launcher_orange_light
            2 -> R.mipmap.ic_launcher_orange_dark
            else -> R.mipmap.ic_launcher
        }
        IconColor.ROSE -> when (themeMode) {
            1 -> R.mipmap.ic_launcher_rose_light
            2 -> R.mipmap.ic_launcher_rose_dark
            else -> R.mipmap.ic_launcher_rose
        }
        IconColor.BLUE -> when (themeMode) {
            1 -> R.mipmap.ic_launcher_blue_light
            2 -> R.mipmap.ic_launcher_blue_dark
            else -> R.mipmap.ic_launcher_blue
        }
        IconColor.TEAL -> when (themeMode) {
            1 -> R.mipmap.ic_launcher_teal_light
            2 -> R.mipmap.ic_launcher_teal_dark
            else -> R.mipmap.ic_launcher_teal
        }
        IconColor.GREEN -> when (themeMode) {
            1 -> R.mipmap.ic_launcher_green_light
            2 -> R.mipmap.ic_launcher_green_dark
            else -> R.mipmap.ic_launcher_green
        }
        IconColor.AMBER -> when (themeMode) {
            1 -> R.mipmap.ic_launcher_amber_light
            2 -> R.mipmap.ic_launcher_amber_dark
            else -> R.mipmap.ic_launcher_amber
        }
        IconColor.RED -> when (themeMode) {
            1 -> R.mipmap.ic_launcher_red_light
            2 -> R.mipmap.ic_launcher_red_dark
            else -> R.mipmap.ic_launcher_red
        }
        IconColor.PURPLE -> when (themeMode) {
            1 -> R.mipmap.ic_launcher_purple_light
            2 -> R.mipmap.ic_launcher_purple_dark
            else -> R.mipmap.ic_launcher_purple
        }
        IconColor.MONO -> when (themeMode) {
            1 -> R.mipmap.ic_launcher_mono_light
            2 -> R.mipmap.ic_launcher_mono_dark
            else -> R.mipmap.ic_launcher_mono
        }
    }

    /** Returns the native animated splash style matching [color] and [themeMode]. */
    fun splashThemeRes(color: IconColor, themeMode: Int): Int = when (color) {
        IconColor.ORANGE -> when (themeMode) {
            1 -> R.style.Theme_Ark_Splash_Orange_Light
            2 -> R.style.Theme_Ark_Splash_Orange_Dark
            else -> R.style.Theme_Ark_Splash_Orange
        }
        IconColor.BLUE -> when (themeMode) {
            1 -> R.style.Theme_Ark_Splash_Blue_Light
            2 -> R.style.Theme_Ark_Splash_Blue_Dark
            else -> R.style.Theme_Ark_Splash_Blue
        }
        IconColor.TEAL -> when (themeMode) {
            1 -> R.style.Theme_Ark_Splash_Teal_Light
            2 -> R.style.Theme_Ark_Splash_Teal_Dark
            else -> R.style.Theme_Ark_Splash_Teal
        }
        IconColor.GREEN -> when (themeMode) {
            1 -> R.style.Theme_Ark_Splash_Green_Light
            2 -> R.style.Theme_Ark_Splash_Green_Dark
            else -> R.style.Theme_Ark_Splash_Green
        }
        IconColor.AMBER -> when (themeMode) {
            1 -> R.style.Theme_Ark_Splash_Amber_Light
            2 -> R.style.Theme_Ark_Splash_Amber_Dark
            else -> R.style.Theme_Ark_Splash_Amber
        }
        IconColor.RED -> when (themeMode) {
            1 -> R.style.Theme_Ark_Splash_Red_Light
            2 -> R.style.Theme_Ark_Splash_Red_Dark
            else -> R.style.Theme_Ark_Splash_Red
        }
        IconColor.PURPLE -> when (themeMode) {
            1 -> R.style.Theme_Ark_Splash_Purple_Light
            2 -> R.style.Theme_Ark_Splash_Purple_Dark
            else -> R.style.Theme_Ark_Splash_Purple
        }
        IconColor.ROSE -> when (themeMode) {
            1 -> R.style.Theme_Ark_Splash_Rose_Light
            2 -> R.style.Theme_Ark_Splash_Rose_Dark
            else -> R.style.Theme_Ark_Splash_Rose
        }
        IconColor.MONO -> when (themeMode) {
            1 -> R.style.Theme_Ark_Splash_Mono_Light
            2 -> R.style.Theme_Ark_Splash_Mono_Dark
            else -> R.style.Theme_Ark_Splash_Mono
        }
    }

    /** Convenience overload resolving the animated splash style directly from theme settings. */
    fun splashThemeRes(
        accent: Int,
        dynamicColor: Boolean,
        themeMode: Int,
        primaryArgb: Int = 0,
    ): Int = splashThemeRes(resolveIconColor(accent, dynamicColor, primaryArgb), themeMode)

    /** Resolves the animated splash theme matching the user's selected icon [style]. */
    fun splashThemeResForStyle(
        style: Int,
        accent: Int,
        dynamicColor: Boolean,
        themeMode: Int,
        primaryArgb: Int = 0,
    ): Int = when (iconStyle(style)) {
        IconStyle.THEME -> splashThemeRes(accent, dynamicColor, themeMode, primaryArgb)
        IconStyle.ORIGINAL -> splashThemeRes(IconColor.ORANGE, themeMode)
        IconStyle.LIGHT -> R.style.Theme_Ark_Splash_Style_Light
        IconStyle.DARK -> R.style.Theme_Ark_Splash_Style_Dark
        IconStyle.PRIDE -> R.style.Theme_Ark_Splash_Style_Pride
        IconStyle.BLOSSOM -> R.style.Theme_Ark_Splash_Style_Blossom
        IconStyle.SUNSET -> R.style.Theme_Ark_Splash_Style_Sunset
        IconStyle.AURORA -> R.style.Theme_Ark_Splash_Style_Aurora
        IconStyle.GOLD -> R.style.Theme_Ark_Splash_Style_Gold
    }

    /** Returns true when the desired launcher alias for the theme differs from [activeAlias]. */
    internal fun isAliasChangeRequired(
        activeAlias: String,
        accent: Int,
        dynamicColor: Boolean,
        themeMode: Int,
        primaryArgb: Int = 0,
    ): Boolean = activeAlias != resolveAliasClassName(accent, dynamicColor, themeMode, primaryArgb)

    /** Returns the currently active launcher `<activity-alias>` class name registered with Android. */
    fun currentEnabledAlias(context: Context): String {
        val appCtx = context.applicationContext
        val pm = appCtx.packageManager
        val pkg = appCtx.packageName
        return allLauncherAliases.firstOrNull { alias ->
            runCatching {
                pm.getComponentEnabledSetting(ComponentName(pkg, alias)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            }.getOrDefault(false)
        } ?: allLauncherAliases.firstOrNull { alias ->
            runCatching {
                isAliasEffectivelyEnabled(pm, ComponentName(pkg, alias), alias)
            }.getOrDefault(false)
        } ?: DEFAULT_ALIAS
    }

    /**
     * Enables [targetAlias] without disabling the currently running alias so Android does not close
     * the live process before [RestartActivity] takes over.
     */
    fun enableTargetAlias(context: Context, targetAlias: String) {
        applyAliasComponents(context, targetAlias, disableStale = false)
    }

    /**
     * Enables [targetAlias] and disables every other launcher `<activity-alias>`. Call only after
     * the old main task/process has exited (e.g. from `:restart`) so Android won't kill the caller.
     */
    fun finalizeTargetAlias(context: Context, targetAlias: String) {
        applyAliasComponents(context, targetAlias, disableStale = true)
    }

    /**
     * Switches the active launcher `<activity-alias>` only if it differs from the currently active one.
     * Enables the target alias before disabling old ones with `DONT_KILL_APP` so the launcher never
     * loses track of the app entry. Safe to call off the main thread.
     */
    fun sync(
        context: Context,
        accent: Int,
        dynamicColor: Boolean,
        themeMode: Int,
        primaryArgb: Int = 0,
    ) {
        val target = resolveAliasClassName(accent, dynamicColor, themeMode, primaryArgb)
        applyAliasComponents(context, target, disableStale = true)
    }

    private fun applyAliasComponents(
        context: Context,
        target: String,
        disableStale: Boolean,
    ) {
        val appCtx = context.applicationContext
        val pm = appCtx.packageManager
        val pkg = appCtx.packageName

        runCatching {
            val targetCn = ComponentName(pkg, target)
            val targetEnabled = isAliasEffectivelyEnabled(pm, targetCn, target)
            val staleEnabled = if (disableStale) {
                allLauncherAliases.filter { alias ->
                    alias != target && isAliasEffectivelyEnabled(pm, ComponentName(pkg, alias), alias)
                }
            } else {
                emptyList()
            }
            if (targetEnabled && staleEnabled.isEmpty()) return

            if (!targetEnabled) {
                pm.setComponentEnabledSetting(
                    targetCn,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
            for (alias in staleEnabled) {
                pm.setComponentEnabledSetting(
                    ComponentName(pkg, alias),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
        }
    }

    /**
     * Re-points pinned home-screen shortcuts to [targetAlias] so launchers don't drop them when the
     * previous alias is disabled, and updates site shortcuts (`site-*`) to wear the active icon.
     */
    fun repointPinnedShortcuts(context: Context, targetAlias: String, iconRes: Int = 0) {
        runCatching {
            val sm = context.applicationContext.getSystemService(android.content.pm.ShortcutManager::class.java) ?: return
            val pkg = context.packageName
            val entryCn = ComponentName(pkg, targetAlias)
            val updated = sm.pinnedShortcuts.map { shortcut ->
                android.content.pm.ShortcutInfo.Builder(context, shortcut.id)
                    .setActivity(entryCn)
                    .apply {
                        val intent = shortcut.intent
                        if (intent != null && intent.component?.className in allLauncherAliases) {
                            setIntent(android.content.Intent(intent).setClass(context, dev.vis.ark.MainActivity::class.java))
                        }
                        if (iconRes != 0 && shortcut.id.startsWith("site-")) {
                            setIcon(android.graphics.drawable.Icon.createWithResource(context, iconRes))
                        }
                    }
                    .build()
            }
            if (updated.isNotEmpty()) sm.updateShortcuts(updated)
        }
    }

    private fun isAliasEffectivelyEnabled(pm: PackageManager, cn: ComponentName, aliasName: String): Boolean {
        return when (pm.getComponentEnabledSetting(cn)) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> false
            else -> aliasName == DEFAULT_ALIAS
        }
    }

    /** Pure-Kotlin RGB->HSL hue matcher so unit tests can verify hue mapping without Android stubs. */
    internal fun nearestColorByHue(argb: Int): IconColor {
        val r = ((argb shr 16) and 0xFF) / 255f
        val g = ((argb shr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val delta = maxC - minC
        if (delta < 0.04f) return IconColor.ORANGE
        var hue = when (maxC) {
            r -> 60f * (((g - b) / delta) % 6f)
            g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }
        if (hue < 0f) hue += 360f
        return IconColor.entries.filter { it != IconColor.MONO }.minBy { circularDistance(hue, it.hueCenter) }
    }

    private fun circularDistance(a: Float, b: Float): Float {
        val d = abs(a - b) % 360f
        return if (d > 180f) 360f - d else d
    }
}
