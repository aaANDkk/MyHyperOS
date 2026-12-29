// SPDX-License-Identifier: AGPL-3.0-or-later
// Adapted from ColdP/HyperChanger for MyHyperOS (only the 15 third-party bottom-bar apps
// not covered by LiquidTab / HyperModifier).
package btm.m.os4.systemuihook

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import btm.m.liquidglass.AppColorMode
import btm.m.liquidglass.LabelMode
import btm.m.liquidglass.NavigationAccentSettings
import btm.m.liquidglass.NavigationStyle
import btm.m.liquidglass.ScopedSettings
import btm.m.liquidglass.hook.AppBottomNavHooks
import btm.m.liquidglass.hook.LuckinAntiDetectionHooks
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import io.github.offlineglass.config.ModernSettingsBridge
import java.util.Locale

internal const val REMOTE_PREFERENCE_GROUP = "myhyperos_hc"

internal enum class AppLiquidGlassVersion(val id: String) {
    V26("v26"),
    V27("v27"),
}

internal object ModuleLog {
    const val VERBOSE = Log.VERBOSE
    const val DEBUG = Log.DEBUG
    const val INFO = Log.INFO
    const val WARN = Log.WARN
    const val ERROR = Log.ERROR

    fun d(tag: String, msg: String) = Log.d(tag, msg)
    fun i(tag: String, msg: String) = Log.i(tag, msg)
    fun w(tag: String, msg: String) = Log.w(tag, msg)
    fun w(tag: String, msg: String, tr: Throwable?) = Log.w(tag, msg, tr)
    fun e(tag: String, msg: String) = Log.e(tag, msg)
    fun e(tag: String, msg: String, tr: Throwable?) = Log.e(tag, msg, tr)
}

internal object HookModuleLogger {
    fun log(module: XposedModule?, level: Int, tag: String, msg: String, tr: Throwable? = null) {
        if (tr != null) Log.println(level, tag, "$msg\n${Log.getStackTraceString(tr)}")
        else Log.println(level, tag, msg)
        if (level >= Log.WARN && module != null) {
            runCatching {
                if (tr != null) module.log(level, tag, msg, tr)
                else module.log(level, tag, msg)
            }
        }
    }
}

internal fun tr(zh: String, en: String): String {
    val lang = Locale.getDefault().language
    return if (lang.startsWith("zh", ignoreCase = true)) zh else en
}

internal data class NavigationPreviewTab(
    val label: String,
    val key: String,
    val icon: ImageBitmap?,
    val index: Int,
    val preserveIconColor: Boolean = false,
)

internal fun publishNavigationPreview(
    activity: Activity,
    packageName: String,
    tabs: List<NavigationPreviewTab>,
    action: NavigationPreviewTab? = null,
) = Unit

/** Local + Xposed remote preference store for HyperChanger bottom-bar apps. */
object HyperChangerSettingsStore {
    const val PREFS_NAME = REMOTE_PREFERENCE_GROUP

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun publish(context: Context) {
        ModernSettingsBridge.publishHyperChanger(prefs(context))
    }

    fun isEnabled(prefs: SharedPreferences, packageName: String): Boolean =
        ScopedSettings.getBoolean(prefs, packageName, ScopedSettings.KEY_ENABLED, ScopedSettings.DEFAULT_BAR_ENABLED)

    fun setEnabled(context: Context, packageName: String, enabled: Boolean) {
        val p = prefs(context)
        p.edit()
            .putBoolean(ScopedSettings.key(packageName, ScopedSettings.KEY_MODULE_ENABLED), true)
            .putBoolean(ScopedSettings.key(packageName, ScopedSettings.KEY_ENABLED), enabled)
            .apply()
        publish(context)
    }

    fun getStyle(prefs: SharedPreferences, packageName: String): NavigationStyle =
        NavigationStyle.fromPreference(
            ScopedSettings.getString(prefs, packageName, NavigationStyle.PREFERENCE_KEY, NavigationStyle.DEFAULT_VALUE),
        )

