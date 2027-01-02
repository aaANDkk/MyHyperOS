package io.github.offlineglass.hook.adapters.systemui

import android.app.Application
import android.app.Instrumentation
import android.content.Context
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.targets.XiaomiSystemTargets

internal object SystemUiBootstrap {
    private const val PACKAGE = "com.android.systemui"
    private var installed = false

    fun atProcessStart() {
        fun connect(app: Application) {
            if (app.packageName != PACKAGE || !XiaomiSystemTargets.isAvailable(PACKAGE)) return
            install(app.classLoader)
            SystemUiConfig.connect(app)
            SystemUiGlass.connect(app)
            io.github.offlineglass.hook.notifyicon.StatusBarNotifyIconHook.connect(app)
        }
        XposedBridge.hookMethod(
            Application::class.java.getDeclaredMethod("attach", Context::class.java),
            object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (!p.hasThrowable()) connect(p.thisObject as Application)
                }
            },
        )
        XposedBridge.hookMethod(
            Instrumentation::class.java.getMethod("callApplicationOnCreate", Application::class.java),
            object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) { connect(p.args[0] as Application) }
            },
        )
    }

    @Synchronized fun install(loader: ClassLoader) {
        if (installed) return
        installed = true
        // MyHyperOS: corner curvature is delegated natively to HyperRoundCorners (HWUI G2).
        // Keep custom radius scaling, blur/header glass, unified notification tint, and ambient light.
        runCatching { SystemUiGlass.install(loader) }
            .onFailure { XposedBridge.log("MyHyperOS SystemUI glass unavailable: $it") }
        runCatching { SystemUiUnifiedNotifTint.install(loader) }
            .onFailure { XposedBridge.log("MyHyperOS unified notif tint unavailable: $it") }
        runCatching { SystemUiMediaAmbientLight.install(loader) }
            .onFailure { XposedBridge.log("MyHyperOS media ambient light unavailable: $it") }
        runCatching { io.github.offlineglass.hook.notifyicon.StatusBarNotifyIconHook.install(loader) }
            .onFailure { XposedBridge.log("MyHyperOS status bar notify icon unavailable: $it") }
    }
}
