package dev.vis.ark.browser

import java.net.URLEncoder
import java.util.Locale

/**
 * A selectable language in Ark's Translate sheet.
 *
 * When [onDeviceCode] is non-null, Firefox's built-in GeckoView translation engine can translate
 * this language completely on-device (offline and private). When null, selecting this language uses
 * the web translator seamlessly.
 */
data class TranslateLanguage(
    val code: String,
    val englishName: String,
    val nativeName: String,
    val onDeviceCode: String? = null,
) {
    val isOnDevice: Boolean get() = onDeviceCode != null

    /** Concise label shown in pills and snackbars (e.g. "Odia (Oriya)"). */
    val displayName: String get() = englishName
}

/**
 * Pure catalog and resolution helpers for Ark's expanded Translate sheet (115+ languages, combining
 * Firefox's private on-device translation models with full web-translator language coverage).
 */
object TranslateLanguages {

    /** Curated 115+ language catalog covering all major global & Indian languages. */
    val CATALOG: List<TranslateLanguage> = listOf(
        TranslateLanguage("af", "Afrikaans", "Afrikaans"),
        TranslateLanguage("sq", "Albanian", "Shqip"),
        TranslateLanguage("am", "Amharic", "አማርኛ"),
        TranslateLanguage("ar", "Arabic", "العربية"),
        TranslateLanguage("hy", "Armenian", "Հայերեն"),
        TranslateLanguage("as", "Assamese", "অসমীয়া"),
        TranslateLanguage("az", "Azerbaijani", "Azərbaycan"),
        TranslateLanguage("eu", "Basque", "Euskara"),
        TranslateLanguage("be", "Belarusian", "Беларуская"),
        TranslateLanguage("bn", "Bengali", "বাংলা"),
        TranslateLanguage("bho", "Bhojpuri", "भोजपुरी"),
        TranslateLanguage("bs", "Bosnian", "Bosanski"),
        TranslateLanguage("bg", "Bulgarian", "Български"),
        TranslateLanguage("my", "Burmese", "မြန်မာ"),
        TranslateLanguage("yue", "Cantonese", "粵語"),
        TranslateLanguage("ca", "Catalan", "Català"),
        TranslateLanguage("ceb", "Cebuano", "Cebuano"),
        TranslateLanguage("zh-CN", "Chinese (Simplified)", "简体中文"),
        TranslateLanguage("zh-TW", "Chinese (Traditional)", "繁體中文"),
        TranslateLanguage("co", "Corsican", "Corsu"),
        TranslateLanguage("hr", "Croatian", "Hrvatski"),
        TranslateLanguage("cs", "Czech", "Čeština"),
        TranslateLanguage("da", "Danish", "Dansk"),
        TranslateLanguage("dv", "Dhivehi", "ދިވެހި"),
        TranslateLanguage("doi", "Dogri", "डोगरी"),
        TranslateLanguage("nl", "Dutch", "Nederlands"),
        TranslateLanguage("en", "English", "English"),
        TranslateLanguage("eo", "Esperanto", "Esperanto"),
        TranslateLanguage("et", "Estonian", "Eesti"),
        TranslateLanguage("tl", "Filipino (Tagalog)", "Filipino"),
        TranslateLanguage("fi", "Finnish", "Suomi"),
        TranslateLanguage("fr", "French", "Français"),
        TranslateLanguage("fy", "Frisian", "Frysk"),
        TranslateLanguage("gl", "Galician", "Galego"),
        TranslateLanguage("ka", "Georgian", "ქართული"),
        TranslateLanguage("de", "German", "Deutsch"),
        TranslateLanguage("el", "Greek", "Ελληνικά"),
        TranslateLanguage("gu", "Gujarati", "ગુજરાતી"),
        TranslateLanguage("ht", "Haitian Creole", "Kreyòl ayisyen"),
        TranslateLanguage("ha", "Hausa", "Hausa"),
        TranslateLanguage("haw", "Hawaiian", "ʻŌlelo Hawaiʻi"),
        TranslateLanguage("he", "Hebrew", "עברית"),
        TranslateLanguage("hi", "Hindi", "हिन्दी"),
        TranslateLanguage("hmn", "Hmong", "Hmoob"),
        TranslateLanguage("hu", "Hungarian", "Magyar"),
        TranslateLanguage("is", "Icelandic", "Íslenska"),
        TranslateLanguage("ig", "Igbo", "Igbo"),
        TranslateLanguage("id", "Indonesian", "Bahasa Indonesia"),
        TranslateLanguage("ga", "Irish", "Gaeilge"),
        TranslateLanguage("it", "Italian", "Italiano"),
        TranslateLanguage("ja", "Japanese", "日本語"),
        TranslateLanguage("jw", "Javanese", "Basa Jawa"),
        TranslateLanguage("kn", "Kannada", "ಕನ್ನಡ"),
        TranslateLanguage("kk", "Kazakh", "Қазақ"),
        TranslateLanguage("km", "Khmer", "ខ្មែរ"),
        TranslateLanguage("rw", "Kinyarwanda", "Ikinyarwanda"),
        TranslateLanguage("gom", "Konkani", "कोंकणी"),
        TranslateLanguage("ko", "Korean", "한국어"),
        TranslateLanguage("ku", "Kurdish", "Kurdî"),
        TranslateLanguage("ky", "Kyrgyz", "Кыргызча"),
        TranslateLanguage("lo", "Lao", "ລາວ"),
        TranslateLanguage("la", "Latin", "Latina"),
        TranslateLanguage("lv", "Latvian", "Latviešu"),
        TranslateLanguage("ln", "Lingala", "Lingála"),
        TranslateLanguage("lt", "Lithuanian", "Lietuvių"),
        TranslateLanguage("lb", "Luxembourgish", "Lëtzebuergesch"),
        TranslateLanguage("mk", "Macedonian", "Македонски"),
        TranslateLanguage("mai", "Maithili", "मैथिली"),
        TranslateLanguage("mg", "Malagasy", "Malagasy"),
        TranslateLanguage("ms", "Malay", "Bahasa Melayu"),
        TranslateLanguage("ml", "Malayalam", "മലയാളം"),
        TranslateLanguage("mt", "Maltese", "Malti"),
        TranslateLanguage("mni-Mtei", "Manipuri (Meiteilon)", "ꯃꯩꯇꯩꯂꯣꯟ"),
        TranslateLanguage("mi", "Maori", "Māori"),
        TranslateLanguage("mr", "Marathi", "मराठी"),
        TranslateLanguage("mn", "Mongolian", "Монгол"),
        TranslateLanguage("ne", "Nepali", "नेपाली"),
        TranslateLanguage("no", "Norwegian", "Norsk"),
        TranslateLanguage("ny", "Nyanja (Chichewa)", "Chichewa"),
        TranslateLanguage("or", "Odia (Oriya)", "ଓଡ଼ିଆ"),
        TranslateLanguage("om", "Oromo", "Afaan Oromoo"),
        TranslateLanguage("ps", "Pashto", "پښتو"),
        TranslateLanguage("fa", "Persian", "فارسی"),
        TranslateLanguage("pl", "Polish", "Polski"),
        TranslateLanguage("pt", "Portuguese", "Português"),
        TranslateLanguage("pa", "Punjabi", "ਪੰਜਾਬੀ"),
        TranslateLanguage("qu", "Quechua", "Runasimi"),
        TranslateLanguage("ro", "Romanian", "Română"),
        TranslateLanguage("ru", "Russian", "Русский"),
        TranslateLanguage("sm", "Samoan", "Gagana Samoa"),
        TranslateLanguage("sa", "Sanskrit", "संस्कृतम्"),
        TranslateLanguage("gd", "Scots Gaelic", "Gàidhlig"),
        TranslateLanguage("nso", "Sepedi", "Sepedi"),
        TranslateLanguage("sr", "Serbian", "Српски"),
        TranslateLanguage("st", "Sesotho", "Sesotho"),
        TranslateLanguage("sn", "Shona", "chiShona"),
        TranslateLanguage("sd", "Sindhi", "سنڌي"),
        TranslateLanguage("si", "Sinhala", "සිංහල"),
        TranslateLanguage("sk", "Slovak", "Slovenčina"),
        TranslateLanguage("sl", "Slovenian", "Slovenščina"),
        TranslateLanguage("so", "Somali", "Soomaali"),
        TranslateLanguage("es", "Spanish", "Español"),
        TranslateLanguage("su", "Sundanese", "Basa Sunda"),
        TranslateLanguage("sw", "Swahili", "Kiswahili"),
        TranslateLanguage("sv", "Swedish", "Svenska"),
        TranslateLanguage("tg", "Tajik", "Тоҷикӣ"),
        TranslateLanguage("ta", "Tamil", "தமிழ்"),
        TranslateLanguage("tt", "Tatar", "Татар"),
        TranslateLanguage("te", "Telugu", "తెలుగు"),
        TranslateLanguage("th", "Thai", "ไทย"),
        TranslateLanguage("ti", "Tigrinya", "ትግርኛ"),
        TranslateLanguage("ts", "Tsonga", "Xitsonga"),
        TranslateLanguage("tr", "Turkish", "Türkçe"),
        TranslateLanguage("tk", "Turkmen", "Türkmen"),
        TranslateLanguage("ak", "Twi", "Twi"),
        TranslateLanguage("uk", "Ukrainian", "Українська"),
        TranslateLanguage("ur", "Urdu", "اردو"),
        TranslateLanguage("ug", "Uyghur", "ئۇيغۇرچە"),
        TranslateLanguage("uz", "Uzbek", "Oʻzbek"),
        TranslateLanguage("vi", "Vietnamese", "Tiếng Việt"),
        TranslateLanguage("cy", "Welsh", "Cymraeg"),
        TranslateLanguage("xh", "Xhosa", "isiXhosa"),
        TranslateLanguage("yi", "Yiddish", "ייִדיש"),
        TranslateLanguage("yo", "Yoruba", "Yorùbá"),
        TranslateLanguage("zu", "Zulu", "isiZulu"),
    )

