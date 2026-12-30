package com.aritxonly.myhypermodifier;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Choreographer;

import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * Clean, lazy, zero-extra-thread dispatcher for the 10 active HyperModifier third-party
 * bottom-bar apps (XHS, QQ, Alipay, Douyin Lite, Kuaishou, Kuaishou Lite, PiliPlus,
 * Douyin Mall, NIO, Mi Music) and the 4 active SystemUI/AOD enhancements.
 * Disabled apps and disabled SystemUI enhancements install ZERO hooks.
 */
public final class HyperModifierEntry {
    private static final String TAG = "MyHyperOS-HM";
    private static final String PREFS_NAME = "modifier_settings";
    private static final AtomicBoolean PREFS_BOUND = new AtomicBoolean();
    private static final AtomicBoolean SYSTEM_UI_SCHEDULED = new AtomicBoolean();
    private static final AtomicBoolean SYSTEM_UI_INITIALIZED = new AtomicBoolean();
    private static final AtomicBoolean SYSTEM_UI_LISTENER_BOUND = new AtomicBoolean();

    private HyperModifierEntry() {}

    private static boolean isThirdPartyAppEnabled(String pkg) {
        if (!ModuleSettings.moduleHooksEnabled) return false;
        return switch (pkg) {
            case ModuleScopePackage.XHS -> ModuleSettings.xhsFloatingNavigationEnabled;
            case ModuleScopePackage.QQ -> ModuleSettings.qqFloatingNavigationEnabled;
            case ModuleScopePackage.ALIPAY -> ModuleSettings.alipayFloatingNavigationEnabled;
            case ModuleScopePackage.DOUYIN_LITE -> ModuleSettings.douyinLiteFloatingNavigationEnabled;
            case ModuleScopePackage.KUAISHOU -> ModuleSettings.kuaishouFloatingNavigationEnabled;
            case ModuleScopePackage.KUAISHOU_LITE -> ModuleSettings.kuaishouLiteFloatingNavigationEnabled;
            case ModuleScopePackage.PILIPLUS -> ModuleSettings.piliPlusFloatingNavigationEnabled;
            case ModuleScopePackage.DOUYIN_MALL -> ModuleSettings.douyinMallFloatingNavigationEnabled;
            case ModuleScopePackage.NIO -> ModuleSettings.nioFloatingNavigationEnabled;
            case ModuleScopePackage.MI_MUSIC -> ModuleSettings.miMusicFloatingNavigationEnabled;
            default -> false;
        };
    }

    public static void onPackageLoaded(XposedModule module, XposedModuleInterface.PackageLoadedParam param) {
        String pkg = param.getPackageName();
        String proc = Application.getProcessName();
        if (!pkg.equals(proc)) return;
        if (ModuleScopePackage.SYSTEM_UI.equals(pkg) || ModuleScopePackage.PLUGIN.equals(pkg)) return;

        // Only bind prefs and install early hooks for active HyperModifier third-party targets.
        boolean earlyTarget = ModuleScopePackage.MI_MUSIC.equals(pkg)
                || KuaishouHooks.isTarget(pkg)
                || XhsHooks.isTarget(pkg)
                || ModuleScopePackage.QQ.equals(pkg)
                || ModuleScopePackage.DOUYIN_MALL.equals(pkg);
        if (!earlyTarget) return;

        bindPrefs(module);
        if (!isThirdPartyAppEnabled(pkg)) return;

        ClassLoader cl = param.getDefaultClassLoader();
        if (ModuleScopePackage.MI_MUSIC.equals(pkg)) {
            installSafely(pkg, "小米音乐悬浮底栏", () -> MusicHooks.install(module, cl));
        } else if (KuaishouHooks.isTarget(pkg)) {
            installSafely(pkg, "快手悬浮底栏提前注入", () -> KuaishouHooks.install(module, cl, pkg));
        } else if (XhsHooks.isTarget(pkg)) {
            installSafely(pkg, "小红书悬浮底栏提前注入", () -> XhsHooks.install(module, cl, pkg));
        } else if (ModuleScopePackage.QQ.equals(pkg)) {
            installSafely(pkg, "QQ悬浮底栏提前注入", () -> SocialHooks.install(module, cl, pkg));
        } else if (ModuleScopePackage.DOUYIN_MALL.equals(pkg)) {
            installSafely(pkg, "抖音商城悬浮底栏提前注入", () -> EcommerceHooks.install(module, cl, pkg));
        }
    }

