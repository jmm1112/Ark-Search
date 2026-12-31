package dev.vis.ark.security

import dev.vis.ark.data.Vault
import java.security.SecureRandom
import kotlin.math.log2

/**
 * On-device password generator and offline password health auditor.
 * Everything runs locally using [SecureRandom]; passwords never leave the device.
 */
object PasswordHealth {
    enum class Issue { SHORT, COMMON, WEAK_VARIETY, REUSED }

    data class Strength(val score0to100: Int, val label: String, val entropyBits: Double)

    data class AuditReport(
        val issuesByGuid: Map<String, Set<Issue>>,
        val weakGuids: Set<String>,
        val reusedGuids: Set<String>,
        val totalChecked: Int,
        val score0to100: Int,
    ) {
        val healthy: Boolean get() = weakGuids.isEmpty() && reusedGuids.isEmpty()
    }

    data class GeneratorOptions(
        val length: Int = 20,
        val uppercase: Boolean = true,
        val lowercase: Boolean = true,
        val digits: Boolean = true,
        val symbols: Boolean = true,
        val avoidAmbiguous: Boolean = false,
        val passphrase: Boolean = false,
        val wordCount: Int = 4,
        val separator: String = "-",
        val capitalizeWords: Boolean = true,
        val addNumber: Boolean = true,
        val addSymbol: Boolean = false,
        val pinMode: Boolean = false,
        val pinLength: Int = 6,
    )

    private val rng = SecureRandom()

    private const val UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private const val LOWER = "abcdefghijklmnopqrstuvwxyz"
    private const val DIGITS = "0123456789"
    private const val SYMBOLS = "!@#\$%^&*()-_=+[]{};:,.?"
    private const val PASSPHRASE_SYMBOLS = "!@#\$%^&*?"
    private val AMBIGUOUS = setOf('0', 'O', 'o', '1', 'l', 'I', '|')

    private val COMMON_PASSWORDS = setOf(
        "password", "password1", "password123", "123456", "1234567", "12345678", "123456789", "1234567890",
        "qwerty", "qwerty123", "abc123", "111111", "000000", "letmein", "welcome", "admin", "admin123",
        "iloveyou", "monkey", "dragon", "sunshine", "princess", "football", "baseball", "superman",
        "master", "shadow", "ashley", "michael", "charlie", "trustno1", "passw0rd", "p@ssw0rd",
        "qwertyuiop", "asdfghjkl", "zxcvbnm", "123123", "654321", "123qwe", "starwars", "ninja",
        "test", "test123", "changeme", "default", "secret", "login", "root", "user", "guest",
    )

    private val WORDS = arrayOf(
        "amber", "anchor", "apple", "apron", "atlas", "autumn", "badge", "bamboo", "beacon", "berry",
        "birch", "bison", "bloom", "boulder", "breeze", "bridge", "brook", "cactus", "canyon", "carbon",
        "cedar", "chalk", "cinder", "cipher", "citrus", "cliff", "cloud", "clover", "cobalt", "comet",
        "coral", "cosmic", "cotton", "crane", "creek", "crest", "crisp", "crystal", "daisy", "dawn",
        "delta", "desert", "drift", "dune", "eagle", "ember", "falcon", "feather", "fern", "field",
        "finch", "fjord", "flame", "flint", "flora", "forest", "fossil", "frost", "garden", "garnet",
        "glacier", "glen", "grain", "granite", "grove", "harbor", "hazel", "hearth", "heron", "horizon",
        "indigo", "island", "ivory", "jasper", "juniper", "kayak", "kettle", "lantern", "larch", "laurel",
        "lemon", "lichen", "linden", "lotus", "lunar", "maple", "marble", "meadow", "melon", "mesa",
        "mint", "mist", "moss", "nebula", "nectar", "nimbus", "north", "nutmeg", "oasis", "ocean",
        "olive", "onyx", "opal", "orbit", "orchid", "otter", "paddle", "pebble", "pepper", "petal",
        "pine", "planet", "plume", "pollen", "poplar", "prairie", "prism", "quartz", "raven", "reef",
        "ridge", "ripple", "river", "robin", "saddle", "saffron", "sage", "salmon", "satin", "scarf",
        "scout", "sequoia", "shadow", "shell", "shimmer", "sierra", "signal", "silver", "slate", "solar",
        "spark", "spruce", "star", "stone", "storm", "stream", "summit", "sunset", "swift", "tango",
        "thistle", "thrush", "thunder", "timber", "topaz", "trail", "tulip", "tundra", "umber", "valley",
        "velvet", "verge", "vesper", "violet", "walnut", "wave", "willow", "window", "winter", "wren",
        "yarrow", "zenith", "zephyr", "zinnia",
    )

