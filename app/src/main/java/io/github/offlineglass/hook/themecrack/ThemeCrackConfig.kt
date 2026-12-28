package io.github.offlineglass.hook.themecrack

import android.content.Context
import android.content.SharedPreferences
import io.github.offlineglass.config.ModernSettingsBridge

/**
 * Configuration for the merged "HyperOS 主题破解" feature.
 *
 * The feature intentionally has its own preference file and its own switch in
 * the manager UI. It must never be gated by the per-app glass/corner switches:
 * disabling the launcher's corner optimization, for example, must leave the
 * launcher's theme hooks untouched.
 */
object ThemeCrackConfig {
    const val PREFS_NAME = "theme_crack_settings"
    const val KEY_ENABLED = "enabled"
    const val DEFAULT_ENABLED = false
}

data class ThemeCrackPrefs(
    val enabled: Boolean = ThemeCrackConfig.DEFAULT_ENABLED,
)

object ThemeCrackSettingsStore {
    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(ThemeCrackConfig.PREFS_NAME, Context.MODE_PRIVATE)

    fun load(context: Context): ThemeCrackPrefs =
        ThemeCrackPrefs(prefs(context).getBoolean(ThemeCrackConfig.KEY_ENABLED, ThemeCrackConfig.DEFAULT_ENABLED))

    fun save(context: Context, value: ThemeCrackPrefs) {
        val p = prefs(context)
        p.edit().putBoolean(ThemeCrackConfig.KEY_ENABLED, value.enabled).apply()
        ModernSettingsBridge.publishThemeCrack(p)
    }
}
