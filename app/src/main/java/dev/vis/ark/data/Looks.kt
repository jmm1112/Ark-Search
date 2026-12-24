/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package dev.vis.ark.data

import androidx.compose.runtime.mutableStateMapOf
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * How one site should look (Customize site). The field names, defaults and limits of [toJson] come from Zen Browser
 * (https://github.com/zen-browser/desktop, MPL 2.0) by way of the restyle code of meowarex
 * (https://git.cafe/meowarex), so a look can be passed between browsers that use the format.
 */
data class Look(
    val active: Boolean = true,
    /** Where the colour sits on the wheel, in degrees; its hue is 100 further on. */
    val angle: Float = 131.61f,
    /** How far round from the first colour the second one is: dark parts of a page lean to one, light parts to the other. */
    val delta: Float = 55f,
    val brightness: Float = 0.5f,
    val saturation: Float = 0.5f,
    /** The less of this, the stronger the tint. */
    val contrast: Float = 0.75f,
    val tint: Boolean = false,
    val invert: Boolean = false,
    /** The site in Ark's own colours; [strength] and [colours] (how much of its other colours stays) belong to it. */
    val match: Boolean = false,
    val strength: Float = 1f,
    val colours: Float = 1f,
    /** A key of [FONTS]; "" follows [match]. */
    val font: String = "",
    val letters: String = "",
    val focus: List<String> = emptyList(),
    val css: String = "",
) {
    val hue get() = ((angle + 100f) % 360f + 360f) % 360f
    val plain get() = copy(active = true) == Look()
    val recolours get() = active && (match || tint || invert)

    /** The colour picked for the tint, as the page gets it. */
    val colour: Int get() {
        val s = 1f - saturation; val l = 0.1f + 0.9f * brightness
        val a = s * min(l, 1 - l)
        fun f(n: Float): Int { val k = (n + hue / 30f) % 12f; return Math.round(255 * (l - a * max(-1f, minOf(k - 3, 9 - k, 1f)))) }
        return (0xFF shl 24) or (f(0f) shl 16) or (f(8f) shl 8) or f(4f)
    }

    /** The picked colour for light and dark parts alike: choosing orange gives orange. */
    fun withColour(argb: Int): Look {
        val r = (argb shr 16 and 255) / 255f; val g = (argb shr 8 and 255) / 255f; val b = (argb and 255) / 255f
        val hi = maxOf(r, g, b); val lo = minOf(r, g, b); val d = hi - lo; val l = (hi + lo) / 2
        val h = when { d == 0f -> hue; hi == r -> 60 * (((g - b) / d) % 6); hi == g -> 60 * ((b - r) / d + 2); else -> 60 * ((r - g) / d + 4) }
        val s = if (d == 0f) 0f else d / (1 - abs(2 * l - 1))
        return copy(
            angle = ((h - 100f) % 360f + 360f) % 360f,
            saturation = (1 - s).coerceIn(0f, 1f),
            brightness = ((l - 0.1f) / 0.9f).coerceIn(0f, 1f),
            delta = 0f,
            tint = true,
            match = false,
        )
    }

    fun toJson(): JSONObject = JSONObject()
        .put("active", active).put("dotAngleDeg", angle.toDouble()).put("secondaryDotAngleDegDelta", delta.toDouble())
        .put("brightness", brightness.toDouble()).put("saturation", saturation.toDouble()).put("contrast", contrast.toDouble())
        .put("enableColor", tint).put("smartInvert", invert).put("fontFamily", font).put("textCaseOverride", letters.ifEmpty { "none" })
        .put("focusSelectors", JSONArray(focus)).put("customCSS", css).put("changeWasMade", true)
        .also { if (match) it.put("match", JSONObject().put("strength", strength.toDouble()).put("colours", colours.toDouble())) }

    companion object {
        val FONTS = listOf("", "site", "ark", "system", "lexend", "dyslexic", "serif", "mono")
        val LETTERS = listOf("", "uppercase", "lowercase", "capitalize")

        /** A selector that can't break out of the rule it is put in. */
        fun safe(s: String) = s.length in 1..1000 && s.none { it in "{};<\\\n\r" || it == '/' }

        /** Reads a look someone may have passed on: whatever isn't as it should be falls back to the default. */
        fun fromJson(o: JSONObject): Look {
            fun num(k: String, d: Float, lo: Float = 0f, hi: Float = 1f, from: JSONObject = o) =
                from.optDouble(k, d.toDouble()).toFloat().let { if (it.isFinite()) it.coerceIn(lo, hi) else d }
            fun turn(k: String, d: Float) =
                o.optDouble(k, d.toDouble()).toFloat().let { if (it.isFinite()) (it % 360f + 360f) % 360f else d }
            val m = o.optJSONObject("match")
            val focus = o.optJSONArray("focusSelectors")
            return Look(
                active = o.optBoolean("active", true),
                angle = turn("dotAngleDeg", 131.61f),
                delta = turn("secondaryDotAngleDegDelta", 55f),
                brightness = num("brightness", 0.5f),
                saturation = num("saturation", 0.5f),
                contrast = num("contrast", 0.75f, 0.05f, 0.9f),
                tint = o.optBoolean("enableColor"),
                invert = o.optBoolean("smartInvert"),
                match = m != null,
                strength = m?.let { num("strength", 1f, from = it) } ?: 1f,
                colours = m?.let { num("colours", 1f, from = it) } ?: 1f,
                font = o.optString("fontFamily").takeIf { it in FONTS } ?: "",
                letters = o.optString("textCaseOverride").takeIf { it in LETTERS } ?: "",
                focus = if (focus == null) emptyList() else (0 until focus.length()).map { focus.optString(it) }.filter(::safe).take(20),
                css = o.optString("customCSS").take(100_000),
            )
        }
    }
}

/** The looks of every customised site, by host without "www.". A site in here goes its own way, whatever all websites get. */
object Looks {
    private val map = mutableStateMapOf<String, Look>()
    private var loaded = false

    val all: Map<String, Look> get() { load(); return map }
    fun of(host: String): Look? { load(); return map[host] }

    private fun load() {
        if (loaded) return
        loaded = true
        map.clear()
        val o = runCatching { JSONObject(Prefs.siteLooks) }.getOrNull() ?: return
        o.keys().forEach { h -> o.optJSONObject(h)?.let { map[h] = Look.fromJson(it) } }
    }

    /** Re-reads stored site looks after an incoming Local Sync or backup merge. */
    fun reload() {
        loaded = false
        load()
    }

    private fun save() {
        Prefs.siteLooks = JSONObject().also { o -> map.forEach { (h, l) -> o.put(h, l.toJson()) } }.toString()
    }

    fun set(host: String, look: Look?) {
        load()
        if (host.isBlank()) return
        if (look == null) {
            val had = map.remove(host) != null
            Prefs.removeSiteLookMeta(host)
            save()
            if (had) dev.vis.ark.sync.LocalSync.siteLookRemoved(host)
        } else {
            map[host] = look
            Prefs.touchSiteLook(host)
            save()
        }
    }

    fun forget(keep: (String) -> Boolean) {
        load()
        val gone = map.keys.filter { !keep(it) }
        if (gone.isNotEmpty()) {
            gone.forEach {
                map.remove(it)
                Prefs.removeSiteLookMeta(it)
            }
            save()
        }
    }
}
