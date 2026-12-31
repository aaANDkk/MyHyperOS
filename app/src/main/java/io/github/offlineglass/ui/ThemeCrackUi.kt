package io.github.offlineglass.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.github.offlineglass.config.ModernSettingsBridge
import io.github.offlineglass.config.ThemeCrackScopeStatus
import io.github.offlineglass.hook.themecrack.ThemeCrackPrefs
import io.github.offlineglass.hook.themecrack.ThemeCrackSettingsStore
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import io.github.offlineglass.ui.ManagerMiuixText as Text
import io.github.offlineglass.ui.ManagerStyleCard as MCard
import io.github.offlineglass.ui.ManagerStyleSwitchPreference as MSwitchPreference

/**
 * The theme-crack switch lives in the System Framework page but controls four
 * independent host hooks. It is deliberately separate from the per-app corner
 * switches so toggling one never disables the other.
 */
@Composable
internal fun SystemFrameworkThemeCrackCard() {
    val context = LocalContext.current
    var prefs by remember { mutableStateOf(ThemeCrackSettingsStore.load(context)) }
    val scope = rememberResumedValue { ModernSettingsBridge.themeCrackScopeStatus() }

    ThemeCrackCard(
        enabled = prefs.enabled,
        scope = scope,
        onEnabledChange = { enabled ->
            prefs = ThemeCrackPrefs(enabled)
            ThemeCrackSettingsStore.save(context, prefs)
        },
    )
}

@Composable
private fun ThemeCrackCard(
    enabled: Boolean,
    scope: ThemeCrackScopeStatus?,
    onEnabledChange: (Boolean) -> Unit,
) {
    var detailsExpanded by rememberSaveable { mutableStateOf(false) }

    MCard(Modifier.fillMaxWidth(), allowTilt = false) {
        Column(Modifier.fillMaxWidth()) {
            MSwitchPreference(
                title = "HyperOS 主题破解",
                summary = if (enabled) "已开启 · 主题、字体与小组件校验" else "未开启",
                checked = enabled,
                onCheckedChange = onEnabledChange,
            )
            Column(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    "作用域状态",
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.Medium,
                )
                ThemeCrackScopeRows(scope)
                Spacer(Modifier.height(2.dp))
                Text(
                    if (detailsExpanded) "收起技术说明" else "查看技术说明",
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { detailsExpanded = !detailsExpanded }
                        .padding(vertical = 6.dp),
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.primary,
                )
                if (detailsExpanded) {
                    Text(
                        "系统框架仅在主题校验期间临时放行 DRM；主题壁纸处理购买状态、折扣角标与大图标授权；智能助理处理付费小组件；旧版系统桌面处理付费桌面组件，新版 Flutter 桌面会自动跳过。",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Text(
                        "此开关独立于各应用的「圆角优化」开关。",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
    }
}

@Composable
private fun ThemeCrackScopeRows(scope: ThemeCrackScopeStatus?) {
    if (scope == null) {
        Text(
            "无法读取 LSPosed 作用域状态",
            style = MiuixTheme.textStyles.body2,
            color = ManagerColors.ErrorRed,
        )
        return
    }

    ThemeCrackScopeRow("系统框架", scope.systemFramework)
    ThemeCrackScopeRow("主题壁纸", scope.themeManager)
    ThemeCrackScopeRow("智能助理", scope.assistant)
    ThemeCrackScopeRow("系统桌面", scope.home)
    if (!scope.allGranted) {
        Text(
            "请到 LSPosed 勾选未授权的作用域；作用域变更后需重启对应应用，系统框架需重启设备。",
            style = MiuixTheme.textStyles.body2,
            color = ManagerColors.ErrorRed,
        )
    }
}

@Composable
private fun ThemeCrackScopeRow(label: String, granted: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            modifier = Modifier.weight(1f),
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Text(
            if (granted) "已勾选" else "未勾选",
            style = MiuixTheme.textStyles.body2,
            color = if (granted) MiuixTheme.colorScheme.primary else ManagerColors.ErrorRed,
        )
    }
}

@Preview(showBackground = true, widthDp = 380)
@Composable
private fun ThemeCrackCardPreview() {
    MiuixTheme(controller = ThemeController(ColorSchemeMode.System, isDark = false)) {
        ThemeCrackCard(
            enabled = true,
            scope = ThemeCrackScopeStatus(
                systemFramework = true,
                themeManager = false,
                assistant = true,
                home = true,
            ),
            onEnabledChange = {},
        )
    }
}