    private val catalogByCode: Map<String, TranslateLanguage> = CATALOG.associateBy { it.code }

    /**
     * Normalizes BCP-47 tags and legacy ISO aliases (e.g. `zh-Hans`, `zh-SG`, `ory`, `iw`, `nb`,
     * `fil`, `jv`, `hi-IN`) into the canonical code used in [CATALOG].
     */
    fun canonicalCode(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        val normalized = trimmed.replace('_', '-')
        val lower = normalized.lowercase(Locale.ROOT)
        return when {
            lower == "zh" || lower == "zh-cn" || lower == "zh-sg" || lower.startsWith("zh-hans") -> "zh-CN"
            lower == "zh-tw" || lower == "zh-hk" || lower == "zh-mo" || lower.startsWith("zh-hant") -> "zh-TW"
            lower == "ory" || lower.startsWith("ory-") -> "or"
            lower == "iw" || lower.startsWith("iw-") -> "he"
            lower == "nb" || lower == "nn" || lower.startsWith("nb-") || lower.startsWith("nn-") -> "no"
            lower == "fil" || lower.startsWith("fil-") -> "tl"
            lower == "jv" || lower.startsWith("jv-") -> "jw"
            lower == "mni" || lower.startsWith("mni-") -> "mni-Mtei"
            lower in catalogByCode.keys -> lower
            else -> {
                val base = lower.substringBefore('-')
                when (base) {
                    "ory" -> "or"
                    "iw" -> "he"
                    "nb", "nn" -> "no"
                    "fil" -> "tl"
                    "jv" -> "jw"
                    "mni" -> "mni-Mtei"
                    else -> base
                }
            }
        }
    }

