package io.github.offlineglass.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.aritxonly.myhypermodifier.BackdropCaptureCadence
import com.aritxonly.myhypermodifier.HyperModifierPrefs
import com.aritxonly.myhypermodifier.HyperModifierSettingsStore
import com.aritxonly.myhypermodifier.LockscreenBottomPolicy
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.config.ManagerSettings
import io.github.offlineglass.targets.TargetSpec
import io.github.offlineglass.ui.ManagerArrowPreference as ArrowPreference
import io.github.offlineglass.ui.ManagerStyleCard as MCard
import io.github.offlineglass.ui.ManagerStyleSwitchPreference as MSwitchPreference

internal const val HM_ROUTE_PREFIX = "hm/"
internal const val HM_COMMON_ROUTE = "hm/__common__"
internal const val HYPERMODIFIER_GITHUB_URL = "https://github.com/AritxOnly/HyperModifier"

internal data class HmAppEntry(
    val packageName: String,
    val displayName: String,
    val category: String,
    val readEnabled: (HyperModifierPrefs) -> Boolean,
    val writeEnabled: (HyperModifierPrefs, Boolean) -> HyperModifierPrefs,
)

internal val hyperModifierAppEntries: List<HmAppEntry> = listOf(
    // 仅保留小红书及 LiquidTab 未覆盖的第三方应用（其余全部已切换为 LiquidTab 原版引擎）
    HmAppEntry("com.xingin.xhs", "小红书", "短视频与社区", { it.xhsFloatingNavigationEnabled }, { p, v -> p.copy(xhsFloatingNavigationEnabled = v) }),
    HmAppEntry("com.tencent.mobileqq", "QQ", "社交与支付", { it.qqFloatingNavigationEnabled }, { p, v -> p.copy(qqFloatingNavigationEnabled = v) }),
    HmAppEntry("com.eg.android.AlipayGphone", "支付宝", "社交与支付", { it.alipayFloatingNavigationEnabled }, { p, v -> p.copy(alipayFloatingNavigationEnabled = v) }),
    HmAppEntry("com.ss.android.ugc.aweme.lite", "抖音极速版", "短视频与社区", { it.douyinLiteFloatingNavigationEnabled }, { p, v -> p.copy(douyinLiteFloatingNavigationEnabled = v) }),
    HmAppEntry("com.smile.gifmaker", "快手", "短视频与社区", { it.kuaishouFloatingNavigationEnabled }, { p, v -> p.copy(kuaishouFloatingNavigationEnabled = v) }),
    HmAppEntry("com.kuaishou.nebula", "快手极速版", "短视频与社区", { it.kuaishouLiteFloatingNavigationEnabled }, { p, v -> p.copy(kuaishouLiteFloatingNavigationEnabled = v) }),
    HmAppEntry("com.example.piliplus", "PiliPlus", "短视频与社区", { it.piliPlusFloatingNavigationEnabled }, { p, v -> p.copy(piliPlusFloatingNavigationEnabled = v) }),
    HmAppEntry("com.ss.android.ugc.livelite", "抖音商城", "电商与出行", { it.douyinMallFloatingNavigationEnabled }, { p, v -> p.copy(douyinMallFloatingNavigationEnabled = v) }),
    HmAppEntry("cn.com.weilaihui3", "蔚来", "电商与出行", { it.nioFloatingNavigationEnabled }, { p, v -> p.copy(nioFloatingNavigationEnabled = v) }),
    HmAppEntry("com.miui.player", "小米音乐", "音乐与音频", { it.miMusicFloatingNavigationEnabled }, { p, v -> p.copy(miMusicFloatingNavigationEnabled = v) }),
)

internal fun hmEntryFor(pkg: String): HmAppEntry? = hyperModifierAppEntries.firstOrNull { it.packageName == pkg }

@Composable
internal fun rememberHyperModifierPrefs(): Pair<HyperModifierPrefs, (HyperModifierPrefs) -> Unit> {
    val context = LocalContext.current
    var prefs by remember { mutableStateOf(HyperModifierSettingsStore.load(context)) }
    val save: (HyperModifierPrefs) -> Unit = { next ->
        prefs = next
        HyperModifierSettingsStore.save(context, next)
    }
    return prefs to save
}

@Composable
internal fun HmSwitchItem(
    miuix: Boolean = true,
    title: String,
    summary: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    MSwitchPreference(title = title, summary = summary, checked = checked, enabled = enabled, onCheckedChange = onCheckedChange)
}

@Composable
internal fun HmCard(miuix: Boolean = true, content: @Composable () -> Unit) {
    MCard(Modifier.fillMaxWidth(), allowTilt = false) { Column { content() } }
}

