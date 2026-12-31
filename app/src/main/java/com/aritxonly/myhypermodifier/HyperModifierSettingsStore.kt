package com.aritxonly.myhypermodifier

import android.content.Context
import android.content.SharedPreferences

/**
 * Clean manager-side state and persistence for merged HyperModifier features:
 * - 5 SystemUI / AOD features (24h lockscreen colon, AOD clock weight, stock soft-glass shortcuts,
 *   lockscreen notification bottom spacing, heads-up notification bottom spacing)
 * - All HyperModifier third-party bottom bars (excluding Meituan & Xianyu, which use LiquidTab)
 */
data class HyperModifierPrefs(
    val moduleHooksEnabled: Boolean = true,
    // 5 SystemUI / AOD features
    val forceLockscreenClockColon: Boolean = false,
    val aodClockWeightEnabled: Boolean = false,
    val aodClockWeight: Float = 400f,
    val lockscreenShortcutSoftGlassEnabled: Boolean = false,
    val lockscreenShortcutGlassSize: Float = LockscreenBottomPolicy.DEFAULT_SIZE,
    val lockscreenNotificationBottomEnabled: Boolean = false,
    val lockscreenNotificationBottomAnchor: Int = LockscreenBottomPolicy.SCREEN,
    val lockscreenNotificationBottomGap: Float = LockscreenBottomPolicy.DEFAULT_GAP,
    val headsUpBottomMarginEnabled: Boolean = false,
    val headsUpBottomMarginDp: Float = 13f,
    // Shared navigation bar options
    val navigationBackdropRefreshRate: Int = 60,
    val hyperGlassifyHiddenNavigationLift: Float = 0f,
    // Third-party bottom bars (HyperModifier)
    val weChatFloatingNavigationEnabled: Boolean = false,
    val weChatNavigationBadgesEnabled: Boolean = true,
    val qqFloatingNavigationEnabled: Boolean = false,
    val qqNavigationBadgesEnabled: Boolean = true,
    val alipayFloatingNavigationEnabled: Boolean = false,
    val douyinFloatingNavigationEnabled: Boolean = false,
    val douyinLiteFloatingNavigationEnabled: Boolean = false,
    val kuaishouFloatingNavigationEnabled: Boolean = false,
    val kuaishouLiteFloatingNavigationEnabled: Boolean = false,
    val xhsFloatingNavigationEnabled: Boolean = false,
    val bilibiliFloatingNavigationEnabled: Boolean = false,
    val bilibiliNavigationBadgesEnabled: Boolean = true,
    val bilibiliHomeTabVisible: Boolean = true,
    val bilibiliFollowTabVisible: Boolean = true,
    val bilibiliDynamicTabVisible: Boolean = true,
    val bilibiliPublishButtonVisible: Boolean = true,
    val bilibiliMallTabVisible: Boolean = true,
    val bilibiliMineTabVisible: Boolean = true,
    val piliPlusFloatingNavigationEnabled: Boolean = false,
    val taobaoFloatingNavigationEnabled: Boolean = false,
    val jingdongFloatingNavigationEnabled: Boolean = false,
    val pinduoduoFloatingNavigationEnabled: Boolean = false,
    val douyinMallFloatingNavigationEnabled: Boolean = false,
    val cainiaoFloatingNavigationEnabled: Boolean = false,
    val amapFloatingNavigationEnabled: Boolean = false,
    val amapMiuixIconsEnabled: Boolean = false,
    val amapMonochromeIconsEnabled: Boolean = false,
    val amapHideLongPressVoiceTabEnabled: Boolean = false,
    val qqMusicFloatingNavigationEnabled: Boolean = false,
    val spotifyFloatingNavigationEnabled: Boolean = false,
    val spotifyFavoriteButtonEnabled: Boolean = true,
    val spotifyShuffleButtonEnabled: Boolean = false,
    val miMusicFloatingNavigationEnabled: Boolean = false,
    val xiaomiHealthFloatingNavigationEnabled: Boolean = false,
    val xiaomiHealthMiuixIconsEnabled: Boolean = false,
    val xiaomiHealthMonochromeIconsEnabled: Boolean = false,
    val miHomeFloatingNavigationEnabled: Boolean = false,
    val miHomeFloatingSelectionEnabled: Boolean = false,
    val miHomeMiuixIconsEnabled: Boolean = false,
    val miHomeNavigationBadgesEnabled: Boolean = true,
    val miHomeHiddenTabs: Int = 0,
    val xiaomiCommunityFloatingNavigationEnabled: Boolean = false,
    val xiaomiCommunityMiuixIconsEnabled: Boolean = false,
    val xiaomiCommunityMonochromeIconsEnabled: Boolean = false,
    val xiaomiCommunityNavigationBadgesEnabled: Boolean = true,
    val marketFloatingNavigationEnabled: Boolean = false,
    val marketMiuixIconsEnabled: Boolean = false,
    val marketMonochromeIconsEnabled: Boolean = false,
    val marketNavigationBadgesEnabled: Boolean = true,
    val marketHideGamesTab: Boolean = false,
    val marketHideRankingsTab: Boolean = false,
    val marketHideProfileTab: Boolean = false,
    val nioFloatingNavigationEnabled: Boolean = false,
    val nioFriendsTabVisible: Boolean = true,
    val nioDiscoverTabVisible: Boolean = true,
    val nioCarTabVisible: Boolean = true,
    val nioMallTabVisible: Boolean = true,
    val nioMineTabVisible: Boolean = true,
)

