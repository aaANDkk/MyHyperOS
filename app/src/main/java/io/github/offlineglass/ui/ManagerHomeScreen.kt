package io.github.offlineglass.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocalFlorist
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.OfflineBolt
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.offlineglass.BuildConfig
import io.github.offlineglass.config.ManagerSettings
import io.github.offlineglass.ui.ManagerArrowPreference as ArrowPreference
import io.github.offlineglass.ui.ManagerMiuixText as Text
import io.github.offlineglass.ui.ManagerStyleCard as Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun LiquidHomeGroup(
    onOpenSubpage: (ManagerHomeSubpage) -> Unit,
) {
    Card(Modifier.fillMaxWidth(), allowTilt = false) {
        ArrowPreference(
            title = "原作者与上游项目",
            summary = "基于 bigdictator 的 LiquidTab，保留原作者信息与 GPL-3.0 协议",
            startAction = { ManagerHomeLeadingIcon(Icons.Filled.Person, tone = HomeIconTone.PINK) },
            onClick = { onOpenSubpage(ManagerHomeSubpage.AUTHOR) },
        )
        ArrowPreference(
            title = "致谢",
            summary = "查看上游 LiquidTab、HyperModifier 与本模块使用的开源项目与依赖",
            startAction = { ManagerHomeLeadingIcon(Icons.Filled.LocalFlorist, tone = HomeIconTone.PINK) },
            onClick = { onOpenSubpage(ManagerHomeSubpage.ACKNOWLEDGEMENTS) },
        )
        io.github.neoruaa.glasmio.ui.GlasmioListRow(
            title = managerText("离线与隐私"),
            subtitle = managerText("模块没有网络权限；所有设置、状态和圆角配置都留在设备本地。"),
            leading = { ManagerHomeLeadingIcon(Icons.Rounded.CloudOff, tone = HomeIconTone.TEAL) },
        )
    }
}

