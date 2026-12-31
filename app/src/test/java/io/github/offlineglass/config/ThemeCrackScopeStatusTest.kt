package io.github.offlineglass.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeCrackScopeStatusTest {
    @Test
    fun allGrantedRequiresEveryScope() {
        assertTrue(
            ThemeCrackScopeStatus(
                systemFramework = true,
                themeManager = true,
                assistant = true,
                home = true,
            ).allGranted,
        )
        assertFalse(
            ThemeCrackScopeStatus(
                systemFramework = true,
                themeManager = false,
                assistant = true,
                home = true,
            ).allGranted,
        )
    }

    @Test
    fun missingCountReflectsOnlyMissingScopes() {
        assertEquals(
            1,
            ThemeCrackScopeStatus(
                systemFramework = true,
                themeManager = true,
                assistant = true,
                home = false,
            ).missingCount,
        )
        assertEquals(
            4,
            ThemeCrackScopeStatus(
                systemFramework = false,
                themeManager = false,
                assistant = false,
                home = false,
            ).missingCount,
        )
        assertEquals(
            0,
            ThemeCrackScopeStatus(
                systemFramework = true,
                themeManager = true,
                assistant = true,
                home = true,
            ).missingCount,
        )
    }
}