@Composable
internal fun HmSlider(
    miuix: Boolean = true,
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    suffix: String = "",
    detents: List<SliderDetent> = emptyList(),
    onChange: (Float) -> Unit,
) {
    MiuixEffectSlider(title, value, range, valueSuffix = suffix, detents = detents, onChange = onChange)
}

@Composable
internal fun HmSectionTitle(miuix: Boolean = true, title: String) {
    ManagerCardTitle(title, Modifier.padding(start = 12.dp, top = 6.dp, bottom = 2.dp))
}

/**
 * The 4 requested SystemUI / AOD enhancements cleanly merged from HyperModifier
 * (strictly official stock soft-glass for lockscreen shortcuts — zero custom shader sliders).
 */
@Composable
internal fun SystemUiHyperModifierSection(miuix: Boolean = true) {
    val (prefs, save) = rememberHyperModifierPrefs()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HmSectionTitle(title = "锁屏与息屏（源自 HyperModifier）")
        HmCard {
            HmSwitchItem(
                title = "锁屏 24 小时强制冒号显示",
                summary = "在横向 AllInOne 锁屏时钟中始终显示冒号",
                checked = prefs.forceLockscreenClockColon,
            ) { save(prefs.copy(forceLockscreenClockColon = it)) }
            HmSwitchItem(
                title = "自定义息屏时钟字重",
                summary = "仅调节息屏时钟目标字重，保留原生过渡动画",
                checked = prefs.aodClockWeightEnabled,
            ) { save(prefs.copy(aodClockWeightEnabled = it)) }
            if (prefs.aodClockWeightEnabled) {
                HmSlider(
                    title = "息屏时钟字重",
                    value = prefs.aodClockWeight,
                    range = 100f..700f,
                    detents = listOf(SliderDetent(400f, "400")),
                ) { save(prefs.copy(aodClockWeight = it)) }
            }
            HmSwitchItem(
                title = "锁屏快捷方式柔光玻璃",
                summary = "直接调用系统官方原生柔光玻璃材质（无自定义参数）",
                checked = prefs.lockscreenShortcutSoftGlassEnabled,
            ) { save(prefs.copy(lockscreenShortcutSoftGlassEnabled = it)) }
            if (prefs.lockscreenShortcutSoftGlassEnabled) {
                HmSlider(
                    title = "快捷方式玻璃直径",
                    value = prefs.lockscreenShortcutGlassSize,
                    range = 32f..96f,
                    suffix = " dp",
                    detents = listOf(SliderDetent(LockscreenBottomPolicy.DEFAULT_SIZE, "54")),
                ) { save(prefs.copy(lockscreenShortcutGlassSize = it)) }
            }
        }
        HmSectionTitle(title = "通知底部间距（源自 HyperModifier）")
        HmCard {
            HmSwitchItem(
                title = "自定义锁屏通知底部距离",
                summary = "调整锁屏通知堆叠与滚动边界",
                checked = prefs.lockscreenNotificationBottomEnabled,
            ) { save(prefs.copy(lockscreenNotificationBottomEnabled = it)) }
            if (prefs.lockscreenNotificationBottomEnabled) {
                val anchorLabel = if (prefs.lockscreenNotificationBottomAnchor == LockscreenBottomPolicy.SHORTCUTS)
                    "快捷方式玻璃上沿" else "屏幕底边"
                ArrowPreference(
                    title = "底部距离基准",
                    summary = "$anchorLabel（点击切换）",
                    onClick = {
                        val next = if (prefs.lockscreenNotificationBottomAnchor == LockscreenBottomPolicy.SHORTCUTS)
                            LockscreenBottomPolicy.SCREEN else LockscreenBottomPolicy.SHORTCUTS
                        save(prefs.copy(lockscreenNotificationBottomAnchor = next))
                    },
                )
                HmSlider(
                    title = "锁屏通知底部间距",
                    value = prefs.lockscreenNotificationBottomGap,
                    range = 0f..480f,
                    suffix = " dp",
                    detents = listOf(SliderDetent(LockscreenBottomPolicy.DEFAULT_GAP, "24")),
                ) { save(prefs.copy(lockscreenNotificationBottomGap = it)) }
            }
            HmSwitchItem(
                title = "自定义悬浮通知底边距",
                summary = "调整带迷你窗提示条的悬浮通知内容底部间距",
                checked = prefs.headsUpBottomMarginEnabled,
            ) { save(prefs.copy(headsUpBottomMarginEnabled = it)) }
            if (prefs.headsUpBottomMarginEnabled) {
                HmSlider(
                    title = "悬浮通知内容底边距",
                    value = prefs.headsUpBottomMarginDp,
                    range = 0f..32f,
                    suffix = " dp",
                    detents = listOf(SliderDetent(13f, "13")),
                ) { save(prefs.copy(headsUpBottomMarginDp = it)) }
            }
        }
    }
}