    fun setStyle(context: Context, packageName: String, style: NavigationStyle) {
        prefs(context).edit()
            .putString(ScopedSettings.key(packageName, NavigationStyle.PREFERENCE_KEY), style.preferenceValue)
            .apply()
        publish(context)
    }

    fun getLabelMode(prefs: SharedPreferences, packageName: String): LabelMode =
        LabelMode.fromPreference(ScopedSettings.getLabelMode(prefs, packageName, LabelMode.DEFAULT_VALUE))

    fun setLabelMode(context: Context, packageName: String, mode: LabelMode) {
        prefs(context).edit()
            .putString(ScopedSettings.key(packageName, ScopedSettings.KEY_LABEL_MODE), mode.preferenceValue)
            .apply()
        publish(context)
    }

    fun getColorMode(prefs: SharedPreferences, packageName: String): AppColorMode =
        AppColorMode.fromPreference(
            ScopedSettings.getString(prefs, packageName, ScopedSettings.KEY_COLOR_MODE, AppColorMode.DEFAULT_VALUE),
        )

    fun setColorMode(context: Context, packageName: String, mode: AppColorMode) {
        prefs(context).edit()
            .putString(ScopedSettings.key(packageName, ScopedSettings.KEY_COLOR_MODE), mode.preferenceValue)
            .apply()
        publish(context)
    }

    fun getBlurRadius(prefs: SharedPreferences, packageName: String): Int {
        val style = ScopedSettings.getString(prefs, packageName, NavigationStyle.PREFERENCE_KEY, NavigationStyle.DEFAULT_VALUE)
        return ScopedSettings.getBlurRadius(prefs, packageName, style, 18)
    }

    fun setBlurRadius(context: Context, packageName: String, radius: Int) {
        val p = prefs(context)
        val style = getStyle(p, packageName)
        val styleKey = if (style == NavigationStyle.LIQUID_GLASS) {
            ScopedSettings.KEY_LIQUID_BLUR_RADIUS
        } else {
            ScopedSettings.KEY_HYPER_BLUR_RADIUS
        }
        p.edit()
            .putInt(ScopedSettings.key(packageName, ScopedSettings.KEY_BLUR_RADIUS), radius)
            .putInt(ScopedSettings.key(packageName, styleKey), radius)
            .apply()
        publish(context)
    }

    fun isAdvancedMaterial(prefs: SharedPreferences, packageName: String): Boolean =
        ScopedSettings.getBoolean(prefs, packageName, ScopedSettings.KEY_ADVANCED_MATERIAL, true)

    fun setAdvancedMaterial(context: Context, packageName: String, value: Boolean) {
        prefs(context).edit()
            .putBoolean(ScopedSettings.key(packageName, ScopedSettings.KEY_ADVANCED_MATERIAL), value)
            .apply()
        publish(context)
    }

    fun getWalletVisibleTabs(prefs: SharedPreferences): Set<String> =
        ScopedSettings.getWalletVisibleTabs(prefs)

    fun setWalletVisibleTabs(context: Context, tabs: Set<String>) {
        val valid = tabs.intersect(ScopedSettings.WALLET_TAB_IDS).ifEmpty { ScopedSettings.WALLET_TAB_IDS }
        prefs(context).edit()
            .putStringSet(ScopedSettings.key("com.mipay.wallet", ScopedSettings.KEY_VISIBLE_TABS), valid)
            .apply()
        publish(context)
    }
}

/**
 * Entry point for the 15 third-party bottom-bar apps ported from ColdP/HyperChanger.
 * Strictly isolated from LiquidTab and HyperModifier packages to prevent any hook overlap.
 */
object HyperChangerEntry {
    private const val TAG = "MyHyperOS-HC"

    val SUPPORTED_PACKAGES: Set<String> = setOf(
        "com.tencent.tim",
        "com.netease.cloudmusic",
        "com.sina.weibo",
        "com.apple.android.music",
        "com.reddit.frontpage",
        "com.xiaomi.shop",
        "com.mipay.wallet",
        "com.lucky.luckyclient",
        "com.tencent.wemeet.app",
        "com.ss.android.ugc.lifeservices",
        "com.instagram.android",
        "com.twitter.android",
        "com.pinterest",
        "com.github.android",
        "cmb.pb",
    )

