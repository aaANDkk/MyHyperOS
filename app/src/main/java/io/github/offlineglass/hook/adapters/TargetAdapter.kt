package io.github.offlineglass.hook.adapters

internal data class NavigationColors(val panel: Int, val indicator: Int) {
    fun panelFill(configured: Int): Int =
        (panel and 0x00ffffff) or (configured and 0xff000000.toInt())

    fun indicatorFill(configured: Int, fraction: Float): Int {
        val alpha = Math.round((configured ushr 24) * fraction.coerceIn(0f, 1f))
        return (indicator and 0x00ffffff) or (alpha shl 24)
    }
}
