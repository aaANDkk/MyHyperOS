package io.github.offlineglass.hook.glasmio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier

internal interface GlasmioCustomItem {
    @Composable fun Content(selected: Boolean)
}

internal class GlasmioSlot(
    val index: Int = 0,
    val action: Boolean = false,
    val normal: Int = 0,
    val accent: Int = 0,
    val supportsLabel: Boolean = true,
    val restingTint: Boolean = false,
) {
    @Composable fun Artwork(selected: Boolean, modifier: Modifier, reportCenter: Boolean) = Unit
}

internal val LocalNavigationPalette = compositionLocalOf<io.github.offlineglass.hook.adapters.NavigationColors?> { null }
