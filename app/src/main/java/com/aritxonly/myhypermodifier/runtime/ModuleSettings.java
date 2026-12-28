package com.aritxonly.myhypermodifier;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Clean remote-preferences store for merged HyperModifier features
 * (third-party bottom bars + 4 SystemUI lockscreen/AOD/notification-bottom hooks).
 */
final class ModuleSettings {
    private static final String TAG = "MyHyperOS-HM";
    private static final List<Runnable> LOAD_LISTENERS = new CopyOnWriteArrayList<>();
    private static final List<Runnable> CHANGE_LISTENERS = new CopyOnWriteArrayList<>();
    private static volatile SharedPreferences remotePreferences;
    private static volatile boolean loaded;

    // Master & compatibility
    static volatile boolean moduleHooksEnabled = true;
    static volatile boolean systemUiCompatibilityMode = false;
    static volatile boolean disableShadeGlassHooks = false;
    static volatile int deviceModeOverride = LargeScreenDevicePolicy.AUTO;

    // 4 SystemUI / AOD features merged from HyperModifier
    static volatile boolean forceLockscreenClockColon = false;
    static volatile boolean aodClockWeightEnabled = false;
    static volatile int aodClockWeight = 400;
    static volatile boolean lockscreenShortcutSoftGlassEnabled = false;
    static volatile float lockscreenShortcutGlassSize = LockscreenBottomPolicy.DEFAULT_SIZE;
    static volatile boolean lockscreenNotificationBottomEnabled = false;
    static volatile int lockscreenNotificationBottomAnchor = LockscreenBottomPolicy.SCREEN;
    static volatile float lockscreenNotificationBottomGap = LockscreenBottomPolicy.DEFAULT_GAP;
    static volatile boolean headsUpBottomMarginEnabled = false;
    static volatile float headsUpBottomMarginDp = 13f;

    // Shared HyperGlassify navigation appearance
    static volatile String navigationGlassParameters = "";
    static volatile int navigationBackdropRefreshRate = 60;
    static volatile float hyperGlassifyHiddenNavigationLift = 0f;

    // Third-party bottom-bar switches & per-app options
    static volatile boolean weChatFloatingNavigationEnabled = false;
    static volatile boolean weChatNavigationBadgesEnabled = true;
    static volatile boolean qqFloatingNavigationEnabled = false;
    static volatile boolean qqNavigationBadgesEnabled = true;
    static volatile boolean alipayFloatingNavigationEnabled = false;
    static volatile boolean douyinFloatingNavigationEnabled = false;
    static volatile boolean douyinLiteFloatingNavigationEnabled = false;
    static volatile boolean kuaishouFloatingNavigationEnabled = false;
    static volatile boolean kuaishouLiteFloatingNavigationEnabled = false;
    static volatile boolean xhsFloatingNavigationEnabled = false;
    static volatile boolean bilibiliFloatingNavigationEnabled = false;
    static volatile boolean bilibiliNavigationBadgesEnabled = true;
    static volatile boolean bilibiliHomeTabVisible = true;
    static volatile boolean bilibiliFollowTabVisible = true;
    static volatile boolean bilibiliDynamicTabVisible = true;
    static volatile boolean bilibiliPublishButtonVisible = true;
    static volatile boolean bilibiliMallTabVisible = true;
    static volatile boolean bilibiliMineTabVisible = true;
    static volatile boolean piliPlusFloatingNavigationEnabled = false;
    static volatile boolean taobaoFloatingNavigationEnabled = false;
    static volatile boolean jingdongFloatingNavigationEnabled = false;
    static volatile boolean pinduoduoFloatingNavigationEnabled = false;
    static volatile boolean douyinMallFloatingNavigationEnabled = false;
    static volatile boolean cainiaoFloatingNavigationEnabled = false;
    static volatile boolean xianyuFloatingNavigationEnabled = false; // Handled by LiquidTab xianyu
    static volatile boolean amapFloatingNavigationEnabled = false;
    static volatile boolean amapMiuixIconsEnabled = false;
    static volatile boolean amapMonochromeIconsEnabled = false;
    static volatile boolean amapHideLongPressVoiceTabEnabled = false;
    static volatile boolean qqMusicFloatingNavigationEnabled = false;
    static volatile boolean spotifyFloatingNavigationEnabled = false;
    static volatile boolean spotifyFavoriteButtonEnabled = true;
    static volatile boolean spotifyShuffleButtonEnabled = false;
    static volatile boolean miMusicFloatingNavigationEnabled = false;
    static volatile boolean xiaomiHealthFloatingNavigationEnabled = false;
    static volatile boolean xiaomiHealthMiuixIconsEnabled = false;
    static volatile boolean xiaomiHealthMonochromeIconsEnabled = false;
    static volatile boolean miHomeFloatingNavigationEnabled = false;
    static volatile boolean miHomeFloatingSelectionEnabled = false;
    static volatile boolean miHomeMiuixIconsEnabled = false;
    static volatile boolean miHomeNavigationBadgesEnabled = true;
    static volatile int miHomeHiddenTabs = 0;
    static volatile boolean xiaomiCommunityFloatingNavigationEnabled = false;
    static volatile boolean xiaomiCommunityMiuixIconsEnabled = false;
    static volatile boolean xiaomiCommunityMonochromeIconsEnabled = false;
    static volatile boolean xiaomiCommunityNavigationBadgesEnabled = true;
    static volatile boolean marketFloatingNavigationEnabled = false;
    static volatile boolean marketMiuixIconsEnabled = false;
    static volatile boolean marketMonochromeIconsEnabled = false;
    static volatile boolean marketNavigationBadgesEnabled = true;
    static volatile boolean marketHideGamesTab = false;
    static volatile boolean marketHideRankingsTab = false;
    static volatile boolean marketHideProfileTab = false;
    static volatile boolean nioFloatingNavigationEnabled = false;
    static volatile boolean nioFriendsTabVisible = true;
    static volatile boolean nioDiscoverTabVisible = true;
    static volatile boolean nioCarTabVisible = true;
    static volatile boolean nioMallTabVisible = true;
    static volatile boolean nioMineTabVisible = true;

