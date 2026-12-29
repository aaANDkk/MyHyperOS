package io.github.offlineglass.config

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper

/** Private local settings stay authoritative; atomically mirror their revision to the framework. */
object ModernSettingsBridge {
    @Volatile private var service: XposedService? = null
    @Volatile private var started = false
    private var publishedRevision = Long.MIN_VALUE
    private val mirrorLock = Any()

    internal fun healthScopeStatus(): String = runCatching {
        service?.scope?.let { if ("com.mi.health" in it) "granted" else "absent" }
    }.getOrNull() ?: "unavailable"

    internal fun systemUiScopeStatus(): String = runCatching {
        service?.scope?.let { if ("com.android.systemui" in it) "granted" else "absent" }
    }.getOrNull() ?: "unavailable"

    internal fun deviceCenterScopeStatus(): String = runCatching {
        service?.scope?.let { scope ->
            listOf("com.milink.service", "com.xiaomi.smarthome").joinToString { owner ->
                "$owner=${if (owner in scope) "granted" else "absent"}"
            }
        }
    }.getOrNull() ?: "unavailable"

    internal fun sidebarScopeStatus(): String = runCatching {
        service?.scope?.let { if ("com.miui.securitycenter" in it) "granted" else "absent" }
    }.getOrNull() ?: "unavailable"

    internal fun systemFrameworkScopeStatus(): String = runCatching {
        service?.scope?.let { if ("system" in it || "android" in it) "granted" else "absent" }
    }.getOrNull() ?: "unavailable"

    internal fun settingsScopeStatus(): String = runCatching {
        service?.scope?.let { if ("com.android.settings" in it) "granted" else "absent" }
    }.getOrNull() ?: "unavailable"

    /**
     * Theme crack spans four hosts. Keep the status explicit in the manager so
     * the user can see which of the four LSPosed scopes still need ticking.
     */
    internal fun themeCrackScopeSummary(): String? = runCatching {
        service?.scope?.let { scope ->
            listOf(
                "系统框架" to (("system" in scope) || ("android" in scope)),
                "主题壁纸" to ("com.android.thememanager" in scope),
                "智能助理" to ("com.miui.personalassistant" in scope),
                "系统桌面" to ("com.miui.home" in scope),
            ).joinToString(" · ") { (label, granted) ->
                "$label ${if (granted) "✓" else "✗"}"
            }
        }
    }.getOrNull()

    internal fun facebookScopeStatus(): String = runCatching {
        service?.scope?.let { if ("com.facebook.katana" in it) "granted" else "absent" }
    }.getOrNull() ?: "unavailable"

