package com.aritxonly.myhypermodifier;

import android.app.Application;
import android.util.Log;
import android.view.Choreographer;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * Clean, lazy dispatcher for merged HyperModifier third-party bottom bars and 4 SystemUI/AOD hooks.
 * Disabled apps and disabled SystemUI enhancements install ZERO hooks.
 */
public final class HyperModifierEntry {
    private static final String TAG = "MyHyperOS-HM";
    private static final String PREFS_NAME = "modifier_settings";
    private static final AtomicBoolean SYSTEM_UI_SCHEDULED = new AtomicBoolean();
    private static final AtomicBoolean SYSTEM_UI_LISTENER_BOUND = new AtomicBoolean();
    private static final ScheduledExecutorService WORKER =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "MyHyperOS-HM-SystemUI");
                t.setDaemon(true);
                return t;
            });

    private HyperModifierEntry() {}

    private static boolean isThirdPartyAppEnabled(String pkg) {
        if (!ModuleSettings.moduleHooksEnabled) return false;
        return switch (pkg) {
            case ModuleScopePackage.WECHAT -> ModuleSettings.weChatFloatingNavigationEnabled;
            case ModuleScopePackage.QQ -> ModuleSettings.qqFloatingNavigationEnabled;
            case ModuleScopePackage.ALIPAY -> ModuleSettings.alipayFloatingNavigationEnabled;
            case ModuleScopePackage.DOUYIN -> ModuleSettings.douyinFloatingNavigationEnabled;
            case ModuleScopePackage.DOUYIN_LITE -> ModuleSettings.douyinLiteFloatingNavigationEnabled;
            case ModuleScopePackage.KUAISHOU -> ModuleSettings.kuaishouFloatingNavigationEnabled;
            case ModuleScopePackage.KUAISHOU_LITE -> ModuleSettings.kuaishouLiteFloatingNavigationEnabled;
            case ModuleScopePackage.XHS -> ModuleSettings.xhsFloatingNavigationEnabled;
            case ModuleScopePackage.BILIBILI -> ModuleSettings.bilibiliFloatingNavigationEnabled;
            case ModuleScopePackage.PILIPLUS -> ModuleSettings.piliPlusFloatingNavigationEnabled;
            case ModuleScopePackage.TAOBAO -> ModuleSettings.taobaoFloatingNavigationEnabled;
            case ModuleScopePackage.JINGDONG -> ModuleSettings.jingdongFloatingNavigationEnabled;
            case ModuleScopePackage.PINDUODUO -> ModuleSettings.pinduoduoFloatingNavigationEnabled;
            case ModuleScopePackage.DOUYIN_MALL -> ModuleSettings.douyinMallFloatingNavigationEnabled;
            case ModuleScopePackage.CAINIAO -> ModuleSettings.cainiaoFloatingNavigationEnabled;
            case ModuleScopePackage.AMAP -> ModuleSettings.amapFloatingNavigationEnabled;
            case ModuleScopePackage.NIO -> ModuleSettings.nioFloatingNavigationEnabled;
            case ModuleScopePackage.QQ_MUSIC -> ModuleSettings.qqMusicFloatingNavigationEnabled;
            case ModuleScopePackage.SPOTIFY -> ModuleSettings.spotifyFloatingNavigationEnabled;
            case ModuleScopePackage.MI_MUSIC -> ModuleSettings.miMusicFloatingNavigationEnabled;
            case ModuleScopePackage.XIAOMI_HEALTH -> ModuleSettings.xiaomiHealthFloatingNavigationEnabled;
            case ModuleScopePackage.MI_HOME -> ModuleSettings.miHomeFloatingNavigationEnabled;
            case ModuleScopePackage.XIAOMI_COMMUNITY -> ModuleSettings.xiaomiCommunityFloatingNavigationEnabled;
            case ModuleScopePackage.MARKET -> ModuleSettings.marketFloatingNavigationEnabled;
            default -> false;
        };
    }

    public static void onPackageLoaded(XposedModule module, XposedModuleInterface.PackageLoadedParam param) {
        String pkg = param.getPackageName();
        String proc = Application.getProcessName();
        if (!ModuleScopePackage.PACKAGES.contains(pkg) || !pkg.equals(proc)) return;
        if (ModuleScopePackage.SYSTEM_UI.equals(pkg) || ModuleScopePackage.PLUGIN.equals(pkg)) return;

        bindPrefs(module);
        if (!isThirdPartyAppEnabled(pkg)) return;

        ClassLoader cl = param.getDefaultClassLoader();
        if (ModuleScopePackage.MI_MUSIC.equals(pkg)) {
            installSafely(pkg, "小米音乐悬浮底栏", () -> MusicHooks.install(module, cl));
        } else if (KuaishouHooks.isTarget(pkg)) {
            installSafely(pkg, "快手悬浮底栏提前注入", () -> KuaishouHooks.install(module, cl, pkg));
        } else if (XhsHooks.isTarget(pkg)) {
            installSafely(pkg, "小红书悬浮底栏提前注入", () -> XhsHooks.install(module, cl, pkg));
        } else if (ModuleScopePackage.QQ_MUSIC.equals(pkg)) {
            installSafely(pkg, "QQ音乐悬浮底栏提前注入", () -> QQMusicHooks.install(module, cl));
        } else if (SocialHooks.isTarget(pkg)) {
            installSafely(pkg, "微信/QQ悬浮底栏提前注入", () -> SocialHooks.install(module, cl, pkg));
        } else if (EcommerceHooks.isTarget(pkg)) {
            installSafely(pkg, "电商应用悬浮底栏提前注入", () -> EcommerceHooks.install(module, cl, pkg));
        }
    }

    public static void onPackageReady(XposedModule module, XposedModuleInterface.PackageReadyParam param) {
        String pkg = param.getPackageName();
        String proc = Application.getProcessName();
        if (!ModuleScopePackage.PACKAGES.contains(pkg)) return;

        if (ModuleScopePackage.SYSTEM_UI.equals(pkg)) {
            if (!pkg.equals(proc)) return;
            bindPrefs(module);
            scheduleSystemUiHooks(module, param.getClassLoader());
            return;
        }
        if (ModuleScopePackage.PLUGIN.equals(pkg)) return;

        // Only run in main UI process for third-party bottom bars
        if (!pkg.equals(proc)) return;
        bindPrefs(module);
        if (!isThirdPartyAppEnabled(pkg)) return;
        ClassLoader cl = param.getClassLoader();

        if (ModuleScopePackage.NIO.equals(pkg)) {
            installSafely(pkg, "蔚来底栏", () -> NioHooks.install(module));
        } else if (ModuleScopePackage.MI_MUSIC.equals(pkg)) {
            installSafely(pkg, "小米音乐底栏", () -> MusicHooks.install(module, cl));
        } else if (SocialHooks.isTarget(pkg)) {
            installSafely(pkg, "微信/QQ底栏", () -> SocialHooks.install(module, cl, pkg));
        } else if (ModuleScopePackage.PILIPLUS.equals(pkg)) {
            installSafely(pkg, "PiliPlus底栏", () -> PiliPlusHooks.install(module, cl));
        } else if (EcommerceHooks.isTarget(pkg)) {
            installSafely(pkg, "电商底栏", () -> EcommerceHooks.install(module, cl, pkg));
        } else if (ModuleScopePackage.ALIPAY.equals(pkg)) {
            installSafely(pkg, "支付宝底栏", () -> AlipayHooks.install(module, cl));
        } else if (ModuleScopePackage.DOUYIN.equals(pkg) || ModuleScopePackage.DOUYIN_LITE.equals(pkg)) {
            installSafely(pkg, "抖音底栏", () -> DouyinHooks.install(module, cl, pkg));
        } else if (KuaishouHooks.isTarget(pkg)) {
            installSafely(pkg, "快手底栏", () -> KuaishouHooks.install(module, cl, pkg));
        } else if (XhsHooks.isTarget(pkg)) {
            installSafely(pkg, "小红书底栏", () -> XhsHooks.install(module, cl, pkg));
        } else if (ModuleScopePackage.QQ_MUSIC.equals(pkg)) {
            installSafely(pkg, "QQ音乐底栏", () -> QQMusicHooks.install(module, cl));
        } else if (ModuleScopePackage.XIAOMI_HEALTH.equals(pkg)) {
            installSafely(pkg, "小米运动健康底栏", () -> XiaomiHealthHooks.install(module, cl));
        } else if (ModuleScopePackage.MARKET.equals(pkg)) {
            installSafely(pkg, "小米应用商店底栏", () -> MarketHooks.install(module, cl));
        } else if (ModuleScopePackage.MI_HOME.equals(pkg)) {
            installSafely(pkg, "米家底栏", () -> MiHomeHooks.install(module, cl));
        } else if (ModuleScopePackage.AMAP.equals(pkg)) {
            installSafely(pkg, "高德地图底栏", () -> AmapHooks.install(module, cl));
        } else if (ModuleScopePackage.SPOTIFY.equals(pkg)) {
            installSafely(pkg, "Spotify底栏", () -> SpotifyHooks.install(module, cl));
        } else if (ModuleScopePackage.BILIBILI.equals(pkg)) {
            installSafely(pkg, "哔哩哔哩底栏", () -> BilibiliHooks.install(module, cl));
        } else if (ModuleScopePackage.XIAOMI_COMMUNITY.equals(pkg)) {
            installSafely(pkg, "小米社区底栏", () -> XiaomiCommunityHooks.install(module, cl));
        }
    }

    private static void installEnabledSystemUiHooks(XposedModule module, ClassLoader cl) {
        if (!ModuleSettings.moduleHooksEnabled) return;
        if (ModuleSettings.forceLockscreenClockColon) {
            installSafely(ModuleScopePackage.SYSTEM_UI, "锁屏时钟冒号",
                    () -> LockscreenClockColonHooks.install(module, cl));
        }
        if (ModuleSettings.aodClockWeightEnabled) {
            installSafely(ModuleScopePackage.SYSTEM_UI, "息屏时钟字重",
                    () -> AodClockWeightHooks.install(module, cl));
        }
        if (ModuleSettings.lockscreenShortcutSoftGlassEnabled) {
            installSafely(ModuleScopePackage.SYSTEM_UI, "锁屏快捷方式官方柔光玻璃",
                    () -> LockscreenShortcutGlassHooks.install(module, cl));
        }
        if (ModuleSettings.lockscreenNotificationBottomEnabled) {
            installSafely(ModuleScopePackage.SYSTEM_UI, "锁屏通知底部间距",
                    () -> LockscreenNotificationBottomHooks.install(module, cl));
            installSafely(ModuleScopePackage.SYSTEM_UI, "锁屏目标接管",
                    () -> LockscreenTargetBootstrap.install(cl));
        }
        if (ModuleSettings.headsUpBottomMarginEnabled) {
            installSafely(ModuleScopePackage.SYSTEM_UI, "悬浮通知底部间距",
                    () -> HeadsUpBottomMarginHooks.install(module, cl));
        }
    }

    private static void scheduleSystemUiHooks(XposedModule module, ClassLoader cl) {
        if (cl == null || !SYSTEM_UI_SCHEDULED.compareAndSet(false, true)) return;
        Runnable install = () -> {
            bindPrefs(module);
            installEnabledSystemUiHooks(module, cl);
            if (SYSTEM_UI_LISTENER_BOUND.compareAndSet(false, true)) {
                ModuleSettings.onChanged(() -> installEnabledSystemUiHooks(module, cl));
                Log.i(TAG, "Bound lazy HyperModifier SystemUI hook installer");
            }
        };
        try {
            WORKER.schedule(install, 8000L, TimeUnit.MILLISECONDS);
            Choreographer.getInstance().postFrameCallback(
                    frame -> WORKER.schedule(install, 300L, TimeUnit.MILLISECONDS));
        } catch (Throwable error) {
            WORKER.schedule(install, 500L, TimeUnit.MILLISECONDS);
        }
    }

    private static void bindPrefs(XposedModule module) {
        try {
            ModuleSettings.setRemotePreferences(module.getRemotePreferences(PREFS_NAME));
            ModuleSettings.ensureLoaded();
        } catch (Throwable error) {
            Log.w(TAG, "Could not bind modifier_settings remote prefs", error);
        }
    }

    @FunctionalInterface
    private interface Action { void run() throws Throwable; }

    private static void installSafely(String pkg, String label, Action action) {
        try {
            action.run();
        } catch (Throwable error) {
            if (error instanceof VirtualMachineError || error instanceof ThreadDeath) throw (Error) error;
            HookDiagnostics.failure(pkg, label, error);
        }
    }
}