    private static final SharedPreferences.OnSharedPreferenceChangeListener LISTENER =
            (prefs, key) -> {
                apply(prefs);
                notifyChanged();
            };

    private ModuleSettings() {}

    static synchronized void setRemotePreferences(SharedPreferences prefs) {
        if (prefs == null) return;
        if (remotePreferences == prefs) {
            apply(prefs);
            return;
        }
        if (remotePreferences != null) {
            try { remotePreferences.unregisterOnSharedPreferenceChangeListener(LISTENER); }
            catch (Throwable ignored) {}
        }
        remotePreferences = prefs;
        try { prefs.registerOnSharedPreferenceChangeListener(LISTENER); }
        catch (Throwable ignored) {}
        apply(prefs);
        loaded = true;
        notifyLoaded();
    }

    static void ensureLoaded() {
        SharedPreferences prefs = remotePreferences;
        if (prefs != null && !loaded) {
            apply(prefs);
            loaded = true;
            notifyLoaded();
        }
    }

    static void loadImmediately() {
        SharedPreferences prefs = remotePreferences;
        if (prefs != null) {
            apply(prefs);
            loaded = true;
            notifyLoaded();
        }
    }

    static void loadImmediately(Context context) {
        loadImmediately();
    }

    static void markLoaded(Context context) {
        ensureLoaded();
    }

    static boolean isLoaded() {
        return loaded;
    }

    static String loadStatus() {
        return loaded ? "loaded" : (remotePreferences != null ? "bound" : "unbound");
    }

    static void onLoaded(Runnable listener) {
        if (listener == null) return;
        LOAD_LISTENERS.add(listener);
        if (loaded) {
            try { listener.run(); } catch (Throwable ignored) {}
        }
    }

    static void onChanged(Runnable listener) {
        if (listener != null) CHANGE_LISTENERS.add(listener);
    }

    private static void notifyLoaded() {
        for (Runnable listener : LOAD_LISTENERS) {
            try { listener.run(); } catch (Throwable t) { Log.w(TAG, "onLoaded error", t); }
        }
    }

    private static void notifyChanged() {
        for (Runnable listener : CHANGE_LISTENERS) {
            try { listener.run(); } catch (Throwable t) { Log.w(TAG, "onChanged error", t); }
        }
        try { LockscreenShortcutGlassHooks.refresh(); } catch (Throwable ignored) {}
        try { LockscreenNotificationBottomHooks.refresh(); } catch (Throwable ignored) {}
    }