/** Clean settings page for LiquidTab's original third-party adapters (YouTube, Xianyu, Meituan). */
@Composable
internal fun LiquidTabThirdPartySettingsPage(
    target: TargetSpec,
    settings: ManagerSettings,
    padding: PaddingValues,
    actions: UiActions,
    miuix: Boolean = true,
) {
    val config = settings.appConfigs[target.packageName] ?: settings.glass
    val enabled = settings.appEnabled[target.packageName] != false
    fun save(value: GlassConfig) = actions.setAppConfig(target.packageName, value)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        userScrollEnabled = LocalManagerSliderGesture.current?.active != true,
        contentPadding = PaddingValues(
            start = managerInset(),
            end = managerInset(),
            top = padding.calculateTopPadding() + 8.dp,
            bottom = padding.calculateBottomPadding() + 16.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            HmCard {
                HmSwitchItem(
                    title = "启用 ${target.displayName} 底栏优化",
                    summary = "使用 LiquidTab 原版液态玻璃底栏引擎",
                    checked = enabled,
                ) { actions.setAppEnabled(target.packageName, it) }
                HmSwitchItem(
                    title = "仅显示图标",
                    summary = "隐藏底部导航文字标签",
                    checked = config.iconOnly,
                ) { save(config.copy(iconOnly = it)) }
                if (target.supportsPostButton) {
                    HmSwitchItem(
                        title = "显示发布/创建按钮",
                        summary = "控制底栏中央发布或创建入口",
                        checked = config.showPostButton,
                    ) { save(config.copy(showPostButton = it)) }
                }
                if (target.key == "meituan_main") {
                    HmSwitchItem(
                        title = "独立小团按钮",
                        summary = "保持美团小团入口独立悬浮",
                        checked = config.meituanDetachedXiaotuan,
                    ) { save(config.copy(meituanDetachedXiaotuan = it)) }
                }
            }
        }
        item {
            HmCard {
                HmSlider(
                    title = "图标缩放",
                    value = config.iconScale * 100f,
                    range = 70f..140f,
                    suffix = "%",
                    detents = listOf(SliderDetent(100f, "100%")),
                ) { save(config.copy(iconScale = it / 100f)) }
                HmSlider(
                    title = "底栏高度",
                    value = config.barHeight,
                    range = GlassConfig.MIN_BAR_HEIGHT..GlassConfig.MAX_BAR_HEIGHT,
                    suffix = " dp",
                    detents = listOf(SliderDetent(56f, "56")),
                ) { save(config.copy(barHeight = it)) }
            }
        }
    }
}

/** Detail page for any merged HyperModifier third-party app bottom bar. */
@Composable
internal fun HyperModifierAppDetailPage(
    route: String,
    padding: PaddingValues,
    miuix: Boolean = true,
) {
    val (prefs, save) = rememberHyperModifierPrefs()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        userScrollEnabled = LocalManagerSliderGesture.current?.active != true,
        contentPadding = PaddingValues(
            start = managerInset(),
            end = managerInset(),
            top = padding.calculateTopPadding() + 8.dp,
            bottom = padding.calculateBottomPadding() + 16.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (route == HM_COMMON_ROUTE) {
            item {
                HmCard {
                    val rateLabel = when (prefs.navigationBackdropRefreshRate) {
                        BackdropCaptureCadence.FOLLOW_DISPLAY -> "跟随屏幕刷新率"
                        else -> "${prefs.navigationBackdropRefreshRate} Hz"
                    }
                    ArrowPreference(
                        title = "底栏背景采样刷新率",
                        summary = "$rateLabel（点击切换，默认 60 Hz 更省电）",
                        onClick = {
                            val options = listOf(60, 90, 120, BackdropCaptureCadence.FOLLOW_DISPLAY)
                            val idx = options.indexOf(prefs.navigationBackdropRefreshRate).coerceAtLeast(0)
                            save(prefs.copy(navigationBackdropRefreshRate = options[(idx + 1) % options.size]))
                        },
                    )
                    HmSlider(
                        title = "隐藏手势条时底栏抬升",
                        value = prefs.hyperGlassifyHiddenNavigationLift,
                        range = 0f..48f,
                        suffix = " dp",
                    ) { save(prefs.copy(hyperGlassifyHiddenNavigationLift = it)) }
                }
            }
            return@LazyColumn
        }
        val entry = hmEntryFor(route.removePrefix(HM_ROUTE_PREFIX)) ?: return@LazyColumn
        item {
            HmCard {
                HmSwitchItem(
                    title = "启用 ${entry.displayName} 悬浮底栏",
                    summary = "源自 HyperModifier HyperGlassify 引擎（${entry.packageName}）",
                    checked = entry.readEnabled(prefs),
                ) { save(entry.writeEnabled(prefs, it)) }
            }
        }
        item {
            when (entry.packageName) {
                "com.tencent.mobileqq" -> HmCard {
                    HmSwitchItem(title = "显示未读角标", summary = "", checked = prefs.qqNavigationBadgesEnabled) { save(prefs.copy(qqNavigationBadgesEnabled = it)) }
                }
                "cn.com.weilaihui3" -> HmCard {
                    HmSwitchItem(title = "显示朋友", summary = "", checked = prefs.nioFriendsTabVisible) { save(prefs.copy(nioFriendsTabVisible = it)) }
                    HmSwitchItem(title = "显示发现", summary = "", checked = prefs.nioDiscoverTabVisible) { save(prefs.copy(nioDiscoverTabVisible = it)) }
                    HmSwitchItem(title = "显示爱车", summary = "", checked = prefs.nioCarTabVisible) { save(prefs.copy(nioCarTabVisible = it)) }
                    HmSwitchItem(title = "显示商城", summary = "", checked = prefs.nioMallTabVisible) { save(prefs.copy(nioMallTabVisible = it)) }
                    HmSwitchItem(title = "显示我的", summary = "", checked = prefs.nioMineTabVisible) { save(prefs.copy(nioMineTabVisible = it)) }
                }
            }
        }
    }
}

