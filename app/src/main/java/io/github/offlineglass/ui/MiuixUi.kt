package io.github.offlineglass.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.github.offlineglass.config.ManagerSettings
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme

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
        if (next.glassmioEnabled && next.glasmioFace != previewGlass.glasmioFace) {
            actions.previewGlassConfig(next)
        }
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
    val entryTarget = detailRoute?.let(HyperOsApps::targetForRoute)
    val surfaceColor = MiuixTheme.colorScheme.surface
    val scene = rememberManagerGlasmioScene(surfaceColor)
    val pageScene = scene.takeIf { settings.liquidGlassEnabled && !settings.solidBarEnabled }
    val glasmioScene = pageScene.takeIf { settings.glass.glassmioEnabled }
    val glassBackdrop = rememberLayerBackdrop {
        drawRect(surfaceColor)
        drawContent()
    }
    val pagerState = rememberManagerPagerState(selectedPage) { page ->
        if (page != ManagerPage.HOME) homeSubpageName = ManagerHomeSubpage.NONE.name
        onSelectedPage(page)
    }
    CompositionLocalProvider(LocalDemoScene provides pageScene) {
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
                                page == ManagerPage.HOME && homeSubpage != ManagerHomeSubpage.NONE ->
                                    ({ homeSubpageName = ManagerHomeSubpage.NONE.name })
                                page == ManagerPage.APPS && entryTarget != null ->
                                    ({ entryTargetKey = SystemUiSection.parentRoute(entryTargetKey) })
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
                    if (selectedPage != ManagerPage.APPS || detailRoute != SystemUiSection.SHADE.route) {
                        ManagerBottomBarVisibility(
                            visible = !(selectedPage == ManagerPage.APPS && entryTarget != null),
                            heightDp = managerBottomBarSlotHeight(previewGlass),
                        ) {
                            if (selectedPage != ManagerPage.HOME || homeSubpage == ManagerHomeSubpage.NONE) {
                                dock(previewGlass) {
                                    ManagerGlassBottomBar(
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
                                    )
                                }
                            }
                        }
                    }
                },
                popupHost = {},
            ) { innerPadding ->
                ManagerPageScene(
                    scene,
                    innerPadding,
                    bottomBlur = settings.glass.bottomGradientBlurEnabled &&
                        (selectedPage != ManagerPage.HOME || homeSubpage == ManagerHomeSubpage.NONE) &&
                        (selectedPage != ManagerPage.APPS || (entryTarget == null && detailRoute != SystemUiSection.SHADE.route)),
                    pageModifier = if (glasmioScene == null) Modifier.layerBackdrop(glassBackdrop) else Modifier,
                ) {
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
                                    MiuixHome(settings, innerPadding) { homeSubpageName = it.name }
                                } else {
                                    MiuixHomeSubpage(route, innerPadding)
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
