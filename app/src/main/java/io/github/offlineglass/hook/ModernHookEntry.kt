package io.github.offlineglass.hook

import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam
import io.github.offlineglass.hook.applockr.AppLockRHook
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.hook.compat.callbacks.XC_LoadPackage
import io.github.offlineglass.targets.XiaomiSystemTargets

/** Unified libxposed entry point for MyHyperOS (LiquidTab core + merged HyperModifier hooks). */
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

    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        runCatching {
            AppLockRHook.install(this, param)
        }.onFailure { XposedBridge.log("MyHyperOS APPLock-R system_server entry failed: $it") }
        runCatching {
            io.github.offlineglass.hook.themecrack.ThemeCrackHook.installSystemServer(this, param.classLoader)
        }.onFailure { XposedBridge.log("MyHyperOS theme-crack system_server entry failed: $it") }
    }

    override fun onPackageLoaded(param: PackageLoadedParam) {
        runCatching {
            com.aritxonly.myhypermodifier.HyperModifierEntry.onPackageLoaded(this, param)
        }.onFailure { XposedBridge.log("MyHyperOS HyperModifier early hook failed: $it") }
        runCatching {
            btm.m.os4.systemuihook.HyperChangerEntry.onPackageLoaded(this, param)
        }.onFailure { XposedBridge.log("MyHyperOS HyperChanger early hook failed: $it") }
        runCatching {
            io.github.offlineglass.hook.themecrack.ThemeCrackHook.installForPackage(
                this,
                param.packageName,
                param.defaultClassLoader,
            )
        }.onFailure { XposedBridge.log("MyHyperOS theme-crack early entry failed: $it") }
    }

    override fun onPackageReady(param: PackageReadyParam) {
        runCatching {
            com.aritxonly.myhypermodifier.HyperModifierEntry.onPackageReady(this, param)
        }.onFailure { XposedBridge.log("MyHyperOS HyperModifier ready hook failed: $it") }
        runCatching {
            io.github.offlineglass.hook.themecrack.ThemeCrackHook.installForPackage(
                this,
                param.packageName,
                param.classLoader,
            )
        }.onFailure { XposedBridge.log("MyHyperOS theme-crack package entry failed: $it") }
        if (param.packageName == io.github.offlineglass.hook.settings.SystemSettingsConfig.PACKAGE_NAME) {
            runCatching {
                io.github.offlineglass.hook.settings.SystemSettingsHook.install(this, param.classLoader)
            }.onFailure { XposedBridge.log("MyHyperOS SystemSettings hook failed: $it") }
            return
        }
        val input = XC_LoadPackage.LoadPackageParam().apply {
            packageName = param.packageName
            processName = this@ModernHookEntry.processName
            classLoader = param.classLoader
        }
        HookEntry().handleLoadPackage(input)
    }
}
