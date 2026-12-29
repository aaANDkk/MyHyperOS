package io.github.offlineglass.targets

import android.content.pm.ApplicationInfo
import android.os.Process
import io.github.offlineglass.BuildConfig
import org.lsposed.hiddenapibypass.HiddenApiBypass

/** These adapters target Xiaomi system software (SystemUI & SecurityCenter). */
internal object XiaomiSystemTargets {
    const val LAUNCHER_PACKAGE = "com.miui.home"

    private val xiaomiRom by lazy {
        hasXiaomiFramework() && (
            readProperty("ro.mi.os.version.name").startsWith("OS") ||
            readProperty("ro.miui.ui.version.name").matches(Regex("V[0-9]+")))
    }

    fun isAvailable(packageName: String): Boolean = when (packageName) {
        "com.android.systemui" -> BuildConfig.INCLUDE_SYSTEM_UI && hasXiaomiLauncher()
        "com.miui.securitycenter" -> hasXiaomiLauncher()
        else -> true
    }

    fun isVisibleInManager(target: TargetSpec, installedPackages: Set<String>): Boolean = when (target.packageName) {
        "com.android.systemui" -> BuildConfig.INCLUDE_SYSTEM_UI && LAUNCHER_PACKAGE in installedPackages
        "com.miui.securitycenter" -> target.packageName in installedPackages
        else -> target.alwaysShowInManager || target.packageName in installedPackages
    }

    private fun hasXiaomiLauncher(): Boolean = xiaomiRom && runCatching {
        val globals = Class.forName("android.app.AppGlobals", false, null)
        val manager = HiddenApiBypass.invoke(globals, null, "getPackageManager") ?: return@runCatching false
        val contract = Class.forName("android.content.pm.IPackageManager", false, null)
        val info = HiddenApiBypass.invoke(
            contract, manager, "getApplicationInfo", LAUNCHER_PACKAGE, 0L, Process.myUid() / 100_000,
        ) as? ApplicationInfo ?: return@runCatching false
        info.packageName == LAUNCHER_PACKAGE && info.flags and ApplicationInfo.FLAG_INSTALLED != 0
    }.getOrDefault(false)

    private fun hasXiaomiFramework(): Boolean = runCatching {
        Class.forName("miui.os.Build", false, null)
    }.isSuccess || listOf("/system/framework", "/system_ext/framework").any { directory ->
        java.io.File(directory, "miui-framework.jar").isFile
    }

    private val systemPropGet by lazy {
        runCatching {
            Class.forName("android.os.SystemProperties")
                .getMethod("get", String::class.java, String::class.java)
        }.getOrNull()
    }

    private fun readProperty(name: String): String {
        systemPropGet?.let { getter ->
            runCatching { getter.invoke(null, name, "") as? String }.getOrNull()?.let { return it.trim() }
        }
        return runCatching {
            val process = ProcessBuilder("/system/bin/getprop", name).start()
            try {
                process.inputStream.bufferedReader().use { it.readLine()?.trim().orEmpty() }
            } finally {
                process.destroy()
            }
        }.getOrDefault("")
    }
}
