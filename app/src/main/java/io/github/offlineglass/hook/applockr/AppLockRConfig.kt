package io.github.offlineglass.hook.applockr

import android.content.Context
import android.content.SharedPreferences
import io.github.offlineglass.config.ModernSettingsBridge

/** Configuration contract for the merged APPLock-R system_server keep-alive hook. */
object AppLockRConfig {
    const val PREFS_NAME = "applockr_settings"
    const val KEY_ENABLED = "enabled"
    const val KEY_PACKAGES = "protected_packages"
    const val KEY_BLOCK_SWIPE_CLEAN = "block_swipe_clean"
    const val KEY_BLOCK_ONE_KEY_CLEAN = "block_one_key_clean"
    const val KEY_CLEAN_MODE = "clean_mode"

    const val CLEAN_MODE_WHITELIST = 0
    const val CLEAN_MODE_BLACKLIST = 1

    const val DEFAULT_ENABLED = false
    const val DEFAULT_BLOCK_SWIPE_CLEAN = true
    const val DEFAULT_BLOCK_ONE_KEY_CLEAN = true
    const val DEFAULT_CLEAN_MODE = CLEAN_MODE_WHITELIST
}

data class AppLockRPrefs(
    val enabled: Boolean = AppLockRConfig.DEFAULT_ENABLED,
    val blockSwipeClean: Boolean = AppLockRConfig.DEFAULT_BLOCK_SWIPE_CLEAN,
    val blockOneKeyClean: Boolean = AppLockRConfig.DEFAULT_BLOCK_ONE_KEY_CLEAN,
    val cleanMode: Int = AppLockRConfig.DEFAULT_CLEAN_MODE,
    val protectedPackages: Set<String> = emptySet(),
)

object AppLockRSettingsStore {
    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(AppLockRConfig.PREFS_NAME, Context.MODE_PRIVATE)

    fun load(context: Context): AppLockRPrefs {
        val p = prefs(context)
        val rawSet = p.getStringSet(AppLockRConfig.KEY_PACKAGES, emptySet())
        return AppLockRPrefs(
            enabled = p.getBoolean(AppLockRConfig.KEY_ENABLED, AppLockRConfig.DEFAULT_ENABLED),
            blockSwipeClean = p.getBoolean(AppLockRConfig.KEY_BLOCK_SWIPE_CLEAN, AppLockRConfig.DEFAULT_BLOCK_SWIPE_CLEAN),
            blockOneKeyClean = p.getBoolean(AppLockRConfig.KEY_BLOCK_ONE_KEY_CLEAN, AppLockRConfig.DEFAULT_BLOCK_ONE_KEY_CLEAN),
            cleanMode = p.getInt(AppLockRConfig.KEY_CLEAN_MODE, AppLockRConfig.DEFAULT_CLEAN_MODE)
                .takeIf { it == AppLockRConfig.CLEAN_MODE_WHITELIST || it == AppLockRConfig.CLEAN_MODE_BLACKLIST }
                ?: AppLockRConfig.DEFAULT_CLEAN_MODE,
            protectedPackages = rawSet?.toSet() ?: emptySet(),
        )
    }

    fun save(context: Context, value: AppLockRPrefs) {
        val p = prefs(context)
        p.edit()
            .putBoolean(AppLockRConfig.KEY_ENABLED, value.enabled)
            .putBoolean(AppLockRConfig.KEY_BLOCK_SWIPE_CLEAN, value.blockSwipeClean)
            .putBoolean(AppLockRConfig.KEY_BLOCK_ONE_KEY_CLEAN, value.blockOneKeyClean)
            .putInt(AppLockRConfig.KEY_CLEAN_MODE, value.cleanMode)
            .putStringSet(AppLockRConfig.KEY_PACKAGES, HashSet(value.protectedPackages))
            .apply()
        ModernSettingsBridge.publishAppLockR(p)
    }
}
