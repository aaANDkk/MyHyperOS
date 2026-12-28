package io.github.offlineglass.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.offlineglass.config.ModernSettingsBridge
import io.github.offlineglass.hook.themecrack.ThemeCrackPrefs
import io.github.offlineglass.hook.themecrack.ThemeCrackSettingsStore
import top.yukonga.miuix.kmp.theme.MiuixTheme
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
    val save: (ThemeCrackPrefs) -> Unit = { next ->
        prefs = next
        ThemeCrackSettingsStore.save(context, next)
    }
    val scope = remember { ModernSettingsBridge.themeCrackScopeSummary() }
    val scopeMissing = scope == null || scope.contains("✗")

    MCard(Modifier.fillMaxWidth(), allowTilt = false) {
        Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
            MSwitchPreference(
                title = "HyperOS 主题破解",
                summary = if (prefs.enabled) {
                    "已开启 · 第三方主题 / 付费字体 / 付费小组件"
                } else {
                    "未开启 · 独立开关，不受任何圆角优化开关影响"
                },
                checked = prefs.enabled,
                onCheckedChange = { save(ThemeCrackPrefs(it)) },
            )
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    "本功能同时 hook 4 个应用：系统框架（system / android）、主题壁纸（com.android.thememanager）、" +
                        "智能助理（com.miui.personalassistant）、系统桌面（com.miui.home）。" +
                        "请确认 LSPosed 中主题壁纸、智能助理、系统桌面已勾选；系统框架至少勾选 system / android " +
                        "（不同 LSPosed 版本显示不同；两个都显示时建议都勾选）。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Text(
                    "作用域状态：${scope ?: "无法读取，请在 LSPosed 中确认上述 4 项"}",
                    style = MiuixTheme.textStyles.body2,
                    color = if (scopeMissing) Color(0xFFD93025) else MiuixTheme.colorScheme.primary,
                )
                Text(
                    "系统框架仅在主题校验期间临时放行 DRM，不影响其它 DRM 逻辑；" +
                        "主题壁纸处理购买状态、折扣角标和大图标授权；智能助理处理付费小组件判断。" +
                        "系统桌面仅对仍含 Java 类的旧版桌面生效，新版 Flutter 桌面会自动跳过。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Text(
                    "此开关与各应用的「启用…圆角优化」完全独立：例如关闭系统桌面的圆角优化，" +
                        "不会关闭桌面的主题破解。首次开启或新勾选作用域后需重启对应应用，系统框架需重启设备。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
}
