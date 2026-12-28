package io.github.offlineglass.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Restore
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.offlineglass.config.ManagerSettings
import top.yukonga.miuix.kmp.basic.Icon

@Composable
internal fun RestoreShadeMaterialAction(pkg: String, settings: ManagerSettings, actions: UiActions) {
    val config = settings.appConfigs[pkg] ?: settings.glass
    val maximum = io.github.offlineglass.hook.adapters.systemui.rememberSystemUiNativeBlurMaximum()
    val restore = {
        val limit = maximum.takeIf { it > 0 } ?: 130
        actions.setAppConfig(pkg, config.copy(
            systemUiBlurFraction = io.github.offlineglass.hook.adapters.systemui.systemUiBlurFractionAtRadius(30f, limit),
            systemUiShadeBackgroundScalePercent = 15,
            systemUiShadeBackgroundBlendPercent = 100,
            systemUiShadeGlassStrength = 3f,
            systemUiShadeRefractionRange = 1.7f,
        ))
    }
    RestoreParametersButton(restore)
}

@Composable
internal fun RestoreParametersButton(restore: () -> Unit) =
    RestoreToolbarButton("恢复默认", 0.dp, restore)

@Composable
private fun RestoreToolbarButton(label: String, inset: androidx.compose.ui.unit.Dp, restore: () -> Unit) {
    if (LocalDemoScene.current != null) return SystemToolbarButton(label, Icons.Filled.Restore, restore)
    Row(
        Modifier.height(48.dp).clickable(onClick = restore).padding(horizontal = inset),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Restore, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(4.dp))
        ManagerMiuixText(label, fontSize = 14.sp, maxLines = 1)
    }
}

internal fun restoreSettingsSliders(settings: ManagerSettings, actions: UiActions) {
    val c = settings.glass
    val defaults = io.github.offlineglass.config.GlassConfig()
    val layout = c.copy(fullBarSideMarginPercent = 100f, bottomBarMarginPercent = 100f)
    val restored = if (settings.usesGlasmioControls) layout.copy(
        glasmioBarHeight = defaults.glasmioBarHeight,
        glasmioTransparency = defaults.glasmioTransparency,
        glasmioDiffusionFill = defaults.glasmioDiffusionFill,
        glasmioBlendWeight = defaults.glasmioBlendWeight,
        glasmioDarkRollOff = defaults.glasmioDarkRollOff,
        glasmioBlurRadius = defaults.glasmioBlurRadius,
    ) else layout.copy(
        barHeight = defaults.barHeight,
        liquidViscosity = defaults.liquidViscosity,
        flowHorizontalStrength = defaults.flowHorizontalStrength,
        flowVerticalStrength = defaults.flowVerticalStrength,
        lightAlpha = defaults.lightAlpha,
        darkAlpha = defaults.darkAlpha,
        blurRadius = defaults.blurRadius,
        highlightTransparency = defaults.highlightTransparency,
        refractionStrength = defaults.refractionStrength,
        darkBarHighlightStrength = defaults.darkBarHighlightStrength,
    )
    actions.previewGlassConfig(restored)
    actions.setGlassConfig(restored)
}
