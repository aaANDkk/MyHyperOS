package io.github.offlineglass.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import io.github.offlineglass.ui.ManagerMaterialText as Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import io.github.offlineglass.R

internal const val PROJECT_GITHUB_URL = "https://github.com/big-dictator/LiquidTab"
internal const val XIAOMIHELPER_GITHUB_URL = "https://github.com/HowieHChen/XiaomiHelper"
internal const val MYHYPEROS_GITHUB_URL = "https://github.com/aaANDkk/MyHyperOS"

@Composable
internal fun AuthorInfoPage(padding: PaddingValues) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(
        start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 12.dp,
        bottom = padding.calculateBottomPadding() + 20.dp)) {
        item { AuthorInfoContent() }
    }
}

@Composable
internal fun AuthorInfoContent(miuix: Boolean = false) {
    val uriHandler = LocalUriHandler.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ProfileInfoCard(
            "bigdictator（原作者）",
            "上游 LiquidTab 原作者，本项目完整保留其 Glasmio 连续圆角与 UI 架构。欢迎在酷安关注原作者动态。",
            R.drawable.module_author,
            AUTHOR_COOLAPK_URL,
            miuix,
        )
        InfoLinkCard(
            miuix,
            "上游项目 · LiquidTab (GitHub)",
            "查看原作者 big-dictator 的 LiquidTab 开源项目（GPL-3.0）：Glasmio 连续圆角、桌面圆角内核、YouTube/闲鱼/美团底栏。",
            { uriHandler.openUri(PROJECT_GITHUB_URL) },
        )
        InfoLinkCard(
            miuix,
            "上游项目 · HyperModifier (GitHub)",
            "感谢 AritxOnly 的 HyperModifier 开源项目（GPL-3.0）：第三方应用底栏优化、锁屏冒号/息屏字重/快捷方式官方柔光玻璃/通知底边距。",
            { uriHandler.openUri(HYPERMODIFIER_GITHUB_URL) },
        )
        InfoLinkCard(
            miuix,
            "上游项目 · HyperCeiler (GitHub)",
            "参考 ReChronoRain/HyperCeiler（AGPL-3.0）系统设置 Google 入口与平板/手机识别思路。",
            { uriHandler.openUri(HYPERCEILER_GITHUB_URL) },
        )
        InfoLinkCard(
            miuix,
            "上游项目 · XiaomiHelper (GitHub)",
            "感谢 HowieHChen 的 XiaomiHelper 开源项目（GPL-3.0）：媒体通知/超级岛氛围光效与 HSV 12 色相桶优化取色算法。",
            { uriHandler.openUri(XIAOMIHELPER_GITHUB_URL) },
        )
        InfoLinkCard(
            miuix,
            "上游项目 · HyperChanger (GitHub)",
            "感谢 ColdP (btm_m) 的 HyperChanger 开源项目（AGPL-3.0-or-later）：扩展 15 款第三方应用底部导航栏引擎（TIM、网易云音乐、微博、Apple Music、Reddit、小米商城、小米钱包、瑞幸咖啡、腾讯会议、抖省省、Instagram、X、Pinterest、GitHub、招商银行）。",
            { uriHandler.openUri(HYPERCHANGER_GITHUB_URL) },
        )
        InfoLinkCard(
            miuix,
            "MyHyperOS · GitHub",
            "融合 LiquidTab 与 HyperModifier 精简定制的个人 HyperOS 美化模块，保持干净与官方原生材质。",
            { uriHandler.openUri(MYHYPEROS_GITHUB_URL) },
        )
    }
}

/** Use the same preference layout and trailing arrow as the other home cards. */
@Composable
internal fun InfoLinkCard(
    miuix: Boolean,
    title: String,
    summary: String,
    onClick: () -> Unit,
    leading: (@Composable () -> Unit)? = null,
) {
    if (miuix) {
        ManagerStyleCard(Modifier.fillMaxWidth()) {
            ManagerArrowPreference(title = title, summary = summary,
                startAction = leading, onClick = onClick)
        }
    } else {
        ManagerMaterialCard(modifier = Modifier.fillMaxWidth(), onClick = onClick,
            shape = MaterialTheme.shapes.extraLarge) {
            androidx.compose.material3.ListItem(
                headlineContent = { Text(title) },
                supportingContent = { Text(summary) },
                leadingContent = leading,
                trailingContent = {
                    androidx.compose.material3.Icon(
                        androidx.compose.material.icons.Icons.Filled.ChevronRight, null)
                },
            )
        }
    }
}
