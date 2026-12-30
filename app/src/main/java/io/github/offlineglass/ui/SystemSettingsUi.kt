package io.github.offlineglass.ui

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.offlineglass.config.ModernSettingsBridge
import io.github.offlineglass.hook.settings.SystemSettingsConfig
import io.github.offlineglass.hook.settings.SystemSettingsPrefs
import io.github.offlineglass.hook.settings.SystemSettingsStore
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.concurrent.atomic.AtomicBoolean
import io.github.offlineglass.ui.ManagerArrowPreference as ArrowPreference
import io.github.offlineglass.ui.ManagerMiuixText as Text
import io.github.offlineglass.ui.ManagerStyleCard as MCard
import io.github.offlineglass.ui.ManagerStyleSwitchPreference as MSwitchPreference

internal const val SYSTEM_SETTINGS_ROUTE = "system/settings"
internal const val HYPERCEILER_GITHUB_URL = "https://github.com/ReChronoRain/HyperCeiler"

private val settingsRestartPending = AtomicBoolean()

@Composable
internal fun rememberSystemSettingsPrefs(): Pair<SystemSettingsPrefs, (SystemSettingsPrefs) -> Unit> {
    val context = LocalContext.current
    var prefs by remember { mutableStateOf(SystemSettingsStore.load(context)) }
    val save: (SystemSettingsPrefs) -> Unit = { next ->
        prefs = next
        SystemSettingsStore.save(context, next)
    }
    return prefs to save
}

@Composable
internal fun SystemSettingsPage(padding: PaddingValues) {
    val context = LocalContext.current
    val (prefs, save) = rememberSystemSettingsPrefs()
    val scopeStatus = remember { ModernSettingsBridge.settingsScopeStatus() }
    val isPad = remember { SystemSettingsConfig.isTabletDevice() }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = managerInset(),
            end = managerInset(),
            top = padding.calculateTopPadding() + 8.dp,
            bottom = padding.calculateBottomPadding() + 20.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "settings_scope_notice") {
            MCard(Modifier.fillMaxWidth(), allowTilt = false) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                    val statusText = when (scopeStatus) {
                        "granted" -> "系统设置作用域：已勾选"
                        "absent" -> "系统设置作用域：未勾选（请前往 LSPosed 勾选「设置」）"
                        else -> "使用提示：需在 LSPosed 中勾选「设置（com.android.settings）」"
                    }
                    Text(
                        statusText,
                        style = MiuixTheme.textStyles.body1,
                        fontWeight = FontWeight.Medium,
                        color = if (scopeStatus == "absent") Color(0xFFD93025) else MiuixTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "当前设备识别：${if (isPad) "平板（Pad）" else "手机（Phone）"} · 修改开关或风格后点击下方「重启系统设置」即可生效，无需重启手机。",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }

        item(key = "settings_switches") {
            MCard(Modifier.fillMaxWidth(), allowTilt = false) {
                Column {
                    MSwitchPreference(
                        title = "启用系统设置增强",
                        summary = "总开关 · 关闭时直接放行原生逻辑，零额外开销",
                        checked = prefs.enabled,
                        onCheckedChange = { save(prefs.copy(enabled = it)) },
                    )
                    MSwitchPreference(
                        title = "设置图标美化",
                        summary = if (isPad) {
                            "内置两套 51 枚原生矢量图标 · 当前为平板，自动启用平板版「我的设备」与平板专区图标"
                        } else {
                            "内置两套 51 枚原生矢量图标 · 当前为手机，自动匹配手机版「我的设备」图标"
                        },
                        checked = prefs.iconBeautify,
                        enabled = prefs.enabled,
                        onCheckedChange = { save(prefs.copy(iconBeautify = it)) },
                    )
                    if (prefs.enabled && prefs.iconBeautify) {
                        SettingsIconStyleSelector(
                            selectedStyle = prefs.iconStyle,
                            onSelect = { style ->
                                if (style != prefs.iconStyle) save(prefs.copy(iconStyle = style))
                            },
                        )
                    }
                    MSwitchPreference(
                        title = "首页加入 Google 入口",
                        summary = "参考 HyperCeiler，在系统设置首页恢复 Google 服务入口（自动应用所选风格矢量图标）",
                        checked = prefs.googleEntry,
                        enabled = prefs.enabled,
                        onCheckedChange = { save(prefs.copy(googleEntry = it)) },
                    )
                    MSwitchPreference(
                        title = "首页加入 LSPosed 入口",
                        summary = "参考 HyperModifier，在系统设置首页添加 LSPosed/Vector 管理器入口（自动应用所选风格矢量图标）",
                        checked = prefs.lsposedEntry,
                        enabled = prefs.enabled,
                        onCheckedChange = { save(prefs.copy(lsposedEntry = it)) },
                    )
                }
            }
        }

        item(key = "settings_restart") {
            MCard(Modifier.fillMaxWidth(), allowTilt = false) {
                ArrowPreference(
                    title = "重启系统设置",
                    summary = "强制停止 com.android.settings 以立即应用图标风格与入口改动（需 Root）",
                    onClick = {
                        if (!settingsRestartPending.compareAndSet(false, true)) return@ArrowPreference
                        val app = context.applicationContext
                        Thread({
                            val result = restartWithRoot(app, SystemSettingsConfig.PACKAGE_NAME, "系统设置")
                            Handler(Looper.getMainLooper()).post {
                                settingsRestartPending.set(false)
                                Toast.makeText(app, result, Toast.LENGTH_SHORT).show()
                            }
                        }, "MyHyperOS-SettingsReload").start()
                    },
                )
            }
        }
    }
}

@Composable
private fun SettingsIconStyleSelector(
    selectedStyle: String,
    onSelect: (String) -> Unit,
) {
    val options = listOf(
        SystemSettingsConfig.STYLE_FLAT to "扁平风（Qure）",
        SystemSettingsConfig.STYLE_SKEUOMORPHIC to "拟物风（无界）",
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "图标风格",
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(MiuixTheme.colorScheme.surface)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            options.forEach { (styleKey, label) ->
                val selected = selectedStyle == styleKey
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (selected) MiuixTheme.colorScheme.primary else Color.Transparent,
                        )
                        .clickable { onSelect(styleKey) }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        style = MiuixTheme.textStyles.body2,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}
