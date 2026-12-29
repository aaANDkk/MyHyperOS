package io.github.offlineglass.ui

import androidx.compose.foundation.layout.offset

import kotlin.math.roundToInt

import io.github.offlineglass.hook.adapters.securitycenter.SECURITY_KEY
import io.github.offlineglass.hook.adapters.securitycenter.SIDEBAR_TITLE
import io.github.offlineglass.config.SidebarMode
import io.github.offlineglass.config.SidebarGlassSettings

import io.github.offlineglass.rendering.postureDropShadow

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.window.Dialog
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Coffee
import androidx.compose.material.icons.filled.LocalFlorist
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.OfflineBolt
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import io.github.offlineglass.hook.adapters.systemui.formatSystemUiButtonBlurPx
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.offlineglass.config.ColorMode
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.config.DouyinTopChannels
import io.github.offlineglass.config.TikTokTopChannels
import io.github.offlineglass.config.ManagerSettings
import io.github.offlineglass.config.UiMode
import io.github.offlineglass.targets.AppCatalog
import io.github.offlineglass.targets.TargetSpec
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.NavDisplay
import io.github.offlineglass.ui.ManagerStyleCard as Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.TextButton
import io.github.offlineglass.ui.ManagerStyleSlider as Slider
import top.yukonga.miuix.kmp.basic.SliderDefaults
import io.github.offlineglass.ui.ManagerMiuixText as Text
import io.github.offlineglass.ui.ManagerArrowPreference as ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import io.github.offlineglass.ui.ManagerStyleSwitchPreference as SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop

