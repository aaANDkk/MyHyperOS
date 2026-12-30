package io.github.offlineglass.ui

import android.app.Activity
import android.view.WindowInsetsController
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import io.github.offlineglass.config.ManagerSettings
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

/**
 * Unified native Miuix theme automatically following the system dark/light mode,
 * with a synced Material3 colorScheme for legacy Material3 widgets.
 */
@Composable
fun OfflineGlassTheme(settings: ManagerSettings, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()

    LaunchedEffect(dark) {
        val controller = (context as? Activity)?.window?.insetsController ?: return@LaunchedEffect
        val lightFlags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        controller.setSystemBarsAppearance(if (dark) 0 else lightFlags, lightFlags)
    }

    val controller = ThemeController(ColorSchemeMode.System, isDark = dark)
    MiuixTheme(controller = controller) {
        val miuix = MiuixTheme.colorScheme
        val materialScheme = if (dark) {
            darkColorScheme(
                primary = miuix.primary,
                onPrimary = miuix.onPrimary,
                background = miuix.surface,
                onBackground = miuix.onSurface,
                surface = miuix.surface,
                onSurface = miuix.onSurface,
                surfaceVariant = miuix.surfaceContainerHigh,
                onSurfaceVariant = miuix.onSurfaceVariantSummary,
                secondaryContainer = miuix.surfaceContainerHigh,
                onSecondaryContainer = miuix.onSurface,
            )
        } else {
            lightColorScheme(
                primary = miuix.primary,
                onPrimary = miuix.onPrimary,
                background = miuix.surface,
                onBackground = miuix.onSurface,
                surface = miuix.surface,
                onSurface = miuix.onSurface,
                surfaceVariant = miuix.surfaceContainerHigh,
                onSurfaceVariant = miuix.onSurfaceVariantSummary,
                secondaryContainer = miuix.surfaceContainerHigh,
                onSecondaryContainer = miuix.onSurface,
            )
        }
        MaterialTheme(colorScheme = materialScheme, content = content)
    }
}
