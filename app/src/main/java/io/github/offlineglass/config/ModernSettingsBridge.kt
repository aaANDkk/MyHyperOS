package io.github.offlineglass.config

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper

internal data class ThemeCrackScopeStatus(
    val systemFramework: Boolean,
    val themeManager: Boolean,
    val assistant: Boolean,
    val home: Boolean,
) {
    val allGranted: Boolean
        get() = systemFramework && themeManager && assistant && home

    val missingCount: Int
        get() = listOf(systemFramework, themeManager, assistant, home).count { !it }
}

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

    internal fun systemFrameworkScopeStatus(): String = runCatching {
        service?.scope?.let { if ("system" in it || "android" in it) "granted" else "absent" }
    }.getOrNull() ?: "unavailable"

    internal fun settingsScopeStatus(): String = runCatching {
        service?.scope?.let { if ("com.android.settings" in it) "granted" else "absent" }
    }.getOrNull() ?: "unavailable"

    /** Theme crack spans four hosts; return each host separately so the UI can render rows. */
    internal fun themeCrackScopeStatus(): ThemeCrackScopeStatus? = runCatching {
        service?.scope?.let { scope ->
            ThemeCrackScopeStatus(
                systemFramework = "system" in scope || "android" in scope,
                themeManager = "com.android.thememanager" in scope,
                assistant = "com.miui.personalassistant" in scope,
                home = "com.miui.home" in scope,
            )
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
                    publishNotifyIcon(
                        io.github.offlineglass.hook.notifyicon.NotifyIconSettingsStore.prefs(app),
                    )
                    if (io.github.offlineglass.hook.notifyicon.AnipRuleRepository.mirrorLocalToRemoteIfPresent(app)) {
                        io.github.offlineglass.hook.notifyicon.NotifyIconSettingsStore.notifySystemUi(
                            app,
                            reloadRules = true,
                        )
                    }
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

    internal fun publishNotifyIcon(prefs: SharedPreferences): Unit = synchronized(mirrorLock) {
        val current = service ?: return
        val snapshot = prefs.all
        runCatching {
            val remote = current.getRemotePreferences(
                io.github.offlineglass.hook.notifyicon.NotifyIconConfig.PREFS_NAME,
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
            check(edit.commit()) { "NotifyIcon remote settings commit failed" }
            Log.i("MyHyperOSModern", "notify_icon_settings published keys=${snapshot.size}")
        }.onFailure { Log.e("MyHyperOSModern", "notify_icon_settings publish failed", it) }
    }

    internal fun publishRemoteFile(name: String, source: java.io.File): Boolean = synchronized(mirrorLock) {
        val current = service ?: return false
        if (!source.isFile || source.length() == 0L) return false
        return runCatching {
            val pfd = current.openRemoteFile(name)
            android.os.ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { out ->
                out.channel.truncate(0L)
                source.inputStream().use { input ->
                    input.copyTo(out)
                }
                out.flush()
            }
            Log.i("MyHyperOSModern", "remote file published name=$name bytes=${source.length()}")
            true
        }.onFailure { Log.e("MyHyperOSModern", "remote file publish failed name=$name", it) }
            .getOrDefault(false)
    }
}