@Composable
fun MiuixManager(
    settings: ManagerSettings,
    selectedPage: ManagerPage,
    onSelectedPage: (ManagerPage) -> Unit,
    actions: UiActions,
) {
    var previewGlass by remember { mutableStateOf(settings.glass) }
    LaunchedEffect(settings.glass) { previewGlass = settings.glass }
    val previewActions = actions.copy(previewGlassConfig = {
        val next = it.normalized()
        if (next.glassmioEnabled && next.glasmioFace != previewGlass.glasmioFace)
            actions.previewGlassConfig(next)
        previewGlass = next
    })
    var homeSubpageName by rememberSaveable { mutableStateOf(ManagerHomeSubpage.NONE.name) }
    val homeSubpage = ManagerHomeSubpage.entries.firstOrNull { it.name == homeSubpageName }
        ?: ManagerHomeSubpage.NONE
    BackHandler(enabled = selectedPage == ManagerPage.HOME && homeSubpage != ManagerHomeSubpage.NONE) {
        homeSubpageName = ManagerHomeSubpage.NONE.name
    }
    var entryTargetKey by rememberSaveable { mutableStateOf<String?>(null) }
    val detailRoute = entryTargetKey?.removePrefix("${HyperOsApps.route}/")
    val entryTargetKeyState = entryTargetKey
    val entryTarget = detailRoute?.let(HyperOsApps::targetForRoute)
    val scrollBehavior = MiuixScrollBehavior()
    val surfaceColor = MiuixTheme.colorScheme.surface
    // Both liquid modes share the page. Only the bottom bar chooses a renderer.
    val scene = rememberManagerGlasmioScene(surfaceColor)
    val pageScene = scene.takeIf { settings.liquidGlassEnabled && !settings.solidBarEnabled }
    val glasmioScene = pageScene.takeIf { settings.glass.glassmioEnabled }
    val glassBackdrop = rememberLayerBackdrop {
        // Keep the scene opaque before recording it.  Without the explicit
        // surface the transparent Scaffold layer is composited as black by
        // RenderEffect, which is what produced the dead-black manager bar.
        drawRect(surfaceColor)
        drawContent()
    }
    val pagerState = rememberManagerPagerState(selectedPage) { page ->
        if (page != ManagerPage.HOME) homeSubpageName = ManagerHomeSubpage.NONE.name
        onSelectedPage(page)
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalDemoScene provides pageScene) {
    ManagerSearchHost(scene, joinControls = glasmioScene != null, results = { query, padding, dismiss ->
        MiuixAppList(settings, padding, actions, query, { key ->
            dismiss()
            entryTargetKey = key
            homeSubpageName = ManagerHomeSubpage.NONE.name
            onSelectedPage(ManagerPage.APPS)
        })
    }) { dock ->
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            ManagerPagerTopBar(pagerState) { page ->
                val appDetail = entryTarget.takeIf { page == ManagerPage.APPS }
                ManagerCompactTopBar(
                    stacked = appDetail != null,
                    versionWarning = appDetail?.let { settings.mismatchedVersion(it.packageName) },
                    title = when {
                        page == ManagerPage.HOME && homeSubpage != ManagerHomeSubpage.NONE -> homeSubpage.title
                        page == ManagerPage.APPS -> SystemUiSection.forRoute(detailRoute)?.title
                            ?: entryTarget?.displayName ?: page.title
                        else -> page.title
                    },
                    onBack = when {
                        page == ManagerPage.HOME && homeSubpage != ManagerHomeSubpage.NONE -> ({ homeSubpageName = ManagerHomeSubpage.NONE.name })
                        page == ManagerPage.APPS && entryTarget != null -> ({
                            entryTargetKey = SystemUiSection.parentRoute(entryTargetKey)
                        })
                        else -> null
                    },
                    trailingAction = {
                        if (page == ManagerPage.APPS && detailRoute != SystemUiSection.SHADE.route) {
                            HyperOsRestartAction(entryTargetKey, entryTarget, settings)
                        }
                    },
                )
            }
        },
        bottomBar = {
            if (selectedPage != ManagerPage.APPS || detailRoute != SystemUiSection.SHADE.route) ManagerBottomBarVisibility(
                visible = !(selectedPage == ManagerPage.APPS && entryTarget != null),
                heightDp = managerBottomBarSlotHeight(previewGlass),
            ) {
            if (selectedPage != ManagerPage.HOME || homeSubpage == ManagerHomeSubpage.NONE) dock(previewGlass) { ManagerGlassBottomBar(
                selectedPage = selectedPage,
                onSelectedPage = { page ->
                    if (page != ManagerPage.HOME) homeSubpageName = ManagerHomeSubpage.NONE.name
                    onSelectedPage(page)
                },
                selectedColor = MiuixTheme.colorScheme.primary,
                unselectedColor = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                backdrop = glassBackdrop,
                glasmioScene = glasmioScene,
                glasmioFace = previewGlass.glasmioFace,
                containerColor = MiuixTheme.colorScheme.surfaceContainer,
                dynamicColor = settings.dynamicColor,
                liquidGlassEnabled = settings.liquidGlassEnabled,
                solidBarEnabled = settings.solidBarEnabled,
                postureEffectsEnabled = settings.glass.postureEffectsEnabled,
                indicatorInteractionLightEnabled = settings.glass.indicatorInteractionLightEnabled,
                simplifyTabSwitch = settings.glass.simplifyTabSwitch,
                outlineEnabled = settings.outlineEnabled,
                blurRadius = previewGlass.blurRadius,
                cornerRadiusPercent = previewGlass.cornerRadiusPercent,
                cornerSmoothing = previewGlass.cornerSmoothing,
                barHeight = previewGlass.managerBarHeight,
                darkBarHighlightStrength = previewGlass.darkBarHighlightStrength,
                lightAlpha = previewGlass.managerFaceAlpha,
                darkAlpha = previewGlass.darkAlpha,
                classicNavigation = previewGlass.classicNavigation,
                bottomBarMarginPercent = previewGlass.bottomBarMarginPercent,
                iconOnly = previewGlass.bottomBarIconOnly,
            ) }
            }
        },
        popupHost = {},
    ) { innerPadding ->
        ManagerPageScene(scene, innerPadding,
            bottomBlur = settings.glass.bottomGradientBlurEnabled &&
                (selectedPage != ManagerPage.HOME || homeSubpage == ManagerHomeSubpage.NONE) &&
                (selectedPage != ManagerPage.APPS || (entryTarget == null && detailRoute != SystemUiSection.SHADE.route)),
            pageModifier = if (glasmioScene == null) Modifier.layerBackdrop(glassBackdrop) else Modifier) {
            ManagerPagePager(
                pagerState = pagerState,
                allowSwipe = selectedPage != ManagerPage.APPS ||
                    (detailRoute != SystemUiSection.SHADE.route &&
                        detailRoute?.startsWith(SystemUiSection.SHADE.route + "/") != true),
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                when (page) {
                ManagerPage.HOME -> AnimatedContent(
                    targetState = homeSubpage,
                    modifier = Modifier.fillMaxSize(),
                    transitionSpec = {
                        val pushing = initialState == ManagerHomeSubpage.NONE && targetState != ManagerHomeSubpage.NONE
                        (slideInHorizontally { width -> if (pushing) width else -width } + fadeIn()) togetherWith
                            (slideOutHorizontally { width -> if (pushing) -width else width } + fadeOut())
                    },
                    label = "miuix-home-subpage",
                ) { route ->
                    if (route == ManagerHomeSubpage.NONE) {
                        MiuixHome(settings, innerPadding, actions) { homeSubpageName = it.name }
                    } else {
                        MiuixHomeSubpage(route, innerPadding, settings, actions)
                    }
                }
                ManagerPage.APPS -> MiuixApps(
                    settings = settings,
                    padding = innerPadding,
                    actions = previewActions,
                    isActive = selectedPage == ManagerPage.APPS,
                    entryTargetKey = entryTargetKey,
                    onEntryTargetChange = { entryTargetKey = it },
                )
                }
            }
        }
    }
    }
    }
}