    /**
     * Merges GeckoView's runtime on-device language list `(code, localizedDisplayName)` into
     * [CATALOG], preserving exact GeckoView codes for on-device translation while keeping every
     * additional catalog language selectable for web translation.
     */
    fun mergeWithOnDevice(
        onDevicePairs: List<Pair<String, String?>>,
    ): List<TranslateLanguage> {
        val onDeviceByCanonical = LinkedHashMap<String, Pair<String, String?>>()
        for ((rawCode, displayName) in onDevicePairs) {
            val canon = canonicalCode(rawCode)
            if (canon.isNotEmpty() && canon !in onDeviceByCanonical) {
                onDeviceByCanonical[canon] = rawCode to displayName
            }
        }

        val merged = CATALOG.map { entry ->
            val match = onDeviceByCanonical.remove(entry.code)
            if (match != null) {
                entry.copy(onDeviceCode = match.first)
            } else {
                entry
            }
        }.toMutableList()

        // Preserve any brand-new GeckoView on-device language not yet listed in CATALOG.
        for ((canon, pair) in onDeviceByCanonical) {
            val (rawCode, displayName) = pair
            val label = displayName?.takeIf { it.isNotBlank() }
                ?: Locale.forLanguageTag(rawCode).getDisplayLanguage(Locale.ENGLISH).takeIf { it.isNotBlank() }
                ?: rawCode
            merged += TranslateLanguage(
                code = canon,
                englishName = label,
                nativeName = label,
                onDeviceCode = rawCode,
            )
        }

        return merged.sortedBy { it.englishName.lowercase(Locale.ROOT) }
    }

