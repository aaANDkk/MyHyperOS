package io.github.offlineglass.hook.themecrack

/**
 * Rear-screen themes use a separate apply flow where forcing DRM_SUCCESS can
 * make the theme fail to apply. The open-source originals detect rear-screen
 * themes on toResource and leave the real DRM flow alone for a short window.
 */
internal object ThemeCrackRearScreen {
    private const val WINDOW_MS = 60_000L

    @Volatile private var activeUntil = 0L

    fun isActive(): Boolean = System.currentTimeMillis() < activeUntil

    fun mark() {
        activeUntil = System.currentTimeMillis() + WINDOW_MS
    }

    fun fromRearStack(): Boolean = Thread.currentThread().stackTrace.any {
        it.className?.contains("rearscreen", ignoreCase = true) == true
    }
}