@Composable
internal fun LiquidHomeGroup(
    settings: ManagerSettings,
    actions: UiActions,
    onOpenSubpage: (ManagerHomeSubpage) -> Unit,
) {
    Card(Modifier.fillMaxWidth(), allowTilt = false) {
        ArrowPreference(
            title = "原作者与上游项目",
            summary = "基于 bigdictator 的 LiquidTab，保留原作者信息与 GPL-3.0 协议",
            startAction = { ManagerHomeLeadingIcon(androidx.compose.material.icons.Icons.Filled.Person, tone = HomeIconTone.PINK) },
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
private fun MiuixHome(
    settings: ManagerSettings,
    padding: PaddingValues,
    actions: UiActions,
    onOpenSubpage: (ManagerHomeSubpage) -> Unit,
) {
    val groupedHome = LocalDemoScene.current != null
    val activeRecently = System.currentTimeMillis() - settings.lastActiveTime < 10 * 60_000L
    MiuixList(padding) {
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.defaultColors(
                    color = managerStatusCardColor(),
                ),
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
                            "MyHyperOS ${io.github.offlineglass.BuildConfig.VERSION_NAME.substringBefore('-').substringBefore('+')}",
                            fontSize = 22.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "纯 Glasmio 连续圆角 · 保留系统原生材质",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onBackground.copy(alpha = 0.65f),
                        )
                    }
                }
            }
        }
        if (groupedHome) {
            item { LiquidHomeGroup(settings, actions, onOpenSubpage) }
            return@MiuixList
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                ArrowPreference(
                    title = "原作者与上游项目",
                    summary = "基于 bigdictator 的 LiquidTab，保留原作者信息与 GPL-3.0 协议",
                    startAction = { ManagerHomeLeadingIcon(androidx.compose.material.icons.Icons.Filled.Person, tone = HomeIconTone.PINK) },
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
private fun MiuixHomeSubpage(page: ManagerHomeSubpage, padding: PaddingValues, settings: ManagerSettings, actions: UiActions) {
    val uriHandler = LocalUriHandler.current
    MiuixList(padding) {
        when (page) {
            ManagerHomeSubpage.AUTHOR -> { item { AuthorInfoContent(miuix = true) } }
            ManagerHomeSubpage.DONATION -> {
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(
                            Modifier.fillMaxWidth().padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            DonationQrImage()
                            Spacer(Modifier.height(10.dp))
                            Text("感谢你的支持", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        }
                    }
                }

            }
            ManagerHomeSubpage.ACKNOWLEDGEMENTS -> {
                item { MiuixAcknowledgementCard("big-dictator / LiquidTab（上游原项目）", "本模块 MyHyperOS 基于 LiquidTab v3.0.2（GNU GPL v3），保留其 Glasmio 连续曲率圆角算法、系统界面圆角内核/安全中心适配框架、UI 组件以及 YouTube / 闲鱼 / 美团底栏优化。点击查看上游项目。", PROJECT_GITHUB_URL) }
                item { MiuixAcknowledgementCard("AritxOnly / HyperModifier（上游致谢）", "感谢 AritxOnly 的 HyperModifier（GNU GPL v3），本模块合并了其 HyperGlassify 第三方应用悬浮底栏优化以及 4 项系统界面增强（锁屏 24 小时强制冒号、息屏时钟字重、锁屏快捷方式官方原生柔光玻璃、通知底部间距）。点击查看上游项目。", HYPERMODIFIER_GITHUB_URL) }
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

@Composable
private fun MiuixMetricCard(title: String, value: String, modifier: Modifier) {
    Card(modifier) {
        Column(Modifier.padding(18.dp)) {
            Text(value, fontSize = 34.sp, fontWeight = FontWeight.Bold)
            Text(title, fontSize = 14.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
    }
}

@Composable
private fun MiuixApps(
    settings: ManagerSettings,
    padding: PaddingValues,
    actions: UiActions,
    isActive: Boolean,
    entryTargetKey: String?,
    onEntryTargetChange: (String?) -> Unit,
) {
    val listState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    BackHandler(enabled = isActive && entryTargetKey != null) {
        onEntryTargetChange(SystemUiSection.parentRoute(entryTargetKey))
    }
    // Ordinary transitions for both toolbar and system back. Navigation's
    // predictive scene previously consumed system pop with a None transition.
    AnimatedContent(
        targetState = entryTargetKey,
        modifier = Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface).clipToBounds(),
        transitionSpec = {
            val pushing = (targetState?.count { it == '/' } ?: -1) > (initialState?.count { it == '/' } ?: -1)
            (slideInHorizontally { if (pushing) it else -it } + fadeIn()) togetherWith
                (slideOutHorizontally { if (pushing) -it else it } + fadeOut())
        },
        label = "miuix-app-detail",
    ) { route ->
        val key = route?.removePrefix("${HyperOsApps.route}/")
        val openDetail: (String?) -> Unit = { child ->
            onEntryTargetChange(if (route != key && child != null) "${HyperOsApps.route}/$child" else child)
        }
        Box(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface)) {
            if (key == null) {
                listState.SaveableStateProvider("apps") {
                    MiuixAppList(settings, padding, actions, "", onEntryTargetChange)
                }
            } else if (key == HyperOsApps.route) {
                if (HyperOsApps.isVisible(settings.installedPackages)) {
                    listState.SaveableStateProvider("hyperos") {
                        MiuixAppList(settings, padding, actions, "", { child ->
                            onEntryTargetChange(child?.let { "${HyperOsApps.route}/$it" })
                        }, insideHyperOs = true)
                    }
                }
            } else if (key == SYSTEM_FRAMEWORK_ROUTE) {
                SystemFrameworkSettingsPage(padding) { onEntryTargetChange(APPLOCKR_ROUTE) }
            } else if (key == SYSTEM_SETTINGS_ROUTE) {
                SystemSettingsPage(padding)
            } else if (key == APPLOCKR_ROUTE) {
                AppLockRSettingsPage(padding)
            } else if (key.startsWith(HM_ROUTE_PREFIX)) {
                HyperModifierAppDetailPage(key, padding, miuix = true)
            } else if (key.startsWith(HC_ROUTE_PREFIX)) {
                HyperChangerAppDetailPage(key, padding)
            } else {
                val target = AppCatalog.uiTargets.firstOrNull { it.key == key.substringBefore('/') }
                if (target != null) {
                    if (key == SECURITY_KEY) MiuixList(padding) {
                        item {
                            Card(Modifier.fillMaxWidth(), allowTilt = false) {
                                SwitchPreference(
                                    title = "侧边栏 Glasmio 连续圆角",
                                    summary = "为手机管家 / 安全助手的小窗侧边栏应用 Glasmio 连续曲率圆角，完整保留小米原生液态玻璃材质。",
                                    checked = settings.appEnabled[target.packageName] != false,
                                    onCheckedChange = { actions.setAppEnabled(target.packageName, it) },
                                )
                            }
                        }
                    } else if (io.github.offlineglass.BuildConfig.INCLUDE_SYSTEM_UI && target.key == "systemui") {
                        MiuixSystemUiSettings(target, settings, padding, actions, SystemUiSection.forRoute(key), openDetail)
                    } else if (target.packageName in HyperOsApps.liquidTabThirdPartyPackages) {
                        LiquidTabThirdPartySettingsPage(target, settings, padding, actions, miuix = true)
                    }
                }
            }
        }
    }
}

@Composable
private fun MiuixAppList(
    settings: ManagerSettings,
    padding: PaddingValues,
    actions: UiActions,
    query: String,
    onEntryTargetChange: (String?) -> Unit,
    insideHyperOs: Boolean = false,
) {
    val (hmPrefs, saveHmPrefs) = rememberHyperModifierPrefs()
    val (hcRevision, bumpHcRevision) = rememberHyperChangerRevision()
    val hcContext = androidx.compose.ui.platform.LocalContext.current
    val hcPrefs = remember(hcContext) { btm.m.os4.systemuihook.HyperChangerSettingsStore.prefs(hcContext) }
    val (appLockRPrefs, saveAppLockRPrefs) = rememberAppLockRPrefs()
    val (sysSettingsPrefs, saveSysSettingsPrefs) = rememberSystemSettingsPrefs()
    val systemTargets = remember(query, settings.installedPackages, settings.language) {
        HyperOsApps.systemMembers.filter {
            query.isBlank() || it.displayName.contains(query, true) || it.packageName.contains(query, true)
        }
    }
    val ltThirdParty = remember(query, settings.installedPackages, settings.language) {
        if (insideHyperOs) emptyList() else HyperOsApps.liquidTabMembers.filter {
            query.isBlank() || it.displayName.contains(query, true) || it.packageName.contains(query, true)
        }
    }
    val hmGroups = remember(query, insideHyperOs) {
        if (insideHyperOs) emptyList()
        else hyperModifierAppEntries
            .filter { query.isBlank() || it.displayName.contains(query, true) || it.packageName.contains(query, true) || it.category.contains(query, true) }
            .groupBy { it.category }
            .entries.toList()
    }
    val hcGroups = remember(query, insideHyperOs) {
        if (insideHyperOs) emptyList()
        else hyperChangerAppEntries
            .filter { query.isBlank() || it.displayName.contains(query, true) || it.packageName.contains(query, true) || it.category.contains(query, true) }
            .groupBy { it.category }
            .entries.toList()
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val surface = MiuixTheme.colorScheme.surface
    val listBackdrop = rememberLayerBackdrop { drawRect(surface); drawContent() }
    Box(Modifier.fillMaxSize()) {
    Box(Modifier.fillMaxSize().layerBackdrop(listBackdrop)) {
    MiuixList(PaddingValues(top = padding.calculateTopPadding(),
        bottom = padding.calculateBottomPadding()),
        state = listState) {
        if (systemTargets.isNotEmpty()) {
            item(key = "header_system") { HmSectionTitle(miuix = true, "小米系统组件") }
            items(systemTargets, key = { "sys_" + it.packageName }) { target ->
                Card(Modifier.fillMaxWidth(), allowTilt = false) {
                    ArrowPreference(
                        title = target.displayName,
                        summary = target.packageName,
                        startAction = {
                            val shift = if (LocalDemoScene.current != null) appIconInset - 16.dp else 0.dp
                            AppIcon(target.packageName, target.displayName, Modifier.offset(x = shift).padding(end = 8.dp))
                        },
                        endActions = {
                            ManagerStyleSwitch(
                                checked = HyperOsApps.isEnabled(target, settings),
                                onCheckedChange = { HyperOsApps.setEnabled(target, it, settings, actions) },
                            )
                        },
                        onClick = { onEntryTargetChange(target.key) },
                    )
                }
            }
            if (query.isBlank() || "系统设置".contains(query, true) || "设置".contains(query, true) ||
                "com.android.settings".contains(query, true) || "Google".contains(query, true) ||
                "图标".contains(query, true)) {
                item(key = "sys_settings") {
                    Card(Modifier.fillMaxWidth(), allowTilt = false) {
                        ArrowPreference(
                            title = "系统设置",
                            summary = "com.android.settings",
                            startAction = {
                                val shift = if (LocalDemoScene.current != null) appIconInset - 16.dp else 0.dp
                                AppIcon("com.android.settings", "系统设置", Modifier.offset(x = shift).padding(end = 8.dp))
                            },
                            endActions = {
                                ManagerStyleSwitch(
                                    checked = sysSettingsPrefs.enabled,
                                    onCheckedChange = { saveSysSettingsPrefs(sysSettingsPrefs.copy(enabled = it)) },
                                )
                            },
                            onClick = { onEntryTargetChange(SYSTEM_SETTINGS_ROUTE) },
                        )
                    }
                }
            }
            if (query.isBlank() || "系统框架".contains(query, true) || "后台保活".contains(query, true) ||
                "APPLock".contains(query, true) || "android".contains(query, true) ||
                "主题".contains(query, true) || "主题破解".contains(query, true)) {
                item(key = "sys_framework") {
                    Card(Modifier.fillMaxWidth(), allowTilt = false) {
                        ArrowPreference(
                            title = "系统框架",
                            summary = "android",
                            startAction = {
                                val shift = if (LocalDemoScene.current != null) appIconInset - 16.dp else 0.dp
                                AppIcon("android", "系统框架", Modifier.offset(x = shift).padding(end = 8.dp))
                            },
                            endActions = {
                                ManagerStyleSwitch(
                                    checked = appLockRPrefs.enabled,
                                    onCheckedChange = { saveAppLockRPrefs(appLockRPrefs.copy(enabled = it)) },
                                )
                            },
                            onClick = { onEntryTargetChange(SYSTEM_FRAMEWORK_ROUTE) },
                        )
                    }
                }
            }
        }
        if (ltThirdParty.isNotEmpty()) {
            item(key = "header_lt_3p") { HmSectionTitle(miuix = true, "第三方底栏优化（LiquidTab 原版引擎）") }
            items(ltThirdParty, key = { "lt_" + it.packageName }) { target ->
                Card(Modifier.fillMaxWidth(), allowTilt = false) {
                    ArrowPreference(
                        title = target.displayName,
                        summary = settings.displayVersion(target.packageName) ?: target.packageName,
                        startAction = {
                            val shift = if (LocalDemoScene.current != null) appIconInset - 16.dp else 0.dp
                            AppIcon(target.packageName, target.displayName, Modifier.offset(x = shift).padding(end = 8.dp))
                        },
                        endActions = {
                            ManagerStyleSwitch(
                                checked = HyperOsApps.isEnabled(target, settings),
                                onCheckedChange = { HyperOsApps.setEnabled(target, it, settings, actions) },
                            )
                        },
                        onClick = { onEntryTargetChange(target.key) },
                    )
                }
            }
        }
        for ((category, entries) in hmGroups) {
            item(key = "header_hm_$category") { HmSectionTitle(miuix = true, "$category（HyperModifier 引擎）") }
            items(entries, key = { "hm_" + it.packageName }) { entry ->
                Card(Modifier.fillMaxWidth(), allowTilt = false) {
                    ArrowPreference(
                        title = entry.displayName,
                        summary = entry.packageName,
                        startAction = {
                            val shift = if (LocalDemoScene.current != null) appIconInset - 16.dp else 0.dp
                            AppIcon(entry.packageName, entry.displayName, Modifier.offset(x = shift).padding(end = 8.dp))
                        },
                        endActions = {
                            ManagerStyleSwitch(
                                checked = entry.readEnabled(hmPrefs),
                                onCheckedChange = { saveHmPrefs(entry.writeEnabled(hmPrefs, it)) },
                            )
                        },
                        onClick = { onEntryTargetChange(HM_ROUTE_PREFIX + entry.packageName) },
                    )
                }
            }
        }
        for ((category, entries) in hcGroups) {
            item(key = "header_hc_$category") { HmSectionTitle(miuix = true, "$category（HyperChanger 引擎）") }
            items(entries, key = { "hc_" + it.packageName }) { entry ->
                val hcChecked = remember(hcRevision, entry.packageName) {
                    btm.m.os4.systemuihook.HyperChangerSettingsStore.isEnabled(hcPrefs, entry.packageName)
                }
                Card(Modifier.fillMaxWidth(), allowTilt = false) {
                    ArrowPreference(
                        title = entry.displayName,
                        summary = entry.packageName,
                        startAction = {
                            val shift = if (LocalDemoScene.current != null) appIconInset - 16.dp else 0.dp
                            AppIcon(entry.packageName, entry.displayName, Modifier.offset(x = shift).padding(end = 8.dp))
                        },
                        endActions = {
                            ManagerStyleSwitch(
                                checked = hcChecked,
                                onCheckedChange = {
                                    btm.m.os4.systemuihook.HyperChangerSettingsStore.setEnabled(hcContext, entry.packageName, it)
                                    bumpHcRevision()
                                },
                            )
                        },
                        onClick = { onEntryTargetChange(HC_ROUTE_PREFIX + entry.packageName) },
                    )
                }
            }
        }
        if (!insideHyperOs && query.isBlank()) {
            item(key = "hm_common") {
                Card(Modifier.fillMaxWidth(), allowTilt = false) {
                    ArrowPreference(
                        title = "第三方底栏通用设置",
                        summary = "背景采样刷新率与隐藏手势条抬升高度",
                        onClick = { onEntryTargetChange(HM_COMMON_ROUTE) },
                    )
                }
            }
        }
    }
    }
    }
}

@Composable
private fun MiuixSystemUiSettings(
    target: TargetSpec,
    settings: ManagerSettings,
    padding: PaddingValues,
    actions: UiActions,
    section: SystemUiSection?,
    onNavigate: (String) -> Unit,
) {
    val config = settings.appConfigs[target.packageName] ?: settings.glass
    fun save(value: GlassConfig) = actions.setAppConfig(target.packageName, value)
    if (section == SystemUiSection.SHADE) {
        ControlCenterOutlineEditor(config, padding, settings, ::save)
        return
    }
    MiuixList(padding) {
        item(key = "header_corners") { HmSectionTitle(miuix = true, "圆角优化") }
        item(key = "systemui_glasmio_curve") {
            Card(Modifier.fillMaxWidth(), allowTilt = false) {
                SwitchPreference(
                    title = "Glasmio 连续曲线",
                    summary = "统一控制中心、通知中心、悬浮通知、超级岛（含展开大卡片）、音乐专辑封面与锁屏卡片的连续圆角（保留小米原生材质）",
                    checked = config.systemUiGlasmioCurve,
                    onCheckedChange = { save(config.copy(systemUiGlasmioCurve = it)) },
                )
            }
        }
        item(key = "systemui_shade") {
            Card(Modifier.fillMaxWidth(), allowTilt = false) {
                ArrowPreference(
                    title = "通控中心圆角",
                    summary = "点选控制中心各卡片单独调节圆角大小",
                    onClick = { onNavigate(SystemUiSection.SHADE.route) },
                )
            }
        }
        item(key = "systemui_notification_corner") {
            ManagerSliderGroup {
                MiuixEffectSlider("通知卡片圆角大小", config.systemUiNotificationCornerPercent, 0f..200f,
                    detents = listOf(SliderDetent(100f, "100%")), valueSuffix = "%") {
                    save(config.copy(systemUiNotificationCornerPercent = it))
                }
            }
        }
        item(key = "systemui_island_lock") {
            Card(Modifier.fillMaxWidth(), allowTilt = false) {
                SwitchPreference(
                    title = "超级岛连续曲线",
                    summary = "收起胶囊与点击展开后的大卡片均使用 Glasmio 连续曲线。",
                    checked = config.systemUiIslandContinuousCorners,
                    onCheckedChange = { save(config.copy(systemUiIslandEnabled = true, systemUiIslandContinuousCorners = it)) },
                )
                SwitchPreference(
                    title = "锁屏卡片连续圆角",
                    summary = "锁屏通知与媒体卡片使用连续圆角，保持原生材质。",
                    checked = config.lockEnabled,
                    onCheckedChange = { save(config.copy(lockEnabled = it)) },
                )
            }
        }
        item(key = "systemui_blur_header") {
            SystemUiBlurAndHeaderSection(config, ::save, miuix = true)
        }
        item(key = "systemui_hm_extras") {
            SystemUiHyperModifierSection(miuix = true)
        }
    }
}

@Composable
internal fun MiuixEffectSlider(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueText: String = "",
    hapticTriggerValue: Float? = null,
    snapToTrigger: Boolean = true,
    valueSuffix: String = "",
    detents: List<SliderDetent> = emptyList(),
    onPreview: (Float) -> Unit = {},
    valueFormatter: ((Float) -> String)? = null,
    inCard: Boolean = false,
    onChange: (Float) -> Unit,
) {
    var localValue by remember(value) { mutableFloatStateOf(value) }
    var pendingCommit by remember { mutableStateOf<Float?>(null) }
    var lastCommittedValue by remember(value) { mutableFloatStateOf(value) }
    var showNumberInput by remember { mutableStateOf(false) }
    val lastPrev = remember { mutableFloatStateOf(value) }
    val detentController = remember(detents, range, value) { SliderDetentController(detents, range, value) }
    LaunchedEffect(value) { localValue = value }
    // Keep drag frames local and cheap. Commit once on release; the inactivity
    // fallback covers MIUIX versions that occasionally omit the finish callback.
    LaunchedEffect(pendingCommit) {
        val candidate = pendingCommit ?: return@LaunchedEffect
        kotlinx.coroutines.delay(250)
        if (pendingCommit == candidate && candidate != lastCommittedValue) {
            lastCommittedValue = candidate
            pendingCommit = null
            onChange(candidate)
        }
    }
    val view = LocalView.current
    val localizedTitle = managerText(title)
    val allowDecimal = valueSuffix.isEmpty() || valueSuffix.contains("dp", ignoreCase = true) ||
        (range.endInclusive - range.start) <= 10f
    if (showNumberInput) {
        SliderNumberInputDialog(
            title = localizedTitle.substringBefore('\n'),
            currentValue = localValue,
            range = range,
            suffix = valueSuffix,
            allowDecimal = allowDecimal,
            onDismiss = { showNumberInput = false },
            onConfirm = { entered ->
                pendingCommit = null
                localValue = entered
                lastCommittedValue = entered
                lastPrev.floatValue = entered
                onPreview(entered)
                onChange(entered)
            },
        )
    }
    ManagerSliderFrame(inCard) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                ManagerCardTitle(localizedTitle.substringBefore('\n'))
                if ('\n' in localizedTitle) ManagerCardDescription(localizedTitle.substringAfter('\n'))
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.10f))
                    .clickable { showNumberInput = true }
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(
                    valueFormatter?.invoke(localValue) ?: if (valueSuffix.isEmpty()) "${"%.1f".format(localValue)}" else "${localValue.roundToInt()}$valueSuffix",
                    color = MiuixTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Slider(
            value = localValue,
            onValueChange = { newValue ->
                if (detents.isNotEmpty()) {
                    val adjusted = detentController.move(newValue)
                    localValue = adjusted.value
                    if (adjusted.haptic) view.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                } else if (hapticTriggerValue != null) {
                    val crossed = (lastPrev.floatValue < hapticTriggerValue && newValue >= hapticTriggerValue) ||
                        (lastPrev.floatValue > hapticTriggerValue && newValue <= hapticTriggerValue)
                    if (crossed) {
                        view.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                    }
                    // Snap to default if within 0.35 units
                    if (snapToTrigger && kotlin.math.abs(newValue - hapticTriggerValue) <= 0.35f && newValue != hapticTriggerValue) {
                        localValue = hapticTriggerValue
                    } else {
                        localValue = newValue
                    }
                } else {
                    localValue = newValue
                }
                pendingCommit = localValue
                onPreview(localValue)
                lastPrev.floatValue = newValue
            },
            onValueChangeFinished = {
                pendingCommit = null
                if (localValue != lastCommittedValue) {
                    lastCommittedValue = localValue
                    onChange(localValue)
                }
            },
            valueRange = range,
            showKeyPoints = false,
            detents = detents,
        )
        SliderDetentLabels(detents, range, if (LocalDemoScene.current != null) DemoSliderInset else if (LocalIosStyle.current) 20f else 10f)
    }
    }
}

@Composable
internal fun SliderNumberInputDialog(
    title: String,
    currentValue: Float,
    range: ClosedFloatingPointRange<Float>,
    suffix: String = "",
    allowDecimal: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: (Float) -> Unit,
) {
    val initialText = remember(currentValue, allowDecimal) {
        if (allowDecimal) "%.1f".format(currentValue).removeSuffix(".0")
        else "${currentValue.roundToInt()}"
    }
    var fieldValue by remember(initialText) {
        mutableStateOf(TextFieldValue(initialText, TextRange(0, initialText.length)))
    }
    var invalid by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    val minLabel = if (allowDecimal) "%.1f".format(range.start).removeSuffix(".0") else "${range.start.roundToInt()}"
    val maxLabel = if (allowDecimal) "%.1f".format(range.endInclusive).removeSuffix(".0") else "${range.endInclusive.roundToInt()}"
    val submit = {
        val parsed = fieldValue.text.trim().toFloatOrNull()
        if (parsed == null || !parsed.isFinite()) {
            invalid = true
        } else {
            val clamped = parsed.coerceIn(range.start, range.endInclusive)
            onConfirm(if (allowDecimal) clamped else clamped.roundToInt().toFloat())
            onDismiss()
        }
    }
    Dialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer)
                .padding(20.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    title,
                    style = MiuixTheme.textStyles.title4,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "输入数值（范围：$minLabel ~ $maxLabel${suffix.trim()}）",
                    style = MiuixTheme.textStyles.body2,
                    color = if (invalid) Color(0xFFD93025) else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MiuixTheme.colorScheme.surface)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicTextField(
                            value = fieldValue,
                            onValueChange = { next ->
                                val filtered = next.text.filter { ch ->
                                    ch.isDigit() || (allowDecimal && ch == '.') || (range.start < 0f && ch == '-')
                                }
                                fieldValue = if (filtered == next.text) next else next.copy(text = filtered)
                                invalid = false
                            },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = MiuixTheme.colorScheme.onSurface,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                            cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = if (allowDecimal) KeyboardType.Decimal else KeyboardType.Number,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(onDone = { submit() }),
                            modifier = Modifier.weight(1f).focusRequester(focusRequester),
                        )
                        if (suffix.isNotBlank()) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                suffix.trim(),
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TextButton(
                        text = "取消",
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        text = "确定",
                        onClick = submit,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun MiuixList(
    padding: PaddingValues,
    state: androidx.compose.foundation.lazy.LazyListState = androidx.compose.foundation.lazy.rememberLazyListState(),
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    LazyColumn(
        userScrollEnabled = LocalManagerSliderGesture.current?.active != true,
        modifier = Modifier
            .fillMaxSize(),
        state = state,
        contentPadding = PaddingValues(
            start = managerInset(),
            end = managerInset(),
            top = padding.calculateTopPadding() + 4.dp,
            bottom = padding.calculateBottomPadding() + 12.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(if (LocalDemoScene.current != null) 20.dp else 12.dp),
        content = content,
    )
}