    @Synchronized fun initialize(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
            override fun onServiceBind(value: XposedService) {
                synchronized(LocalSettings) {
                    synchronized(mirrorLock) {
                        service = value
                        publishedRevision = Long.MIN_VALUE
                    }
                    LocalSettings.applyFormalDefaultsOnce(app)
                    publish(LocalSettings.exportPreferences(app))
                    publishHyperModifier(com.aritxonly.myhypermodifier.HyperModifierSettingsStore.prefs(app))
                    publishHyperChanger(btm.m.os4.systemuihook.HyperChangerSettingsStore.prefs(app))
                    publishAppLockR(io.github.offlineglass.hook.applockr.AppLockRSettingsStore.prefs(app))
                    publishSystemSettings(io.github.offlineglass.hook.settings.SystemSettingsStore.prefs(app))
                    publishThemeCrack(
                        io.github.offlineglass.hook.themecrack.ThemeCrackSettingsStore.prefs(app),
                    )
                }
            }
            override fun onServiceDied(value: XposedService) {
                synchronized(mirrorLock) {
                    if (service === value) {
                        service = null
                        publishedRevision = Long.MIN_VALUE
                    }
                }
            }
        })
    }

    /** Serialized independently of UI commits. Copy one consistent local revision. */
    internal fun publish(prefs: SharedPreferences): Unit = synchronized(mirrorLock) {
        val current = service ?: return
        val snapshot = prefs.all
        val revision = snapshot["revision"] as? Long ?: -1L
        if (revision < 0L || revision == publishedRevision) return
        runCatching {
            val remote = current.getRemotePreferences("offline_glass")
            val edit = remote.edit().clear()
            snapshot.forEach { (key, value) ->
                when (value) {
                    is String -> edit.putString(key, value)
                    is Boolean -> edit.putBoolean(key, value)
                    is Int -> edit.putInt(key, value)
                    is Long -> edit.putLong(key, value)
                    is Float -> edit.putFloat(key, value)
                    is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }
            check(edit.commit()) { "Framework settings commit failed" }
            publishedRevision = revision
            Log.i("LiquidTabModern", "remote settings published revision=$revision")
        }.onFailure { Log.e("LiquidTabModern", "Remote settings export failed; local settings retained", it) }
    }

    internal fun publishHyperModifier(prefs: SharedPreferences): Unit = synchronized(mirrorLock) {
        val current = service ?: return
        val snapshot = prefs.all
        runCatching {
            val remote = current.getRemotePreferences(com.aritxonly.myhypermodifier.HyperModifierSettingsStore.PREFS_NAME)
            val edit = remote.edit().clear()
            snapshot.forEach { (key, value) ->
                when (value) {
                    is String -> edit.putString(key, value)
                    is Boolean -> edit.putBoolean(key, value)
                    is Int -> edit.putInt(key, value)
                    is Long -> edit.putLong(key, value)
                    is Float -> edit.putFloat(key, value)
                    is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }
            check(edit.commit()) { "HyperModifier remote settings commit failed" }
            Log.i("MyHyperOSModern", "modifier_settings published keys=${snapshot.size}")
        }.onFailure { Log.e("MyHyperOSModern", "modifier_settings publish failed", it) }
    }

    internal fun publishAppLockR(prefs: SharedPreferences): Unit = synchronized(mirrorLock) {
        val current = service ?: return
        val snapshot = prefs.all
        runCatching {
            val remote = current.getRemotePreferences(io.github.offlineglass.hook.applockr.AppLockRConfig.PREFS_NAME)
            val edit = remote.edit().clear()
            snapshot.forEach { (key, value) ->
                when (value) {
                    is String -> edit.putString(key, value)
                    is Boolean -> edit.putBoolean(key, value)
                    is Int -> edit.putInt(key, value)
                    is Long -> edit.putLong(key, value)
                    is Float -> edit.putFloat(key, value)
                    is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }
            check(edit.commit()) { "APPLock-R remote settings commit failed" }
            Log.i("MyHyperOSModern", "applockr_settings published keys=${snapshot.size}")
        }.onFailure { Log.e("MyHyperOSModern", "applockr_settings publish failed", it) }
    }

    internal fun publishSystemSettings(prefs: SharedPreferences): Unit = synchronized(mirrorLock) {
        val current = service ?: return
        val snapshot = prefs.all
        runCatching {
            val remote = current.getRemotePreferences(
                io.github.offlineglass.hook.settings.SystemSettingsConfig.PREFS_NAME,
            )
            val edit = remote.edit().clear()
            snapshot.forEach { (key, value) ->
                when (value) {
                    is String -> edit.putString(key, value)
                    is Boolean -> edit.putBoolean(key, value)
                    is Int -> edit.putInt(key, value)
                    is Long -> edit.putLong(key, value)
                    is Float -> edit.putFloat(key, value)
                    is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }
            check(edit.commit()) { "SystemSettings remote settings commit failed" }
            Log.i("MyHyperOSModern", "system_settings_enhancements published keys=${snapshot.size}")
        }.onFailure { Log.e("MyHyperOSModern", "system_settings_enhancements publish failed", it) }
    }

    internal fun publishThemeCrack(prefs: SharedPreferences): Unit = synchronized(mirrorLock) {
        val current = service ?: return
        val snapshot = prefs.all
        runCatching {
            val remote = current.getRemotePreferences(
                io.github.offlineglass.hook.themecrack.ThemeCrackConfig.PREFS_NAME,
            )
            val edit = remote.edit().clear()
            snapshot.forEach { (key, value) ->
                when (value) {
                    is String -> edit.putString(key, value)
                    is Boolean -> edit.putBoolean(key, value)
                    is Int -> edit.putInt(key, value)
                    is Long -> edit.putLong(key, value)
                    is Float -> edit.putFloat(key, value)
                    is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }
            check(edit.commit()) { "Theme crack settings commit failed" }
            Log.i("MyHyperOSModern", "theme_crack_settings published keys=${snapshot.size}")
        }.onFailure { Log.e("MyHyperOSModern", "theme_crack_settings publish failed", it) }
    }

    internal fun publishHyperChanger(prefs: SharedPreferences): Unit = synchronized(mirrorLock) {
        val current = service ?: return
        val snapshot = prefs.all
        runCatching {
            val remote = current.getRemotePreferences(
                btm.m.os4.systemuihook.HyperChangerSettingsStore.PREFS_NAME,
            )
            val edit = remote.edit().clear()
            snapshot.forEach { (key, value) ->
                when (value) {
                    is String -> edit.putString(key, value)
                    is Boolean -> edit.putBoolean(key, value)
                    is Int -> edit.putInt(key, value)
                    is Long -> edit.putLong(key, value)
                    is Float -> edit.putFloat(key, value)
                    is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }
            check(edit.commit()) { "HyperChanger remote settings commit failed" }
            Log.i("MyHyperOSModern", "myhyperos_hc published keys=${snapshot.size}")
        }.onFailure { Log.e("MyHyperOSModern", "myhyperos_hc publish failed", it) }
    }
}
