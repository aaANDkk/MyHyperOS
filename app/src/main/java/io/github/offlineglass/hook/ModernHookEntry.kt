package io.github.offlineglass.hook

import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.hook.compat.callbacks.XC_LoadPackage
import io.github.offlineglass.targets.XiaomiSystemTargets

/** Routes SystemUI and SecurityCenter entry points in MyHyperOS. */
class ModernHookEntry : XposedModule() {
    private var processName = ""

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        processName = param.processName
        XposedBridge.initialize(this)
        if (processName == "com.android.systemui" && XiaomiSystemTargets.isAvailable(processName)) runCatching {
            io.github.offlineglass.hook.adapters.systemui.SystemUiBootstrap.atProcessStart()
        }.onFailure { XposedBridge.log("MyHyperOS SystemUI process entry failed: $it") }
        if (processName == "com.miui.securitycenter:ui" &&
            XiaomiSystemTargets.isAvailable("com.miui.securitycenter")) {
            io.github.offlineglass.hook.adapters.securitycenter.SidebarGlass.installAtAttach()
        }
        android.util.Log.i("MyHyperOSModern", "api=$apiVersion framework=$frameworkName process=$processName")
    }

    override fun onPackageReady(param: PackageReadyParam) {
        val input = XC_LoadPackage.LoadPackageParam().apply {
            packageName = param.packageName
            processName = this@ModernHookEntry.processName
            classLoader = param.classLoader
        }
        HookEntry().handleLoadPackage(input)
    }
}
