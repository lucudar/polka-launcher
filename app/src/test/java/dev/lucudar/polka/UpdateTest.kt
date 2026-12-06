package dev.lucudar.polka

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateTest {
    @Test
    fun numericComponentsAreComparedAsNumbers() {
        assertTrue(isNewer("0.10.0", "0.9.0"))
        assertFalse(isNewer("0.9.0", "0.10.0"))
    }

    @Test
    fun equalVersionsAreNotNewer() {
        assertFalse(isNewer("0.10.0", "0.10.0"))
    }

    @Test
    fun missingComponentsAreZero() {
        assertFalse(isNewer("1.2", "1.2.0"))
        assertFalse(isNewer("1.2.0", "1.2"))
    }

    @Test
    fun extraNonzeroComponentMakesVersionNewer() {
        assertTrue(isNewer("1.2.1", "1.2"))
        assertFalse(isNewer("1.2", "1.2.1"))
    }

    @Test
    fun betaTailDoesNotChangeComparison() {
        assertFalse(isNewer("0.10.0-beta", "0.10.0"))
        assertFalse(isNewer("0.10.0", "0.10.0-beta"))
        assertTrue(isNewer("0.10.0-beta", "0.9.0"))
    }

    @Test
    fun versionWithoutVPrefixSupportsMajorUpdates() {
        // latestRelease снимает «v» до вызова isNewer.
        assertTrue(isNewer("1.0.0", "0.10.0"))
    }

    @Test
    fun garbageIsTreatedAsZeroWithoutThrowing() {
        assertFalse(isNewer("garbage", "0.10.0"))
        assertFalse(isNewer("garbage", "0"))
        assertFalse(isNewer("", "0"))
        assertTrue(isNewer("0.10.0", "garbage"))
    }

    @Test
    fun listItemsTakePriorityOverOtherText() {
        val body = """
            Вступление
              - Первый пункт
            Текст между пунктами
            * Второй пункт
            Заключение
        """.trimIndent()

        assertEquals("Первый пункт\nВторой пункт", releaseNotes(body))
    }

    @Test
    fun boldAndBackticksAreRemoved() {
        assertEquals("Готово. Новый код", releaseNotes("- **Готово.** Новый `код`"))
    }

    @Test
    fun listIsLimitedToSixLines() {
        val body = (1..8).joinToString("\n") { "- Пункт $it" }
        val expected = (1..6).joinToString("\n") { "Пункт $it" }

        assertEquals(expected, releaseNotes(body))
    }

    @Test
    fun bodyWithoutItemsUsesFirstThreeNonemptyLines() {
        val body = "  Первая  \n\nВторая\nТретья\nЧетвёртая"

        assertEquals("Первая\nВторая\nТретья", releaseNotes(body))
    }

    @Test
    fun headingsAreSkippedBeforeChoosingFallbackLines() {
        val body = "# Релиз\nПервая\n  ## Изменения\nВторая\n### Ещё\nТретья\nЧетвёртая"

        assertEquals("Первая\nВторая\nТретья", releaseNotes(body))
    }

    @Test
    fun fallbackAlsoStripsMarkdown() {
        assertEquals("Новый код", releaseNotes("**Новый** `код`"))
    }

    @Test
    fun emptyBodyProducesEmptyNotes() {
        assertEquals("", releaseNotes(""))
        assertEquals("", releaseNotes(" \n\t\n"))
        assertEquals("", releaseNotes("# Только заголовок"))
    }
}
