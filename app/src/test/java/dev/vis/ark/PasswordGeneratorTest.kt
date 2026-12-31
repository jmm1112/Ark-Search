package dev.vis.ark

import dev.vis.ark.security.PasswordHealth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PasswordGeneratorTest {

    @Test
    fun pinModeGeneratesOnlyDigitsAndClampsLength() {
        val pin6 = PasswordHealth.generate(PasswordHealth.GeneratorOptions(pinMode = true, pinLength = 6))
        assertEquals(6, pin6.length)
        assertTrue(pin6.all { it.isDigit() })

        val pinMin = PasswordHealth.generate(PasswordHealth.GeneratorOptions(pinMode = true, pinLength = 1))
        assertEquals(4, pinMin.length)

        val pinMax = PasswordHealth.generate(PasswordHealth.GeneratorOptions(pinMode = true, pinLength = 99))
        assertEquals(12, pinMax.length)
    }

    @Test
    fun passphraseSupportsSeparatorsAndOptionalSymbol() {
        val p = PasswordHealth.generate(
            PasswordHealth.GeneratorOptions(
                passphrase = true,
                wordCount = 4,
                separator = ".",
                capitalizeWords = true,
                addNumber = true,
                addSymbol = true,
            ),
        )
        val parts = p.split(".")
        assertEquals(4, parts.size)
        assertTrue("expected digit in passphrase: $p", p.any { it.isDigit() })
        assertTrue("expected symbol in passphrase: $p", p.any { it in "!@#\$%^&*?" })
        assertTrue("expected capitalized words: $p", parts.all { it.first().isUpperCase() })
    }

    @Test
    fun avoidAmbiguousRemovesLookalikeCharacters() {
        val ambiguous = setOf('0', 'O', 'o', '1', 'l', 'I', '|')
        repeat(10) {
            val pw = PasswordHealth.generate(
                PasswordHealth.GeneratorOptions(
                    length = 48,
                    avoidAmbiguous = true,
                ),
            )
            assertEquals(48, pw.length)
            assertTrue("unexpected ambiguous char in $pw", pw.none { it in ambiguous })
        }
    }

    @Test
    fun estimateCrackTimeScalesWithEntropy() {
        assertEquals("Instant", PasswordHealth.estimateCrackTime(0.0))
        assertEquals("Instant", PasswordHealth.estimateCrackTime(20.0))
        assertEquals("Seconds", PasswordHealth.estimateCrackTime(36.0))
        assertEquals("Years", PasswordHealth.estimateCrackTime(60.0))
        assertEquals("Millions of years", PasswordHealth.estimateCrackTime(100.0))
    }
}
