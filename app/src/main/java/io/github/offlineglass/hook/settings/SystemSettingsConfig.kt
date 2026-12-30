package io.github.offlineglass.hook.settings

import android.content.Context
import android.content.SharedPreferences
import io.github.offlineglass.config.ModernSettingsBridge

/** Configuration contract for HyperOS System Settings (`com.android.settings`) hooks. */
object SystemSettingsConfig {
    const val PACKAGE_NAME = "com.android.settings"
    const val PREFS_NAME = "system_settings_enhancements"
    const val KEY_ENABLED = "enabled"
    const val KEY_ICON_BEAUTIFY = "icon_beautify"
    const val KEY_ICON_STYLE = "icon_style"
    const val KEY_GOOGLE_ENTRY = "google_entry"
    const val KEY_LSPOSED_ENTRY = "lsposed_entry"

    const val STYLE_FLAT = "flat"
    const val STYLE_SKEUOMORPHIC = "skeuomorphic"

    const val DEFAULT_ENABLED = true
    const val DEFAULT_ICON_BEAUTIFY = true
    const val DEFAULT_ICON_STYLE = STYLE_FLAT
    const val DEFAULT_GOOGLE_ENTRY = true
    const val DEFAULT_LSPOSED_ENTRY = true

    fun normalizeIconStyle(raw: String?): String =
        if (raw == STYLE_SKEUOMORPHIC) STYLE_SKEUOMORPHIC else STYLE_FLAT

    /**
     * Detects HyperOS/MIUI tablet vs phone using `miui.os.Build.IS_TABLET` with
     * `ro.build.characteristics` fallback (matching HyperCeiler's DeviceHelper.Miui.isPad).
     */
    fun isTabletDevice(): Boolean {
        runCatching {
            val buildCls = Class.forName("miui.os.Build")
            val field = buildCls.getField("IS_TABLET")
            if (field.getBoolean(null)) return true
        }
        return runCatching {
            val sp = Class.forName("android.os.SystemProperties")
            val get = sp.getMethod("get", String::class.java, String::class.java)
            val characteristics = (get.invoke(null, "ro.build.characteristics", "") as? String).orEmpty()
            characteristics.contains("tablet", ignoreCase = true)
        }.getOrDefault(false)
    }
}

data class SystemSettingsPrefs(
    val enabled: Boolean = SystemSettingsConfig.DEFAULT_ENABLED,
    val iconBeautify: Boolean = SystemSettingsConfig.DEFAULT_ICON_BEAUTIFY,
    val iconStyle: String = SystemSettingsConfig.DEFAULT_ICON_STYLE,
    val googleEntry: Boolean = SystemSettingsConfig.DEFAULT_GOOGLE_ENTRY,
    val lsposedEntry: Boolean = SystemSettingsConfig.DEFAULT_LSPOSED_ENTRY,
)

object SystemSettingsStore {
    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(SystemSettingsConfig.PREFS_NAME, Context.MODE_PRIVATE)

    fun load(context: Context): SystemSettingsPrefs {
        val p = prefs(context)
        return SystemSettingsPrefs(
            enabled = p.getBoolean(SystemSettingsConfig.KEY_ENABLED, SystemSettingsConfig.DEFAULT_ENABLED),
            iconBeautify = p.getBoolean(SystemSettingsConfig.KEY_ICON_BEAUTIFY, SystemSettingsConfig.DEFAULT_ICON_BEAUTIFY),
            iconStyle = SystemSettingsConfig.normalizeIconStyle(
                p.getString(SystemSettingsConfig.KEY_ICON_STYLE, SystemSettingsConfig.DEFAULT_ICON_STYLE),
            ),
            googleEntry = p.getBoolean(SystemSettingsConfig.KEY_GOOGLE_ENTRY, SystemSettingsConfig.DEFAULT_GOOGLE_ENTRY),
            lsposedEntry = p.getBoolean(SystemSettingsConfig.KEY_LSPOSED_ENTRY, SystemSettingsConfig.DEFAULT_LSPOSED_ENTRY),
        )
    }

    fun save(context: Context, value: SystemSettingsPrefs) {
        val p = prefs(context)
        p.edit()
            .putBoolean(SystemSettingsConfig.KEY_ENABLED, value.enabled)
            .putBoolean(SystemSettingsConfig.KEY_ICON_BEAUTIFY, value.iconBeautify)
            .putString(SystemSettingsConfig.KEY_ICON_STYLE, SystemSettingsConfig.normalizeIconStyle(value.iconStyle))
            .putBoolean(SystemSettingsConfig.KEY_GOOGLE_ENTRY, value.googleEntry)
            .putBoolean(SystemSettingsConfig.KEY_LSPOSED_ENTRY, value.lsposedEntry)
            .apply()
        ModernSettingsBridge.publishSystemSettings(p)
    }
}
