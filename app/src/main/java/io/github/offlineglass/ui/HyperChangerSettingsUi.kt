package io.github.offlineglass.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import btm.m.liquidglass.AppColorMode
import btm.m.liquidglass.LabelMode
import btm.m.liquidglass.NavigationStyle
import btm.m.os4.systemuihook.HyperChangerSettingsStore
import kotlin.math.roundToInt

internal const val HC_ROUTE_PREFIX = "hc/"
internal const val HYPERCHANGER_GITHUB_URL = "https://github.com/ColdP/HyperChanger"

internal data class HcAppEntry(
    val packageName: String,
    val displayName: String,
    val category: String,
)

internal val hyperChangerAppEntries: List<HcAppEntry> = listOf(
    HcAppEntry("com.tencent.tim", "TIM", "社交与社区"),
    HcAppEntry("com.sina.weibo", "微博", "社交与社区"),
    HcAppEntry("com.reddit.frontpage", "Reddit", "社交与社区"),
    HcAppEntry("com.instagram.android", "Instagram", "社交与社区"),
    HcAppEntry("com.twitter.android", "X (Twitter)", "社交与社区"),
    HcAppEntry("com.pinterest", "Pinterest", "社交与社区"),
    HcAppEntry("com.github.android", "GitHub", "工具与办公"),
    HcAppEntry("com.tencent.wemeet.app", "腾讯会议", "工具与办公"),
    HcAppEntry("com.netease.cloudmusic", "网易云音乐", "音乐与音频"),
    HcAppEntry("com.apple.android.music", "Apple Music", "音乐与音频"),
    HcAppEntry("com.xiaomi.shop", "小米商城", "生活与金融"),
    HcAppEntry("com.mipay.wallet", "小米钱包", "生活与金融"),
    HcAppEntry("com.lucky.luckyclient", "瑞幸咖啡", "生活与金融"),
    HcAppEntry("com.ss.android.ugc.lifeservices", "抖省省", "生活与金融"),
    HcAppEntry("cmb.pb", "招商银行", "生活与金融"),
)

internal fun hcEntryFor(pkg: String): HcAppEntry? =
    hyperChangerAppEntries.firstOrNull { it.packageName == pkg }

@Composable
internal fun rememberHyperChangerRevision(): Pair<Int, () -> Unit> {
    var revision by remember { mutableIntStateOf(0) }
    return revision to { revision++ }
}