@Composable
internal fun MiuixHome(
    settings: ManagerSettings,
    padding: PaddingValues,
    onOpenSubpage: (ManagerHomeSubpage) -> Unit,
) {
    val groupedHome = LocalDemoScene.current != null
    val activeRecently = System.currentTimeMillis() - settings.lastActiveTime < 10 * 60_000L
    ManagerSettingsList(padding) {
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.defaultColors(color = managerStatusCardColor()),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 17.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Icon(
                        if (activeRecently) Icons.Rounded.CheckCircle else Icons.Rounded.OfflineBolt,
                        contentDescription = null,
                        modifier = Modifier.size(48.dp),
                        tint = ManagerStatusIconGreen,
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            "MyHyperOS ${BuildConfig.VERSION_NAME.substringBefore('-').substringBefore('+')}",
                            fontSize = 22.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "HyperRoundCorners G2 连续圆角 · 原生材质增强",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onBackground.copy(alpha = 0.65f),
                        )
                    }
                }
            }
        }
        if (groupedHome) {
            item { LiquidHomeGroup(onOpenSubpage) }
            return@ManagerSettingsList
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                ArrowPreference(
                    title = "原作者与上游项目",
                    summary = "基于 bigdictator 的 LiquidTab，保留原作者信息与 GPL-3.0 协议",
                    startAction = { ManagerHomeLeadingIcon(Icons.Filled.Person, tone = HomeIconTone.PINK) },
                    onClick = { onOpenSubpage(ManagerHomeSubpage.AUTHOR) },
                )
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                ArrowPreference(
                    title = "致谢",
                    summary = "查看上游 LiquidTab、HyperModifier 与本模块使用的开源项目与依赖",
                    startAction = { ManagerHomeLeadingIcon(Icons.Filled.LocalFlorist, tone = HomeIconTone.PINK) },
                    onClick = { onOpenSubpage(ManagerHomeSubpage.ACKNOWLEDGEMENTS) },
                )
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ManagerHomeLeadingIcon(Icons.Rounded.CloudOff, tone = HomeIconTone.TEAL)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("离线与隐私", style = MiuixTheme.textStyles.body1)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "模块没有网络权限；所有设置、状态和圆角配置都留在设备本地。",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun MiuixHomeSubpage(page: ManagerHomeSubpage, padding: PaddingValues) {
    ManagerSettingsList(padding) {
        when (page) {
            ManagerHomeSubpage.AUTHOR -> { item { AuthorInfoContent(miuix = true) } }
            ManagerHomeSubpage.ACKNOWLEDGEMENTS -> {
                item { MiuixAcknowledgementCard("big-dictator / LiquidTab（上游原项目）", "本模块 MyHyperOS 基于 LiquidTab v3.0.2（GNU GPL v3），复用其管理端 UI、第三方底栏与系统适配框架；系统 G2 连续曲率由 HyperRoundCorners 原生提供。点击查看上游项目。", PROJECT_GITHUB_URL) }
                item { MiuixAcknowledgementCard("HyperRoundCorners", "系统 G2 连续曲率由该独立模块原生渲染，本仓库不包含其代码。点击查看项目。", HYPERROUNDCORNERS_GITHUB_URL) }
                item { MiuixAcknowledgementCard("AritxOnly / HyperModifier（上游致谢）", "感谢 AritxOnly 的 HyperModifier（GNU GPL v3），本模块合并了其 HyperGlassify 第三方应用悬浮底栏优化以及 5 项系统界面增强（锁屏 24 小时强制冒号、息屏时钟字重、锁屏快捷方式官方原生柔光玻璃、锁屏/悬浮通知底部间距）。点击查看上游项目。", HYPERMODIFIER_GITHUB_URL) }
                item { MiuixAcknowledgementCard("ColdP / HyperChanger（上游致谢）", "感谢 ColdP (btm_m) 的 HyperChanger（AGPL-3.0-or-later），本模块引入了其 15 款扩展第三方应用底栏优化引擎（TIM、网易云音乐、微博、Apple Music、Reddit、小米商城、小米钱包、瑞幸咖啡、腾讯会议、抖省省、Instagram、X、Pinterest、GitHub、招商银行）。点击查看上游项目。", HYPERCHANGER_GITHUB_URL) }
                item { MiuixAcknowledgementCard("HowieHChen / XiaomiHelper（上游致谢）", "感谢 HowieHChen 的 XiaomiHelper（GNU GPL v3），本模块合并了其媒体通知与超级岛氛围光效及 HSV 12 色相桶优化取色算法。点击查看上游项目。", XIAOMIHELPER_GITHUB_URL) }
                item { MiuixAcknowledgementCard("1812z / APPLock-R（上游致谢）", "感谢 1812z 的 APPLock-R（及原作者 Mufanc / AppLock），本模块集成了其轻量级系统框架后台保活能力（拦截划卡与一键清理）。点击查看上游项目。", APPLOCKR_GITHUB_URL) }
                item { MiuixAcknowledgementCard("HyperOS 主题破解（上游致谢）", "主题破解的 hook 逻辑参考 HyperOS主题破解 与 FuckMiuiThemeManager（GNU GPL v3），并由 PersonalizeHyperTheme 继续维护。本模块仅合入行为实现，不打包其 APK 或 libdexkit.so。点击查看上游项目。", "https://github.com/tangjin2580/PersonalizeHyperTheme") }
                item { GlasmioContributorCard(miuix = true) }
                item { TopBarLayoutContributorCard(miuix = true) }
                item {
                    Text(
                        "感谢以下上游开源项目与依赖为本模块提供基础能力。",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                item { MiuixAcknowledgementCard("AndroidX Jetpack Compose", "BOM 2026.06.01；Activity Compose 1.13.0、Animation、Foundation、Material Icons Extended、Material 3 1.5.0-alpha24、UI 与 Tooling Preview") }
                item { MiuixAcknowledgementCard("AndroidX Navigation", "Navigation 3 Runtime 1.1.4 与 NavigationEvent Compose 1.1.2") }
                item { MiuixAcknowledgementCard("AndroidX Graphics Shapes / Kyant Shapes", "连续曲线与几何形状支持（1.1.0 / 1.2.0）") }
                item { MiuixAcknowledgementCard("Miuix KMP", "UI、图标、Preference、Blur、Squircle 与 Navigation 3 UI（0.9.4-rc01）") }
                item { MiuixAcknowledgementCard("Glasmio", managerText("连续曲率圆角曲线与控件架构。点击查看开源项目。"), "https://github.com/NEORUAA/Glasmio") }
                item { MiuixAcknowledgementCard("kyant0 / AndroidLiquidGlass", "感谢 Kyant 的开源架构参考与 LiquidToggle / LiquidSlider 控件。许可证：Apache-2.0。点击查看开源项目。", "https://github.com/Kyant0/AndroidLiquidGlass") }
                item { MiuixAcknowledgementCard("LSPosed HiddenApiBypass", "隐藏 API 访问兼容层（6.1）") }
                item { MiuixAcknowledgementCard("LSPosed API", "模块接口由 libxposed API 102 提供，运行时由 LSPosed 环境承载") }
            }
            ManagerHomeSubpage.NONE -> Unit
        }
    }
}

@Composable
private fun MiuixAcknowledgementCard(title: String, summary: String, url: String? = null) {
    val uriHandler = LocalUriHandler.current
    Card(Modifier.fillMaxWidth().then(if (url != null) Modifier.clickable { uriHandler.openUri(url) } else Modifier)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text(title, style = MiuixTheme.textStyles.body1)
            Spacer(Modifier.height(3.dp))
            Text(summary, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
    }
}