    fun generate(options: GeneratorOptions = GeneratorOptions(), random: SecureRandom = rng): String {
        if (options.pinMode) {
            val len = options.pinLength.coerceIn(4, 12)
            return buildString(len) {
                repeat(len) { append(DIGITS[random.nextInt(DIGITS.length)]) }
            }
        }

        if (options.passphrase) {
            val count = options.wordCount.coerceIn(3, 8)
            val sep = options.separator.ifEmpty { "-" }
            val parts = MutableList(count) {
                val w = WORDS[random.nextInt(WORDS.size)]
                if (options.capitalizeWords) w.replaceFirstChar { it.uppercaseChar() } else w
            }
            if (options.addNumber) {
                val idx = random.nextInt(parts.size)
                parts[idx] = parts[idx] + random.nextInt(100)
            }
            if (options.addSymbol) {
                val idx = random.nextInt(parts.size)
                parts[idx] = parts[idx] + PASSPHRASE_SYMBOLS[random.nextInt(PASSPHRASE_SYMBOLS.length)]
            }
            return parts.joinToString(sep)
        }

        val len = options.length.coerceIn(8, 64)
        fun filter(src: String) = if (options.avoidAmbiguous) src.filter { it !in AMBIGUOUS } else src

        val pools = mutableListOf<String>()
        if (options.uppercase) pools += filter(UPPER)
        if (options.lowercase) pools += filter(LOWER)
        if (options.digits) pools += filter(DIGITS)
        if (options.symbols) pools += filter(SYMBOLS)
        val activePools = pools.filter { it.isNotEmpty() }.ifEmpty { listOf(filter(LOWER), filter(DIGITS)) }
        val all = activePools.joinToString("")

        val chars = ArrayList<Char>(len)
        // Guarantee at least one char from each selected pool.
        for (p in activePools) {
            if (chars.size < len) chars += p[random.nextInt(p.length)]
        }
        while (chars.size < len) {
            chars += all[random.nextInt(all.length)]
        }
        // Fisher-Yates shuffle with SecureRandom.
        for (i in chars.lastIndex downTo 1) {
            val j = random.nextInt(i + 1)
            val tmp = chars[i]
            chars[i] = chars[j]
            chars[j] = tmp
        }
        return String(chars.toCharArray())
    }

    /** Plain-language estimate of offline brute-force time at ~10 billion guesses/second. */
    fun estimateCrackTime(entropyBits: Double): String {
        if (entropyBits <= 1.0) return "Instant"
        val log10Seconds = entropyBits * 0.30102999566 - 10.0
        return when {
            log10Seconds < 0.0 -> "Instant"
            log10Seconds < 1.78 -> "Seconds"
            log10Seconds < 3.56 -> "Minutes"
            log10Seconds < 4.94 -> "Hours"
            log10Seconds < 6.42 -> "Days"
            log10Seconds < 7.50 -> "Months"
            log10Seconds < 9.50 -> "Years"
            log10Seconds < 11.50 -> "Centuries"
            else -> "Millions of years"
        }
    }

    fun evaluateStrength(password: String): Strength {
        if (password.isEmpty()) return Strength(0, "Empty", 0.0)
        val lower = password.lowercase()
        var charset = 0
        if (password.any { it.isLowerCase() }) charset += 26
        if (password.any { it.isUpperCase() }) charset += 26
        if (password.any { it.isDigit() }) charset += 10
        if (password.any { !it.isLetterOrDigit() }) charset += 32
        val entropy = if (charset > 0) password.length * log2(charset.toDouble()) else 0.0
        val penalty = when {
            lower in COMMON_PASSWORDS -> 65
            hasSimpleSequence(lower) -> 22
            password.toSet().size <= 3 -> 45
            else -> 0
        }
        val rawScore = (entropy * 1.15).toInt() - penalty
        val score = rawScore.coerceIn(5, 100)
        val label = when {
            score >= 80 -> "Strong"
            score >= 55 -> "Good"
            score >= 35 -> "Fair"
            else -> "Weak"
        }
        return Strength(score, label, entropy)
    }

    private fun hasSimpleSequence(lower: String): Boolean {
        if (lower.length < 6) return false
        var asc = 1
        var desc = 1
        for (i in 1 until lower.length) {
            val diff = lower[i] - lower[i - 1]
            asc = if (diff == 1) asc + 1 else 1
            desc = if (diff == -1) desc + 1 else 1
            if (asc >= 5 || desc >= 5) return true
        }
        return false
    }

    /** Audits saved logins completely offline for short, common, weak, and reused passwords. */
    fun audit(logins: List<Vault.Login>): AuditReport {
        if (logins.isEmpty()) {
            return AuditReport(emptyMap(), emptySet(), emptySet(), totalChecked = 0, score0to100 = 100)
        }
        val byPassword = HashMap<String, MutableSet<String>>()
        for (l in logins) {
            if (l.password.isNotEmpty()) {
                byPassword.getOrPut(l.password) { HashSet() }.add(l.host)
            }
        }
        val issuesByGuid = LinkedHashMap<String, Set<Issue>>()
        val weak = HashSet<String>()
        val reused = HashSet<String>()

        for (l in logins) {
            val p = l.password
            val set = LinkedHashSet<Issue>()
            val lower = p.lowercase()
            if (p.length < 10) set += Issue.SHORT
            if (lower in COMMON_PASSWORDS || hasSimpleSequence(lower)) set += Issue.COMMON
            val strength = evaluateStrength(p)
            if (strength.score0to100 < 50 && Issue.COMMON !in set && Issue.SHORT !in set) {
                set += Issue.WEAK_VARIETY
            }
            if ((byPassword[p]?.size ?: 0) >= 2) {
                set += Issue.REUSED
            }
            if (set.isNotEmpty()) {
                issuesByGuid[l.guid] = set
                if (Issue.REUSED in set) reused += l.guid
                if (Issue.SHORT in set || Issue.COMMON in set || Issue.WEAK_VARIETY in set) weak += l.guid
            }
        }

        val issuePenalty = ((weak.size * 1.2 + reused.size * 0.9) / logins.size.toDouble()) * 100.0
        val score = (100.0 - issuePenalty).toInt().coerceIn(0, 100)
        return AuditReport(
            issuesByGuid = issuesByGuid,
            weakGuids = weak,
            reusedGuids = reused,
            totalChecked = logins.size,
            score0to100 = score,
        )
    }
}