/** Shared SystemUI background blur / shade scale / header gradient blur controls. */
@Composable
internal fun SystemUiBlurAndHeaderSection(
    config: GlassConfig,
    save: (GlassConfig) -> Unit,
    miuix: Boolean = true,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HmSectionTitle(title = "背景与模糊")
        HmCard {
            HmSlider(
                title = "全局背景模糊度\n100% 为系统原生强度",
                value = config.systemUiBlurFraction * 100f,
                range = 0f..200f,
                suffix = "%",
                detents = listOf(SliderDetent(100f, "100%")),
            ) { save(config.copy(systemUiBlurFraction = it / 100f)) }
            HmSwitchItem(
                title = "通知/控制中心背景缩放",
                summary = "开启后可调节下拉背景模糊缩放程度",
                checked = config.systemUiShadeBackgroundScaleEnabled,
            ) { save(config.copy(systemUiShadeBackgroundScaleEnabled = it)) }
            if (config.systemUiShadeBackgroundScaleEnabled) {
                HmSlider(
                    title = "背景缩放程度\n100% 为系统原生",
                    value = config.systemUiShadeBackgroundScalePercent.toFloat(),
                    range = 0f..200f,
                    suffix = "%",
                    detents = listOf(SliderDetent(100f, "100%")),
                ) { save(config.copy(systemUiShadeBackgroundScalePercent = it.toInt())) }
            }
            HmSwitchItem(
                title = "启用头部渐变模糊",
                summary = "调用 HyperOS 4 原生 ShadeHeaderClipController 头部渐变模糊",
                checked = config.systemUiHeaderGradientBlur,
            ) { save(config.copy(systemUiHeaderGradientBlur = it)) }
            HmSwitchItem(
                title = "统一焦点通知和媒体通知取色",
                summary = "让焦点通知与媒体通知的液态玻璃/模糊取色与普通通知保持一致（事件驱动，零额外开销）",
                checked = config.systemUiUnifyFocusMediaTint,
            ) { save(config.copy(systemUiUnifyFocusMediaTint = it)) }
        }
        HmSectionTitle(title = "氛围光效与取色（源自 XiaomiHelper）")
        HmCard {
            HmSwitchItem(
                title = "媒体通知氛围光效",
                summary = "为通知中心媒体卡片添加流动氛围光效，严格匹配 Glasmio G2 连续圆角（关闭时不挂载任何 Hook）",
                checked = config.systemUiMediaAmbientLight,
            ) { save(config.copy(systemUiMediaAmbientLight = it)) }
            HmSwitchItem(
                title = "超级岛氛围光效",
                summary = "为超级岛媒体卡片添加流动氛围光效，严格匹配 Glasmio G2 连续圆角（关闭时不挂载任何 Hook）",
                checked = config.systemUiIslandAmbientLight,
            ) { save(config.copy(systemUiIslandAmbientLight = it)) }
            if (config.systemUiMediaAmbientLight || config.systemUiIslandAmbientLight) {
                HmSwitchItem(
                    title = "优化取色（媒体通知与超级岛）",
                    summary = "使用 48×48 HSV 12 色相桶算法提取专辑封面主色，同时应用于媒体通知和超级岛",
                    checked = config.systemUiAmbientLightColorOpt,
                ) { save(config.copy(systemUiAmbientLightColorOpt = it)) }
            }
        }
    }
}