    fun onPackageLoaded(module: XposedModule, param: PackageLoadedParam) {
        val packageName = param.packageName
        if (packageName !in SUPPORTED_PACKAGES) return
        if (!runCatching { Application.getProcessName() == packageName }.getOrDefault(false)) return
        runCatching {
            val prefs = module.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
            if (!ScopedSettings.getBoolean(prefs, packageName, ScopedSettings.KEY_MODULE_ENABLED, true)) return
            if (!ScopedSettings.getBoolean(prefs, packageName, ScopedSettings.KEY_ENABLED, ScopedSettings.DEFAULT_BAR_ENABLED)) return
            val style = ScopedSettings.getString(prefs, packageName, NavigationStyle.PREFERENCE_KEY, NavigationStyle.DEFAULT_VALUE)
            val label = ScopedSettings.getLabelMode(prefs, packageName, LabelMode.DEFAULT_VALUE)
            val color = ScopedSettings.getString(prefs, packageName, ScopedSettings.KEY_COLOR_MODE, AppColorMode.DEFAULT_VALUE)
            val blur = ScopedSettings.getBlurRadius(prefs, packageName, style, 18)
            val advanced = ScopedSettings.getBoolean(prefs, packageName, ScopedSettings.KEY_ADVANCED_MATERIAL, true)
            val accent = NavigationAccentSettings.getColor(prefs, packageName)
            val loader = param.defaultClassLoader
            when (packageName) {
                "com.tencent.tim" -> AppBottomNavHooks.installTim(module, loader, blur, label, style, advanced, color, accent)
                "com.netease.cloudmusic" -> AppBottomNavHooks.installCloudMusic(module, loader, blur, label, style, advanced, color, accent)
                "com.sina.weibo" -> AppBottomNavHooks.installWeibo(module, loader, blur, label, style, advanced, color, accent)
                "com.apple.android.music" -> AppBottomNavHooks.installAppleMusic(module, loader, blur, label, style, advanced, color, accent)
                "com.reddit.frontpage" -> AppBottomNavHooks.installReddit(module, loader, blur, label, style, advanced, color, accent)
                "com.xiaomi.shop" -> AppBottomNavHooks.installXiaomiStore(module, loader, blur, label, style, advanced, color, accent)
                "com.mipay.wallet" -> AppBottomNavHooks.installXiaomiWallet(module, loader, blur, label, style, advanced, color, ScopedSettings.getWalletVisibleTabs(prefs), accent)
                "com.lucky.luckyclient" -> {
                    LuckinAntiDetectionHooks.install(module)
                    AppBottomNavHooks.installLuckinCoffee(module, loader, blur, label, style, advanced, color, accent)
                }
                "com.tencent.wemeet.app" -> AppBottomNavHooks.installTencentMeeting(module, loader, blur, label, style, advanced, color, accent)
                "com.ss.android.ugc.lifeservices" -> AppBottomNavHooks.installDouShengSheng(module, loader, blur, label, style, advanced, color, accent)
                "com.instagram.android" -> AppBottomNavHooks.installInstagram(module, loader, blur, label, style, advanced, color, accent)
                "com.twitter.android" -> AppBottomNavHooks.installX(module, loader, blur, label, style, advanced, color, accent)
                "com.pinterest" -> AppBottomNavHooks.installPinterest(module, loader, blur, label, style, advanced, color, accent)
                "com.github.android" -> AppBottomNavHooks.installGitHub(module, loader, blur, label, style, advanced, color, accent)
                "cmb.pb" -> AppBottomNavHooks.installCmbBank(module, blur, label, style, advanced, color, accent)
            }
            HookModuleLogger.log(module, ModuleLog.INFO, TAG, "Installed HyperChanger bottom navigation for $packageName")
        }.onFailure { error ->
            HookModuleLogger.log(module, ModuleLog.ERROR, TAG, "Could not install HyperChanger bottom navigation for $packageName", error)
        }
    }
}
