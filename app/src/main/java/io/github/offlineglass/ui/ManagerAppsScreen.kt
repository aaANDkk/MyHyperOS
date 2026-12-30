package io.github.offlineglass.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import btm.m.os4.systemuihook.HyperChangerSettingsStore
import io.github.offlineglass.BuildConfig
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.config.ManagerSettings
import io.github.offlineglass.hook.adapters.securitycenter.SECURITY_KEY
import io.github.offlineglass.targets.AppCatalog
import io.github.offlineglass.targets.TargetSpec
import io.github.offlineglass.ui.ManagerArrowPreference as ArrowPreference
import io.github.offlineglass.ui.ManagerStyleCard as Card
import io.github.offlineglass.ui.ManagerStyleSwitchPreference as SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun MiuixApps(
    settings: ManagerSettings,
    padding: PaddingValues,
    actions: UiActions,
    isActive: Boolean,
    entryTargetKey: String?,
    onEntryTargetChange: (String?) -> Unit,
) {
    val listState = rememberSaveableStateHolder()
    BackHandler(enabled = isActive && entryTargetKey != null) {
        onEntryTargetChange(SystemUiSection.parentRoute(entryTargetKey))
    }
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
            when {
                key == null -> listState.SaveableStateProvider("apps") {
                    MiuixAppList(settings, padding, actions, "", onEntryTargetChange)
                }
                key == HyperOsApps.route -> {
                    if (HyperOsApps.isVisible(settings.installedPackages)) {
                        listState.SaveableStateProvider("hyperos") {
                            MiuixAppList(
                                settings,
                                padding,
                                actions,
                                "",
                                { child -> onEntryTargetChange(child?.let { "${HyperOsApps.route}/$it" }) },
                                insideHyperOs = true,
                            )
                        }
                    }
                }
                key == SYSTEM_FRAMEWORK_ROUTE ->
                    SystemFrameworkSettingsPage(padding) { onEntryTargetChange(APPLOCKR_ROUTE) }
                key == SYSTEM_SETTINGS_ROUTE ->
                    SystemSettingsPage(padding)
                key == APPLOCKR_ROUTE ->
                    AppLockRSettingsPage(padding)
                key.startsWith(HM_ROUTE_PREFIX) ->
                    HyperModifierAppDetailPage(key, padding)
                key.startsWith(HC_ROUTE_PREFIX) ->
                    HyperChangerAppDetailPage(key, padding)
                else -> {
                    val target = AppCatalog.uiTargets.firstOrNull { it.key == key.substringBefore('/') }
                    if (target != null) {
                        when {
                            key == SECURITY_KEY -> ManagerSettingsList(padding) {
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
                            }
                            BuildConfig.INCLUDE_SYSTEM_UI && target.key == "systemui" ->
                                MiuixSystemUiSettings(target, settings, padding, actions, SystemUiSection.forRoute(key), openDetail)
                            target.packageName in HyperOsApps.liquidTabThirdPartyPackages ->
                                LiquidTabThirdPartySettingsPage(target, settings, padding, actions)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MiuixAppList(
    settings: ManagerSettings,
    padding: PaddingValues,
    actions: UiActions,
    query: String,
    onEntryTargetChange: (String?) -> Unit,
    insideHyperOs: Boolean = false,
) {
    val (hmPrefs, saveHmPrefs) = rememberHyperModifierPrefs()
    val (hcRevision, bumpHcRevision) = rememberHyperChangerRevision()
    val hcContext = LocalContext.current
    val hcPrefs = remember(hcContext) { HyperChangerSettingsStore.prefs(hcContext) }
    val (appLockRPrefs, saveAppLockRPrefs) = rememberAppLockRPrefs()
    val (sysSettingsPrefs, saveSysSettingsPrefs) = rememberSystemSettingsPrefs()
    val allTargets = remember(query, insideHyperOs, settings.installedPackages, settings.language) {
        HyperOsApps.listTargets(settings, query, insideHyperOs)
    }
    val systemPkgSet = remember { HyperOsApps.systemPackages.toSet() }
    val systemTargets = remember(allTargets) { allTargets.filter { it.packageName in systemPkgSet } }
    val ltThirdParty = remember(allTargets, insideHyperOs) {
        if (insideHyperOs) emptyList() else allTargets.filter { it.packageName !in systemPkgSet }
    }
    val matchesLocalized: (String, String, String) -> Boolean = { name, pkg, category ->
        query.isBlank() ||
            name.contains(query, true) ||
            ManagerTranslations.translate(name, settings.language).contains(query, true) ||
            pkg.contains(query, true) ||
            category.contains(query, true) ||
            ManagerTranslations.translate(category, settings.language).contains(query, true)
    }
    val hmGroups = remember(query, insideHyperOs, settings.language) {
        if (insideHyperOs) emptyList()
        else hyperModifierAppEntries
            .filter { matchesLocalized(it.displayName, it.packageName, it.category) }
            .groupBy { it.category }
            .entries.toList()
    }
    val hcGroups = remember(query, insideHyperOs, settings.language) {
        if (insideHyperOs) emptyList()
        else hyperChangerAppEntries
            .filter { matchesLocalized(it.displayName, it.packageName, it.category) }
            .groupBy { it.category }
            .entries.toList()
    }
    val listState = rememberLazyListState()
    val iconShift = if (LocalDemoScene.current != null) appIconInset - 16.dp else 0.dp
    ManagerSettingsList(padding, state = listState) {
        if (systemTargets.isNotEmpty()) {
            item(key = "header_system") { HmSectionTitle("小米系统组件") }
            items(systemTargets, key = { "sys_" + it.packageName }) { target ->
                Card(Modifier.fillMaxWidth(), allowTilt = false) {
                    ArrowPreference(
                        title = target.displayName,
                        summary = target.packageName,
                        startAction = {
                            AppIcon(target.packageName, target.displayName, Modifier.offset(x = iconShift).padding(end = 8.dp))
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
                                AppIcon("com.android.settings", "系统设置", Modifier.offset(x = iconShift).padding(end = 8.dp))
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
                                AppIcon("android", "系统框架", Modifier.offset(x = iconShift).padding(end = 8.dp))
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
            item(key = "header_lt_3p") { HmSectionTitle("第三方底栏优化（LiquidTab 原版引擎）") }
            items(ltThirdParty, key = { "lt_" + it.packageName }) { target ->
                Card(Modifier.fillMaxWidth(), allowTilt = false) {
                    ArrowPreference(
                        title = target.displayName,
                        summary = settings.displayVersion(target.packageName) ?: target.packageName,
                        startAction = {
                            AppIcon(target.packageName, target.displayName, Modifier.offset(x = iconShift).padding(end = 8.dp))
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
            item(key = "header_hm_$category") { HmSectionTitle("$category（HyperModifier 引擎）") }
            items(entries, key = { "hm_" + it.packageName }) { entry ->
                Card(Modifier.fillMaxWidth(), allowTilt = false) {
                    ArrowPreference(
                        title = entry.displayName,
                        summary = entry.packageName,
                        startAction = {
                            AppIcon(entry.packageName, entry.displayName, Modifier.offset(x = iconShift).padding(end = 8.dp))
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
            item(key = "header_hc_$category") { HmSectionTitle("$category（HyperChanger 引擎）") }
            items(entries, key = { "hc_" + it.packageName }) { entry ->
                val hcChecked = remember(hcRevision, entry.packageName) {
                    HyperChangerSettingsStore.isEnabled(hcPrefs, entry.packageName)
                }
                Card(Modifier.fillMaxWidth(), allowTilt = false) {
                    ArrowPreference(
                        title = entry.displayName,
                        summary = entry.packageName,
                        startAction = {
                            AppIcon(entry.packageName, entry.displayName, Modifier.offset(x = iconShift).padding(end = 8.dp))
                        },
                        endActions = {
                            ManagerStyleSwitch(
                                checked = hcChecked,
                                onCheckedChange = {
                                    HyperChangerSettingsStore.setEnabled(hcContext, entry.packageName, it)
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
    ManagerSettingsList(padding) {
        item(key = "header_corners") { HmSectionTitle("圆角优化") }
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
                MiuixEffectSlider(
                    "通知卡片圆角大小",
                    config.systemUiNotificationCornerPercent,
                    0f..200f,
                    detents = listOf(SliderDetent(100f, "100%")),
                    valueSuffix = "%",
                ) {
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
            SystemUiBlurAndHeaderSection(config, ::save)
        }
        item(key = "systemui_hm_extras") {
            SystemUiHyperModifierSection()
        }
    }
}