@Composable
internal fun HyperChangerAppDetailPage(
    route: String,
    padding: PaddingValues,
) {
    val context = LocalContext.current
    val pkg = route.removePrefix(HC_ROUTE_PREFIX)
    val entry = hcEntryFor(pkg) ?: return
    val prefs = remember(context) { HyperChangerSettingsStore.prefs(context) }

    var enabled by remember(pkg) { mutableStateOf(HyperChangerSettingsStore.isEnabled(prefs, pkg)) }
    var style by remember(pkg) { mutableStateOf(HyperChangerSettingsStore.getStyle(prefs, pkg)) }
    var labelMode by remember(pkg) { mutableStateOf(HyperChangerSettingsStore.getLabelMode(prefs, pkg)) }
    var colorMode by remember(pkg) { mutableStateOf(HyperChangerSettingsStore.getColorMode(prefs, pkg)) }
    var blurRadius by remember(pkg) { mutableIntStateOf(HyperChangerSettingsStore.getBlurRadius(prefs, pkg)) }
    var advancedMaterial by remember(pkg) { mutableStateOf(HyperChangerSettingsStore.isAdvancedMaterial(prefs, pkg)) }
    var walletTabs by remember(pkg) { mutableStateOf(HyperChangerSettingsStore.getWalletVisibleTabs(prefs)) }

    val walletTabOptions = remember {
        listOf(
            "HOME" to "首页",
            "SAVINGS" to "省钱",
            "SHORT_DRAMA" to "短剧",
            "LOAN" to "借钱",
            "PROFILE" to "我的",
        )
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = padding.calculateTopPadding() + 12.dp,
            bottom = padding.calculateBottomPadding() + 28.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "hc_main_$pkg") {
            HmCard {
                HmSwitchItem(
                    title = "启用 ${entry.displayName} 底栏优化",
                    summary = "由 HyperChanger 引擎提供悬浮/液态玻璃底栏（在 LSPosed 勾选 ${entry.packageName} 并重启应用后生效）",
                    checked = enabled,
                    onCheckedChange = {
                        enabled = it
                        HyperChangerSettingsStore.setEnabled(context, pkg, it)
                    },
                )
            }
        }

        item(key = "hc_style_title") { HmSectionTitle(title = "底栏样式") }
        item(key = "hc_style_$pkg") {
            HmCard {
                NavigationStyle.entries.forEach { option ->
                    HmSwitchItem(
                        title = option.displayName,
                        summary = when (option) {
                            NavigationStyle.HYPER_OS_FLOATING -> "HyperOS 悬浮胶囊底栏（推荐）"
                            NavigationStyle.LIQUID_GLASS -> "折射液态玻璃底栏"
                            NavigationStyle.HYPER_OS -> "HyperOS 停靠毛玻璃底栏"
                            NavigationStyle.HARMONY_OS_FLOATING -> "Harmony 风格悬浮底栏"
                        },
                        checked = style == option,
                        enabled = enabled,
                        onCheckedChange = { checked ->
                            if (checked) {
                                style = option
                                HyperChangerSettingsStore.setStyle(context, pkg, option)
                                blurRadius = HyperChangerSettingsStore.getBlurRadius(prefs, pkg)
                            }
                        },
                    )
                }
            }
        }

        item(key = "hc_material_title") { HmSectionTitle(title = "模糊与外观") }
        item(key = "hc_material_$pkg") {
            HmCard {
                HmSwitchItem(
                    title = "高级实时模糊材质",
                    summary = "启用 AGSL 实时背景采样模糊与光影折射效果",
                    checked = advancedMaterial,
                    enabled = enabled,
                    onCheckedChange = {
                        advancedMaterial = it
                        HyperChangerSettingsStore.setAdvancedMaterial(context, pkg, it)
                    },
                )
                HmSlider(
                    title = "模糊半径",
                    value = blurRadius.toFloat(),
                    range = 0f..40f,
                    suffix = "dp",
                    onChange = { next ->
                        val v = next.roundToInt().coerceIn(0, 40)
                        blurRadius = v
                        HyperChangerSettingsStore.setBlurRadius(context, pkg, v)
                    },
                )
            }
        }

        item(key = "hc_label_title") { HmSectionTitle(title = "图标与文字") }
        item(key = "hc_label_$pkg") {
            HmCard {
                LabelMode.entries.forEach { option ->
                    HmSwitchItem(
                        title = option.displayName,
                        summary = "控制底栏标签显示方式",
                        checked = labelMode == option,
                        enabled = enabled,
                        onCheckedChange = { checked ->
                            if (checked) {
                                labelMode = option
                                HyperChangerSettingsStore.setLabelMode(context, pkg, option)
                            }
                        },
                    )
                }
            }
        }

        item(key = "hc_color_title") { HmSectionTitle(title = "深浅色模式") }
        item(key = "hc_color_$pkg") {
            HmCard {
                AppColorMode.entries.forEach { option ->
                    HmSwitchItem(
                        title = option.displayName,
                        summary = "控制底栏明暗配色方案",
                        checked = colorMode == option,
                        enabled = enabled,
                        onCheckedChange = { checked ->
                            if (checked) {
                                colorMode = option
                                HyperChangerSettingsStore.setColorMode(context, pkg, option)
                            }
                        },
                    )
                }
            }
        }

        if (pkg == "com.mipay.wallet") {
            item(key = "hc_wallet_title") { HmSectionTitle(title = "小米钱包可见标签") }
            item(key = "hc_wallet_tabs") {
                HmCard {
                    walletTabOptions.forEach { (id, label) ->
                        val checked = id in walletTabs
                        HmSwitchItem(
                            title = label,
                            summary = "控制底栏中是否显示「$label」标签（至少保留一项）",
                            checked = checked,
                            enabled = enabled,
                            onCheckedChange = { on ->
                                val next = if (on) walletTabs + id else (walletTabs - id).ifEmpty { walletTabs }
                                walletTabs = next
                                HyperChangerSettingsStore.setWalletVisibleTabs(context, next)
                            },
                        )
                    }
                }
            }
        }
    }
}