object HyperModifierSettingsStore {
    const val PREFS_NAME = "modifier_settings"

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(context: Context): HyperModifierPrefs {
        val p = prefs(context)
        return HyperModifierPrefs(
            moduleHooksEnabled = p.getBoolean("module_hooks_enabled", true),
            forceLockscreenClockColon = p.getBoolean("force_lockscreen_clock_colon", false),
            aodClockWeightEnabled = p.getBoolean("aod_clock_weight_enabled", false),
            aodClockWeight = p.getFloat("aod_clock_weight", 400f).coerceIn(100f, 700f),
            lockscreenShortcutSoftGlassEnabled = p.getBoolean("lockscreen_shortcut_soft_glass_enabled", false),
            lockscreenShortcutGlassSize = LockscreenBottomPolicy.size(p.getFloat("lockscreen_shortcut_glass_size", LockscreenBottomPolicy.DEFAULT_SIZE)),
            lockscreenNotificationBottomEnabled = p.getBoolean("lockscreen_notification_bottom_enabled", false),
            lockscreenNotificationBottomAnchor = LockscreenBottomPolicy.anchor(p.getInt("lockscreen_notification_bottom_anchor", LockscreenBottomPolicy.SCREEN)),
            lockscreenNotificationBottomGap = LockscreenBottomPolicy.gap(p.getFloat("lockscreen_notification_bottom_gap", LockscreenBottomPolicy.DEFAULT_GAP)),
            headsUpBottomMarginEnabled = p.getBoolean("heads_up_bottom_margin_enabled", false),
            headsUpBottomMarginDp = p.getFloat("heads_up_bottom_margin_dp", 13f).coerceIn(0f, 32f),
            navigationBackdropRefreshRate = BackdropCaptureCadence.normalize(p.getInt("navigation_backdrop_refresh_rate", 60)),
            hyperGlassifyHiddenNavigationLift = p.getFloat("hyperglassify_hidden_navigation_lift", 0f).coerceIn(0f, 48f),
            weChatFloatingNavigationEnabled = p.getBoolean("wechat_floating_navigation_enabled", false),
            weChatNavigationBadgesEnabled = p.getBoolean("wechat_navigation_badges_enabled", true),
            qqFloatingNavigationEnabled = p.getBoolean("qq_floating_navigation_enabled", false),
            qqNavigationBadgesEnabled = p.getBoolean("qq_navigation_badges_enabled", true),
            alipayFloatingNavigationEnabled = p.getBoolean("alipay_floating_navigation_enabled", false),
            douyinFloatingNavigationEnabled = p.getBoolean("douyin_floating_navigation_enabled", false),
            douyinLiteFloatingNavigationEnabled = p.getBoolean("douyin_lite_floating_navigation_enabled", false),
            kuaishouFloatingNavigationEnabled = p.getBoolean("kuaishou_floating_navigation_enabled", false),
            kuaishouLiteFloatingNavigationEnabled = p.getBoolean("kuaishou_lite_floating_navigation_enabled", false),
            xhsFloatingNavigationEnabled = p.getBoolean("xhs_floating_navigation_enabled", false),
            bilibiliFloatingNavigationEnabled = p.getBoolean("bilibili_floating_navigation_enabled", false),
            bilibiliNavigationBadgesEnabled = p.getBoolean("bilibili_navigation_badges_enabled", true),
            bilibiliHomeTabVisible = p.getBoolean("bilibili_home_tab_visible", true),
            bilibiliFollowTabVisible = p.getBoolean("bilibili_follow_tab_visible", true),
            bilibiliDynamicTabVisible = p.getBoolean("bilibili_dynamic_tab_visible", true),
            bilibiliPublishButtonVisible = p.getBoolean("bilibili_publish_button_visible", true),
            bilibiliMallTabVisible = p.getBoolean("bilibili_mall_tab_visible", true),
            bilibiliMineTabVisible = p.getBoolean("bilibili_mine_tab_visible", true),
            piliPlusFloatingNavigationEnabled = p.getBoolean("piliplus_floating_navigation_enabled", false),
            taobaoFloatingNavigationEnabled = p.getBoolean("taobao_floating_navigation_enabled", false),
            jingdongFloatingNavigationEnabled = p.getBoolean("jingdong_floating_navigation_enabled", false),
            pinduoduoFloatingNavigationEnabled = p.getBoolean("pinduoduo_floating_navigation_enabled", false),
            douyinMallFloatingNavigationEnabled = p.getBoolean("douyin_mall_floating_navigation_enabled", false),
            cainiaoFloatingNavigationEnabled = p.getBoolean("cainiao_floating_navigation_enabled", false),
            amapFloatingNavigationEnabled = p.getBoolean("amap_floating_navigation_enabled", false),
            amapMiuixIconsEnabled = p.getBoolean("amap_miuix_icons_enabled", false),
            amapMonochromeIconsEnabled = p.getBoolean("amap_monochrome_icons_enabled", false),
            amapHideLongPressVoiceTabEnabled = p.getBoolean("amap_hide_long_press_voice_tab_enabled", false),
            qqMusicFloatingNavigationEnabled = p.getBoolean("qq_music_floating_navigation_enabled", false),
            spotifyFloatingNavigationEnabled = p.getBoolean("spotify_floating_navigation_enabled", false),
            spotifyFavoriteButtonEnabled = p.getBoolean("spotify_favorite_button_enabled", true),
            spotifyShuffleButtonEnabled = p.getBoolean("spotify_shuffle_button_enabled", false),
            miMusicFloatingNavigationEnabled = p.getBoolean("mi_music_floating_navigation_enabled", false),
            xiaomiHealthFloatingNavigationEnabled = p.getBoolean("xiaomi_health_floating_navigation_enabled", false),
            xiaomiHealthMiuixIconsEnabled = p.getBoolean("xiaomi_health_miuix_icons_enabled", false),
            xiaomiHealthMonochromeIconsEnabled = p.getBoolean("xiaomi_health_monochrome_icons_enabled", false),
            miHomeFloatingNavigationEnabled = p.getBoolean("mi_home_floating_navigation_enabled", false),
            miHomeFloatingSelectionEnabled = p.getBoolean("mi_home_floating_selection_enabled", false),
            miHomeMiuixIconsEnabled = p.getBoolean("mi_home_miuix_icons_enabled", false),
            miHomeNavigationBadgesEnabled = p.getBoolean("mi_home_navigation_badges_enabled", true),
            miHomeHiddenTabs = p.getInt("mi_home_hidden_tabs", 0),
            xiaomiCommunityFloatingNavigationEnabled = p.getBoolean("xiaomi_community_floating_navigation_enabled", false),
            xiaomiCommunityMiuixIconsEnabled = p.getBoolean("xiaomi_community_miuix_icons_enabled", false),
            xiaomiCommunityMonochromeIconsEnabled = p.getBoolean("xiaomi_community_monochrome_icons_enabled", false),
            xiaomiCommunityNavigationBadgesEnabled = p.getBoolean("xiaomi_community_navigation_badges_enabled", true),
            marketFloatingNavigationEnabled = p.getBoolean("market_floating_navigation_enabled", false),
            marketMiuixIconsEnabled = p.getBoolean("market_miuix_icons_enabled", false),
            marketMonochromeIconsEnabled = p.getBoolean("market_monochrome_icons_enabled", false),
            marketNavigationBadgesEnabled = p.getBoolean("market_navigation_badges_enabled", true),
            marketHideGamesTab = p.getBoolean("market_hide_games_tab", false),
            marketHideRankingsTab = p.getBoolean("market_hide_rankings_tab", false),
            marketHideProfileTab = p.getBoolean("market_hide_profile_tab", false),
            nioFloatingNavigationEnabled = p.getBoolean("nio_floating_navigation_enabled", false),
            nioFriendsTabVisible = p.getBoolean("nio_friends_tab_visible", true),
            nioDiscoverTabVisible = p.getBoolean("nio_discover_tab_visible", true),
            nioCarTabVisible = p.getBoolean("nio_car_tab_visible", true),
            nioMallTabVisible = p.getBoolean("nio_mall_tab_visible", true),
            nioMineTabVisible = p.getBoolean("nio_mine_tab_visible", true),
        )
    }

