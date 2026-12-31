package io.github.offlineglass.ui

import io.github.offlineglass.config.ManagerLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagerTranslationsTest {
    private val catalogs = listOf(
        "English" to ManagerTranslations.labels,
        "German" to ManagerGerman.labels,
        "French" to ManagerFrench.labels,
        "Russian" to ManagerRussian.labels,
        "Portuguese" to ManagerPortuguese.labels,
    )

    @Test
    fun labelKeySetsAreIdentical() {
        val expected = ManagerTranslations.labels.keys
        catalogs.forEach { (name, labels) ->
            assertEquals("$name label keys drifted", expected, labels.keys)
        }
    }

    @Test
    fun labelValuesAreNeverBlank() {
        catalogs.forEach { (name, labels) ->
            assertTrue("$name has a blank translation", labels.values.none { it.isBlank() })
        }
    }

    @Test
    fun patternTablesStayAligned() {
        val expected = ManagerTranslations.patterns.size
        assertTrue("expected at least one pattern", expected > 0)
        assertEquals("German patterns drifted", expected, ManagerGerman.patterns.size)
        assertEquals("French patterns drifted", expected, ManagerFrench.patterns.size)
        assertEquals("Russian patterns drifted", expected, ManagerRussian.patterns.size)
        assertEquals("Portuguese patterns drifted", expected, ManagerPortuguese.patterns.size)
    }

    @Test
    fun patternsTranslateDynamicText() {
        assertEquals(
            "Alice's avatar",
            ManagerTranslations.translate("Alice 的头像", ManagerLanguage.ENGLISH),
        )
        assertEquals(
            "Alice (unavailable)",
            ManagerTranslations.translate("Alice（暂不可用）", ManagerLanguage.ENGLISH),
        )
        assertEquals(
            "Alice (nicht verfügbar)",
            ManagerTranslations.translate("Alice（暂不可用）", ManagerLanguage.GERMAN),
        )
    }

    @Test
    fun nonChineseTextIsReturnedUnchanged() {
        assertEquals(
            "MyHyperOS",
            ManagerTranslations.translate("MyHyperOS", ManagerLanguage.ENGLISH),
        )
    }
}