    public static void onPackageReady(XposedModule module, XposedModuleInterface.PackageReadyParam param) {
        String pkg = param.getPackageName();
        String proc = Application.getProcessName();

        if (ModuleScopePackage.SYSTEM_UI.equals(pkg)) {
            if (!pkg.equals(proc)) return;
            bindPrefs(module);
            scheduleSystemUiHooks(module, param.getClassLoader());
            return;
        }
        if (ModuleScopePackage.PLUGIN.equals(pkg) || !pkg.equals(proc)) return;

        // Active HyperModifier third-party targets only (all others use LiquidTab's original engine).
        boolean activeTarget = ModuleScopePackage.XHS.equals(pkg)
                || ModuleScopePackage.QQ.equals(pkg)
                || ModuleScopePackage.ALIPAY.equals(pkg)
                || ModuleScopePackage.DOUYIN_LITE.equals(pkg)
                || KuaishouHooks.isTarget(pkg)
                || ModuleScopePackage.PILIPLUS.equals(pkg)
                || ModuleScopePackage.DOUYIN_MALL.equals(pkg)
                || ModuleScopePackage.NIO.equals(pkg)
                || ModuleScopePackage.MI_MUSIC.equals(pkg);
        if (!activeTarget) return;

        bindPrefs(module);
        if (!isThirdPartyAppEnabled(pkg)) return;
        ClassLoader cl = param.getClassLoader();

        if (ModuleScopePackage.NIO.equals(pkg)) {
            installSafely(pkg, "蔚来底栏", () -> NioHooks.install(module));
        } else if (ModuleScopePackage.MI_MUSIC.equals(pkg)) {
            installSafely(pkg, "小米音乐底栏", () -> MusicHooks.install(module, cl));
        } else if (ModuleScopePackage.QQ.equals(pkg)) {
            installSafely(pkg, "QQ底栏", () -> SocialHooks.install(module, cl, pkg));
        } else if (ModuleScopePackage.PILIPLUS.equals(pkg)) {
            installSafely(pkg, "PiliPlus底栏", () -> PiliPlusHooks.install(module, cl));
        } else if (ModuleScopePackage.DOUYIN_MALL.equals(pkg)) {
            installSafely(pkg, "抖音商城底栏", () -> EcommerceHooks.install(module, cl, pkg));
        } else if (ModuleScopePackage.ALIPAY.equals(pkg)) {
            installSafely(pkg, "支付宝底栏", () -> AlipayHooks.install(module, cl));
        } else if (ModuleScopePackage.DOUYIN_LITE.equals(pkg)) {
            installSafely(pkg, "抖音极速版底栏", () -> DouyinHooks.install(module, cl, pkg));
        } else if (KuaishouHooks.isTarget(pkg)) {
            installSafely(pkg, "快手底栏", () -> KuaishouHooks.install(module, cl, pkg));
        } else if (XhsHooks.isTarget(pkg)) {
            installSafely(pkg, "小红书底栏", () -> XhsHooks.install(module, cl, pkg));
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
        Handler mainHandler = new Handler(Looper.getMainLooper());
        Runnable installOnce = () -> {
            if (!SYSTEM_UI_INITIALIZED.compareAndSet(false, true)) return;
            bindPrefs(module);
            installEnabledSystemUiHooks(module, cl);
            if (SYSTEM_UI_LISTENER_BOUND.compareAndSet(false, true)) {
                ModuleSettings.onChanged(() -> installEnabledSystemUiHooks(module, cl));
                Log.i(TAG, "Bound lazy HyperModifier SystemUI hook installer");
            }
        };
        mainHandler.postDelayed(installOnce, 8000L);
        try {
            Choreographer.getInstance().postFrameCallback(frame -> {
                mainHandler.removeCallbacks(installOnce);
                mainHandler.postDelayed(installOnce, 300L);
            });
        } catch (Throwable ignored) {
            mainHandler.removeCallbacks(installOnce);
            mainHandler.postDelayed(installOnce, 500L);
        }
    }

    private static void bindPrefs(XposedModule module) {
        if (!PREFS_BOUND.compareAndSet(false, true)) return;
        try {
            ModuleSettings.setRemotePreferences(module.getRemotePreferences(PREFS_NAME));
            ModuleSettings.ensureLoaded();
        } catch (Throwable error) {
            PREFS_BOUND.set(false);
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