    fun save(context: Context, value: HyperModifierPrefs) {
        val p = prefs(context)
        p.edit()
            .putLong("hm_revision", p.getLong("hm_revision", 0L) + 1L)
            .putBoolean("module_hooks_enabled", value.moduleHooksEnabled)
            .putBoolean("force_lockscreen_clock_colon", value.forceLockscreenClockColon)
            .putBoolean("aod_clock_weight_enabled", value.aodClockWeightEnabled)
            .putFloat("aod_clock_weight", value.aodClockWeight.coerceIn(100f, 700f))
            .putBoolean("lockscreen_shortcut_soft_glass_enabled", value.lockscreenShortcutSoftGlassEnabled)
            .putFloat("lockscreen_shortcut_glass_size", LockscreenBottomPolicy.size(value.lockscreenShortcutGlassSize))
            .putBoolean("lockscreen_notification_bottom_enabled", value.lockscreenNotificationBottomEnabled)
            .putInt("lockscreen_notification_bottom_anchor", LockscreenBottomPolicy.anchor(value.lockscreenNotificationBottomAnchor))
            .putFloat("lockscreen_notification_bottom_gap", LockscreenBottomPolicy.gap(value.lockscreenNotificationBottomGap))
            .putBoolean("heads_up_bottom_margin_enabled", value.headsUpBottomMarginEnabled)
            .putFloat("heads_up_bottom_margin_dp", value.headsUpBottomMarginDp.coerceIn(0f, 32f))
            .putInt("navigation_backdrop_refresh_rate", BackdropCaptureCadence.normalize(value.navigationBackdropRefreshRate))
            .putFloat("hyperglassify_hidden_navigation_lift", value.hyperGlassifyHiddenNavigationLift.coerceIn(0f, 48f))
            .putBoolean("wechat_floating_navigation_enabled", value.weChatFloatingNavigationEnabled)
            .putBoolean("wechat_navigation_badges_enabled", value.weChatNavigationBadgesEnabled)
            .putBoolean("qq_floating_navigation_enabled", value.qqFloatingNavigationEnabled)
            .putBoolean("qq_navigation_badges_enabled", value.qqNavigationBadgesEnabled)
            .putBoolean("alipay_floating_navigation_enabled", value.alipayFloatingNavigationEnabled)
            .putBoolean("douyin_floating_navigation_enabled", value.douyinFloatingNavigationEnabled)
            .putBoolean("douyin_lite_floating_navigation_enabled", value.douyinLiteFloatingNavigationEnabled)
            .putBoolean("kuaishou_floating_navigation_enabled", value.kuaishouFloatingNavigationEnabled)
            .putBoolean("kuaishou_lite_floating_navigation_enabled", value.kuaishouLiteFloatingNavigationEnabled)
            .putBoolean("xhs_floating_navigation_enabled", value.xhsFloatingNavigationEnabled)
            .putBoolean("bilibili_floating_navigation_enabled", value.bilibiliFloatingNavigationEnabled)
            .putBoolean("bilibili_navigation_badges_enabled", value.bilibiliNavigationBadgesEnabled)
            .putBoolean("bilibili_home_tab_visible", value.bilibiliHomeTabVisible)
            .putBoolean("bilibili_follow_tab_visible", value.bilibiliFollowTabVisible)
            .putBoolean("bilibili_dynamic_tab_visible", value.bilibiliDynamicTabVisible)
            .putBoolean("bilibili_publish_button_visible", value.bilibiliPublishButtonVisible)
            .putBoolean("bilibili_mall_tab_visible", value.bilibiliMallTabVisible)
            .putBoolean("bilibili_mine_tab_visible", value.bilibiliMineTabVisible)
            .putBoolean("piliplus_floating_navigation_enabled", value.piliPlusFloatingNavigationEnabled)
            .putBoolean("taobao_floating_navigation_enabled", value.taobaoFloatingNavigationEnabled)
            .putBoolean("jingdong_floating_navigation_enabled", value.jingdongFloatingNavigationEnabled)
            .putBoolean("pinduoduo_floating_navigation_enabled", value.pinduoduoFloatingNavigationEnabled)
            .putBoolean("douyin_mall_floating_navigation_enabled", value.douyinMallFloatingNavigationEnabled)
            .putBoolean("cainiao_floating_navigation_enabled", value.cainiaoFloatingNavigationEnabled)
            .putBoolean("amap_floating_navigation_enabled", value.amapFloatingNavigationEnabled)
            .putBoolean("amap_miuix_icons_enabled", value.amapMiuixIconsEnabled)
            .putBoolean("amap_monochrome_icons_enabled", value.amapMonochromeIconsEnabled)
            .putBoolean("amap_hide_long_press_voice_tab_enabled", value.amapHideLongPressVoiceTabEnabled)
            .putBoolean("qq_music_floating_navigation_enabled", value.qqMusicFloatingNavigationEnabled)
            .putBoolean("spotify_floating_navigation_enabled", value.spotifyFloatingNavigationEnabled)
            .putBoolean("spotify_favorite_button_enabled", value.spotifyFavoriteButtonEnabled)
            .putBoolean("spotify_shuffle_button_enabled", value.spotifyShuffleButtonEnabled)
            .putBoolean("mi_music_floating_navigation_enabled", value.miMusicFloatingNavigationEnabled)
            .putBoolean("xiaomi_health_floating_navigation_enabled", value.xiaomiHealthFloatingNavigationEnabled)
            .putBoolean("xiaomi_health_miuix_icons_enabled", value.xiaomiHealthMiuixIconsEnabled)
            .putBoolean("xiaomi_health_monochrome_icons_enabled", value.xiaomiHealthMonochromeIconsEnabled)
            .putBoolean("mi_home_floating_navigation_enabled", value.miHomeFloatingNavigationEnabled)
            .putBoolean("mi_home_floating_selection_enabled", value.miHomeFloatingSelectionEnabled)
            .putBoolean("mi_home_miuix_icons_enabled", value.miHomeMiuixIconsEnabled)
            .putBoolean("mi_home_navigation_badges_enabled", value.miHomeNavigationBadgesEnabled)
            .putInt("mi_home_hidden_tabs", value.miHomeHiddenTabs)
            .putBoolean("xiaomi_community_floating_navigation_enabled", value.xiaomiCommunityFloatingNavigationEnabled)
            .putBoolean("xiaomi_community_miuix_icons_enabled", value.xiaomiCommunityMiuixIconsEnabled)
            .putBoolean("xiaomi_community_monochrome_icons_enabled", value.xiaomiCommunityMonochromeIconsEnabled)
            .putBoolean("xiaomi_community_navigation_badges_enabled", value.xiaomiCommunityNavigationBadgesEnabled)
            .putBoolean("market_floating_navigation_enabled", value.marketFloatingNavigationEnabled)
            .putBoolean("market_miuix_icons_enabled", value.marketMiuixIconsEnabled)
            .putBoolean("market_monochrome_icons_enabled", value.marketMonochromeIconsEnabled)
            .putBoolean("market_navigation_badges_enabled", value.marketNavigationBadgesEnabled)
            .putBoolean("market_hide_games_tab", value.marketHideGamesTab)
            .putBoolean("market_hide_rankings_tab", value.marketHideRankingsTab)
            .putBoolean("market_hide_profile_tab", value.marketHideProfileTab)
            .putBoolean("nio_floating_navigation_enabled", value.nioFloatingNavigationEnabled)
            .putBoolean("nio_friends_tab_visible", value.nioFriendsTabVisible)
            .putBoolean("nio_discover_tab_visible", value.nioDiscoverTabVisible)
            .putBoolean("nio_car_tab_visible", value.nioCarTabVisible)
            .putBoolean("nio_mall_tab_visible", value.nioMallTabVisible)
            .putBoolean("nio_mine_tab_visible", value.nioMineTabVisible)
            .apply()
        io.github.offlineglass.config.ModernSettingsBridge.publishHyperModifier(p)
    }
}
