package io.github.offlineglass.hook.glasmio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf

internal interface GlasmioCustomItem {
    @Composable fun Content(selected: Boolean)
}

internal val LocalNavigationPalette = compositionLocalOf<io.github.offlineglass.hook.adapters.NavigationColors?> { null }

internal fun opticalContactProgress(press: Float): Float = press.coerceIn(1f / 1024f, 1f)
