package io.github.offlineglass.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Home
import androidx.compose.ui.graphics.vector.ImageVector
import io.github.offlineglass.config.ColorMode
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.config.ManagerSettings
import io.github.offlineglass.config.UiMode
import io.github.offlineglass.targets.TargetSpecRegistry

enum class ManagerPage(
    private val baseTitle: String,
    private val baseSelectedIcon: ImageVector,
    private val baseUnselectedIcon: ImageVector,
) {
    HOME("主页", Icons.Filled.Home, Icons.Outlined.Home),
    APPS("应用", Icons.Filled.Apps, Icons.Outlined.Apps),
    ;

    val title: String get() = baseTitle
    val selectedIcon: ImageVector get() = baseSelectedIcon
    val unselectedIcon: ImageVector get() = baseUnselectedIcon

    companion object {
        val available: List<ManagerPage> get() = entries
    }
}

internal enum class ManagerHomeSubpage(val title: String) {
    NONE("主页"),
    ACKNOWLEDGEMENTS("致谢"),
    AUTHOR("作者"),
}

internal enum class SystemUiSection(val route: String, val title: String, val summary: String) {
    SHADE("systemui/shade", "通控中心圆角", "自定义控制中心卡片圆角大小");

    companion object {
        fun parentRoute(route: String?): String? {
            if (route.isNullOrEmpty() || route.startsWith(HM_ROUTE_PREFIX) ||
                route.startsWith(HC_ROUTE_PREFIX) ||
                route == SYSTEM_FRAMEWORK_ROUTE || route == SYSTEM_SETTINGS_ROUTE) return null
            if (route == APPLOCKR_ROUTE) return SYSTEM_FRAMEWORK_ROUTE
            return route.substringBeforeLast('/', missingDelimiterValue = "").ifEmpty { null }
        }
        fun forRoute(route: String?) = entries.firstOrNull { it.route == route }
    }
}

data class UiActions(
    val setLanguage: (io.github.offlineglass.config.ManagerLanguage) -> Unit,
    val setUiMode: (UiMode) -> Unit,
    val setColorMode: (ColorMode) -> Unit,
    val setDynamicColor: (Boolean) -> Unit,
    val selectGlassmio: () -> Unit,
    val setLiquidGlassEnabled: (Boolean) -> Unit,
    val setFrostedGlassEnabled: (Boolean) -> Unit,

    val setSolidBarEnabled: (Boolean) -> Unit,
    val setOutlineEnabled: (Boolean) -> Unit,
    val setAppEnabled: (String, Boolean) -> Unit,
    val setMiMarketTabEnabled: (String, Boolean) -> Unit,
    val setGlassConfig: (GlassConfig) -> Unit,
    val previewGlassConfig: (GlassConfig) -> Unit,
    val setAppConfig: (String, GlassConfig) -> Unit,
    val setAssistantBackdropBlur: (Int) -> Unit,
    val restoreAssistant: () -> Unit,
    val restoreSidebar: () -> Unit,
    val setSidebarMode: (io.github.offlineglass.config.SidebarMode) -> Unit,
    val setAssistantDesktopScale: (Int) -> Unit,
    val setAssistantWidgetTint: (Int) -> Unit,
    val setSidebarGlassBlur: (Float) -> Unit,
    val setSidebarGlassRefractionRange: (Float) -> Unit,
    val setSidebarGlassRefractionStrength: (Float) -> Unit,
    val clearAppConfig: (String) -> Unit,
    val applyChanges: () -> Unit,
)

internal fun entryLabels(targetKey: String, settings: io.github.offlineglass.config.ManagerSettings? = null): List<String> {
    val spec = TargetSpecRegistry.all.firstOrNull { it.key == targetKey }
    // YouTube controls retain semantic bit positions, with unavailable roles omitted.
    if (targetKey == "youtube" || targetKey == "netease") return spec?.entryLabels.orEmpty()
    settings?.appEntryLabels?.get(spec?.packageName)?.takeIf { it.isNotEmpty() }?.let { labels ->
        return if (targetKey == "zhihu")
            labels.mapIndexed { index, label -> if (index == 2) "发布" else label }
        else labels
    }
    return when (targetKey) {
    "qq" -> listOf("消息", "联系人", "动态")
    else -> TargetSpecRegistry.all.firstOrNull { it.key == targetKey }?.entryLabels ?: emptyList()
}
}

internal fun GlassConfig.withEntryVisibilityMask(targetKey: String, mask: Int): GlassConfig =
    copy(
        hiddenMask = mask,
        detachedPublish = detachedPublish &&
            !((targetKey == "zhihu" || targetKey == "xianyu" || targetKey == "tiktok" || targetKey == "youtube") &&
                ((hiddenMask or mask) and (1 shl 2)) != 0),
    )

internal val ManagerSettings.managerMaterialIndex: Int
    get() = when {
        solidBarEnabled -> 0
        liquidGlassEnabled && glass.glassmioEnabled -> 2
        liquidGlassEnabled -> 3
        frostedGlassEnabled -> 1
        else -> -1
    }

internal fun UiActions.selectManagerMaterial(index: Int) {
    when (index) {
        0 -> setSolidBarEnabled(true)
        1 -> setFrostedGlassEnabled(true)
        2 -> selectGlassmio()
        3 -> setLiquidGlassEnabled(true)
    }
}

internal val io.github.offlineglass.config.ManagerSettings.usesGlasmioControls: Boolean
    get() = glass.glassmioEnabled && liquidGlassEnabled && !solidBarEnabled