    /**
     * Resolves the initial target language when opening the Translate sheet:
     * 1. Saved user preference (`Prefs.translateTarget`) if valid.
     * 2. Device/system language tag normalized to [CATALOG] (so Hindi/Odia/etc. users get their
     *    own language immediately instead of being forced back to English).
     * 3. English (`"en"`) fallback.
     */
    fun resolveInitialTarget(
        savedPref: String?,
        systemTag: String?,
        available: List<TranslateLanguage>,
    ): String {
        val codes = available.map { it.code }.toSet()
        val saved = canonicalCode(savedPref)
        if (saved.isNotEmpty() && saved in codes) return saved
        val sys = canonicalCode(systemTag)
        if (sys.isNotEmpty() && sys in codes) return sys
        return if ("en" in codes) "en" else available.firstOrNull()?.code ?: "en"
    }

    /**
     * Case-insensitive search across English name, native script name, and language code, ranking
     * exact/prefix matches ahead of substring matches.
     */
    fun filterLanguages(
        languages: List<TranslateLanguage>,
        query: String,
    ): List<TranslateLanguage> {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return languages
        return languages
            .mapNotNull { lang ->
                val en = lang.englishName.lowercase(Locale.ROOT)
                val nat = lang.nativeName.lowercase(Locale.ROOT)
                val code = lang.code.lowercase(Locale.ROOT)
                val rank = when {
                    code == q || en == q || nat == q -> 0
                    en.startsWith(q) || nat.startsWith(q) || code.startsWith(q) -> 1
                    en.contains(q) || nat.contains(q) || code.contains(q) -> 2
                    else -> return@mapNotNull null
                }
                rank to lang
            }
            .sortedWith(compareBy<Pair<Int, TranslateLanguage>>({ it.first }, { !it.second.isOnDevice }, { it.second.englishName.lowercase(Locale.ROOT) }))
            .map { it.second }
    }

    /**
     * Returns true when the selected source + target pair can run privately via Firefox's
     * on-device translation engine, or false when the web translator should be used.
     */
    fun canTranslateOnDevice(
        manualFromCode: String?,
        detectedFromCode: String?,
        target: TranslateLanguage?,
        onDeviceFromCodes: Set<String>,
    ): Boolean {
        if (target == null || !target.isOnDevice) return false
        val effectiveFrom = manualFromCode?.takeIf { it.isNotBlank() } ?: detectedFromCode?.takeIf { it.isNotBlank() }
        if (effectiveFrom == null || onDeviceFromCodes.isEmpty()) return true
        val canonFrom = canonicalCode(effectiveFrom)
        return onDeviceFromCodes.any { canonicalCode(it) == canonFrom }
    }

    /** Finds the exact GeckoView `from` code for an effective source tag, or falls back to the raw tag. */
    fun resolveOnDeviceFromCode(
        manualFromCode: String?,
        detectedFromCode: String?,
        onDeviceFromCodes: Set<String>,
    ): String {
        val raw = manualFromCode?.takeIf { it.isNotBlank() } ?: detectedFromCode?.takeIf { it.isNotBlank() } ?: ""
        if (raw.isEmpty()) return ""
        val canon = canonicalCode(raw)
        return onDeviceFromCodes.firstOrNull { canonicalCode(it) == canon } ?: raw
    }

    /** Looks up a user-friendly display name for any raw/canonical language code. */
    fun displayNameFor(code: String?, available: List<TranslateLanguage> = CATALOG): String? {
        if (code.isNullOrBlank()) return null
        val canon = canonicalCode(code)
        available.firstOrNull { it.code == canon || it.onDeviceCode.equals(code, ignoreCase = true) }
            ?.let { return it.displayName }
        catalogByCode[canon]?.let { return it.displayName }
        return Locale.forLanguageTag(code).displayLanguage.takeIf { it.isNotBlank() && !it.equals(code, ignoreCase = true) }
            ?: code
    }

    /** Builds a Google Translate web URL honoring optional manual source language and target language. */
    fun buildWebTranslateUrl(
        pageUrl: String,
        manualFromCode: String?,
        targetCode: String,
    ): String {
        val sl = manualFromCode?.takeIf { it.isNotBlank() }?.let { canonicalCode(it) }?.ifBlank { "auto" } ?: "auto"
        val tl = canonicalCode(targetCode).ifBlank { "en" }
        val encodedUrl = URLEncoder.encode(pageUrl, "UTF-8")
        return "https://translate.google.com/translate?sl=$sl&tl=$tl&u=$encodedUrl"
    }
}