    private static void apply(SharedPreferences v) {
        try {
            moduleHooksEnabled = v.getBoolean("module_hooks_enabled", true);
            deviceModeOverride = LargeScreenDevicePolicy.normalizeOverride(
                    v.getInt("device_mode_override", LargeScreenDevicePolicy.AUTO));

            // 4 SystemUI / AOD features
            forceLockscreenClockColon = v.getBoolean("force_lockscreen_clock_colon", false);
            aodClockWeightEnabled = v.getBoolean("aod_clock_weight_enabled", false);
            aodClockWeight = Math.max(100, Math.min(700, Math.round(v.getFloat("aod_clock_weight", 400f))));
            lockscreenShortcutSoftGlassEnabled = v.getBoolean("lockscreen_shortcut_soft_glass_enabled", false);
            lockscreenShortcutGlassSize = LockscreenBottomPolicy.size(
                    v.getFloat("lockscreen_shortcut_glass_size", LockscreenBottomPolicy.DEFAULT_SIZE));
            lockscreenNotificationBottomEnabled = v.getBoolean("lockscreen_notification_bottom_enabled", false);
            lockscreenNotificationBottomAnchor = LockscreenBottomPolicy.anchor(
                    v.getInt("lockscreen_notification_bottom_anchor", LockscreenBottomPolicy.SCREEN));
            lockscreenNotificationBottomGap = LockscreenBottomPolicy.gap(
                    v.getFloat("lockscreen_notification_bottom_gap", LockscreenBottomPolicy.DEFAULT_GAP));
            headsUpBottomMarginEnabled = v.getBoolean("heads_up_bottom_margin_enabled", false);
            float huMargin = v.getFloat("heads_up_bottom_margin_dp", 13f);
            headsUpBottomMarginDp = Float.isFinite(huMargin) ? Math.max(0f, Math.min(32f, huMargin)) : 13f;

            // Navigation appearance
            String glassRaw = v.getString("navigation_glass_parameters", "");
            navigationGlassParameters = glassRaw != null ? glassRaw : "";
            navigationBackdropRefreshRate = BackdropCaptureCadence.normalize(
                    v.getInt("navigation_backdrop_refresh_rate", 60));
            float lift = v.getFloat("hyperglassify_hidden_navigation_lift", 0f);
            hyperGlassifyHiddenNavigationLift = Float.isFinite(lift) ? Math.max(0f, Math.min(48f, lift)) : 0f;

            // Third-party bottom bars
            weChatFloatingNavigationEnabled = v.getBoolean("wechat_floating_navigation_enabled", false);
            weChatNavigationBadgesEnabled = v.getBoolean("wechat_navigation_badges_enabled", true);
            qqFloatingNavigationEnabled = v.getBoolean("qq_floating_navigation_enabled", false);
            qqNavigationBadgesEnabled = v.getBoolean("qq_navigation_badges_enabled", true);
            alipayFloatingNavigationEnabled = v.getBoolean("alipay_floating_navigation_enabled", false);
            douyinFloatingNavigationEnabled = v.getBoolean("douyin_floating_navigation_enabled", false);
            douyinLiteFloatingNavigationEnabled = v.getBoolean("douyin_lite_floating_navigation_enabled", false);
            kuaishouFloatingNavigationEnabled = v.getBoolean("kuaishou_floating_navigation_enabled", false);
            kuaishouLiteFloatingNavigationEnabled = v.getBoolean("kuaishou_lite_floating_navigation_enabled", false);
            xhsFloatingNavigationEnabled = v.getBoolean("xhs_floating_navigation_enabled", false);
            bilibiliFloatingNavigationEnabled = v.getBoolean("bilibili_floating_navigation_enabled", false);
            bilibiliNavigationBadgesEnabled = v.getBoolean("bilibili_navigation_badges_enabled", true);
            bilibiliHomeTabVisible = v.getBoolean("bilibili_home_tab_visible", true);
            bilibiliFollowTabVisible = v.getBoolean("bilibili_follow_tab_visible", true);
            bilibiliDynamicTabVisible = v.getBoolean("bilibili_dynamic_tab_visible", true);
            bilibiliPublishButtonVisible = v.getBoolean("bilibili_publish_button_visible", true);
            bilibiliMallTabVisible = v.getBoolean("bilibili_mall_tab_visible", true);
            bilibiliMineTabVisible = v.getBoolean("bilibili_mine_tab_visible", true);
            piliPlusFloatingNavigationEnabled = v.getBoolean("piliplus_floating_navigation_enabled", false);
            taobaoFloatingNavigationEnabled = v.getBoolean("taobao_floating_navigation_enabled", false);
            jingdongFloatingNavigationEnabled = v.getBoolean("jingdong_floating_navigation_enabled", false);
            pinduoduoFloatingNavigationEnabled = v.getBoolean("pinduoduo_floating_navigation_enabled", false);
            douyinMallFloatingNavigationEnabled = v.getBoolean("douyin_mall_floating_navigation_enabled", false);
            cainiaoFloatingNavigationEnabled = v.getBoolean("cainiao_floating_navigation_enabled", false);
            amapFloatingNavigationEnabled = v.getBoolean("amap_floating_navigation_enabled", false);
            amapMiuixIconsEnabled = v.getBoolean("amap_miuix_icons_enabled", false);
            amapMonochromeIconsEnabled = v.getBoolean("amap_monochrome_icons_enabled", false);
            amapHideLongPressVoiceTabEnabled = v.getBoolean("amap_hide_long_press_voice_tab_enabled", false);
            qqMusicFloatingNavigationEnabled = v.getBoolean("qq_music_floating_navigation_enabled", false);
            spotifyFloatingNavigationEnabled = v.getBoolean("spotify_floating_navigation_enabled", false);
            spotifyFavoriteButtonEnabled = v.getBoolean("spotify_favorite_button_enabled", true);
            spotifyShuffleButtonEnabled = v.getBoolean("spotify_shuffle_button_enabled", false);
            miMusicFloatingNavigationEnabled = v.getBoolean("mi_music_floating_navigation_enabled", false);
            xiaomiHealthFloatingNavigationEnabled = v.getBoolean("xiaomi_health_floating_navigation_enabled", false);
            xiaomiHealthMiuixIconsEnabled = v.getBoolean("xiaomi_health_miuix_icons_enabled", false);
            xiaomiHealthMonochromeIconsEnabled = v.getBoolean("xiaomi_health_monochrome_icons_enabled", false);
            miHomeFloatingNavigationEnabled = v.getBoolean("mi_home_floating_navigation_enabled", false);
            miHomeFloatingSelectionEnabled = v.getBoolean("mi_home_floating_selection_enabled", false);
            miHomeMiuixIconsEnabled = v.getBoolean("mi_home_miuix_icons_enabled", false);
            miHomeNavigationBadgesEnabled = v.getBoolean("mi_home_navigation_badges_enabled", true);
            miHomeHiddenTabs = v.getInt(MiHomeNavigationPolicy.HIDDEN_TABS_KEY, 0);
            xiaomiCommunityFloatingNavigationEnabled = v.getBoolean("xiaomi_community_floating_navigation_enabled", false);
            xiaomiCommunityMiuixIconsEnabled = v.getBoolean("xiaomi_community_miuix_icons_enabled", false);
            xiaomiCommunityMonochromeIconsEnabled = v.getBoolean("xiaomi_community_monochrome_icons_enabled", false);
            xiaomiCommunityNavigationBadgesEnabled = v.getBoolean("xiaomi_community_navigation_badges_enabled", true);
            marketFloatingNavigationEnabled = v.getBoolean("market_floating_navigation_enabled", false);
            marketMiuixIconsEnabled = v.getBoolean("market_miuix_icons_enabled", false);
            marketMonochromeIconsEnabled = v.getBoolean("market_monochrome_icons_enabled", false);
            marketNavigationBadgesEnabled = v.getBoolean("market_navigation_badges_enabled", true);
            marketHideGamesTab = v.getBoolean("market_hide_games_tab", false);
            marketHideRankingsTab = v.getBoolean("market_hide_rankings_tab", false);
            marketHideProfileTab = v.getBoolean("market_hide_profile_tab", false);
            nioFloatingNavigationEnabled = v.getBoolean("nio_floating_navigation_enabled", false);
            nioFriendsTabVisible = v.getBoolean("nio_friends_tab_visible", true);
            nioDiscoverTabVisible = v.getBoolean("nio_discover_tab_visible", true);
            nioCarTabVisible = v.getBoolean("nio_car_tab_visible", true);
            nioMallTabVisible = v.getBoolean("nio_mall_tab_visible", true);
            nioMineTabVisible = v.getBoolean("nio_mine_tab_visible", true);
        } catch (Throwable error) {
            Log.w(TAG, "Failed reading modifier_settings", error);
        }
    }
}
