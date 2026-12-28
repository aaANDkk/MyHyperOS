package io.github.offlineglass.hook

import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.hook.compat.callbacks.XC_LoadPackage
import io.github.offlineglass.targets.XiaomiSystemTargets

class HookEntry {
    fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (!XiaomiSystemTargets.isAvailable(lpparam.packageName)) return
        if (lpparam.packageName == "com.miui.securitycenter") {
            if (lpparam.processName == "com.miui.securitycenter:ui") runCatching {
                io.github.offlineglass.hook.adapters.securitycenter.SidebarGlass.install(lpparam.classLoader)
            }.onFailure { XposedBridge.log("MyHyperOS sidebar corner hook unavailable: $it") }
            return
        }
        if (io.github.offlineglass.BuildConfig.INCLUDE_SYSTEM_UI &&
            lpparam.packageName == "com.android.systemui" && lpparam.processName == lpparam.packageName) {
            io.github.offlineglass.hook.adapters.systemui.SystemUiBootstrap.install(lpparam.classLoader)
        }
    }
}
