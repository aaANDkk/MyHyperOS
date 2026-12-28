package io.github.offlineglass.hook.glasmio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

internal interface GlasmioCustomItem {
    @Composable fun Content(selected: Boolean)
}

internal class GlasmioSlot(
    val index: Int = 0,
    val action: Boolean = false,
    val normal: Color? = null,
    val accent: Color = Color.Unspecified,
    val supportsLabel: Boolean = true,
    val restingTint: Color? = null,
) {
    @Composable fun Artwork(selected: Boolean, modifier: Modifier, reportCenter: Boolean) = Unit
}

internal val LocalNavigationPalette = compositionLocalOf<io.github.offlineglass.hook.adapters.NavigationColors?> { null }
