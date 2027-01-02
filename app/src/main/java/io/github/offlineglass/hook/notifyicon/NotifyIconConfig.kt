package io.github.offlineglass.hook.notifyicon

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import io.github.offlineglass.config.ModernSettingsBridge

internal object NotifyIconConfig {
    const val PREFS_NAME = "notify_icon_settings"
    const val ANIP_REMOTE_FILE = "anip_bundle.zip"
    const val ACTION_REFRESH_ICONS = "io.github.aaandkk.myhyperos.action.REFRESH_STATUS_BAR_ICONS"
    const val EXTRA_RELOAD_RULES = "reload_rules"

    const val SYNC_PROXY_1 = 0
    const val SYNC_PROXY_2 = 1
    const val SYNC_DIRECT = 2

    const val KEY_ENABLED = "enabled"
    const val KEY_ICON_RULE_FIX = "icon_rule_fix"
    const val KEY_USE_PLACEHOLDER = "use_placeholder"
    const val KEY_AUTO_UPDATE_RULES = "auto_update_rules"
    const val KEY_SYNC_SOURCE = "sync_source"
    const val KEY_UNLOCK_ICON_COUNT = "unlock_icon_count"
    const val KEY_MAX_ICON_COUNT = "max_icon_count"
    const val KEY_USE_SYSTEM_INVERSION = "use_system_inversion"
    const val KEY_GROUP_SUMMARY_ICON = "group_summary_icon"
    const val KEY_MEDIA_NOTIFY_ICON = "media_notify_icon"
    const val KEY_DARK_ICON_ALPHA = "dark_icon_alpha"
    const val KEY_LIGHT_ICON_ALPHA = "light_icon_alpha"
    const val KEY_DISABLED_PACKAGES = "disabled_packages"
    const val KEY_OVERLAY_PACKAGES = "overlay_packages"
    const val KEY_LAST_SYNC_TIME = "last_sync_time"
    const val KEY_LAST_RULE_TAG = "last_rule_tag"
    const val KEY_LAST_RULE_COUNT = "last_rule_count"
}

internal data class NotifyIconPrefs(
    val enabled: Boolean = true,
    val iconRuleFix: Boolean = true,
    val usePlaceholder: Boolean = false,
    val autoUpdateRules: Boolean = true,
    val syncSource: Int = NotifyIconConfig.SYNC_PROXY_1,
    val unlockIconCount: Boolean = true,
    val maxIconCount: Int = 5,
    val useSystemInversion: Boolean = false,
    val groupSummaryIcon: Boolean = true,
    val mediaNotifyIcon: Boolean = true,
    val darkIconAlpha: Int = 95,
    val lightIconAlpha: Int = 95,
    val disabledPackages: Set<String> = emptySet(),
    val overlayPackages: Set<String> = emptySet(),
    val lastSyncTime: Long = 0L,
    val lastRuleTag: String = "",
    val lastRuleCount: Int = 0,
) {
    fun isPackageRuleEnabled(packageName: String): Boolean = packageName !in disabledPackages

    fun isPackageOverlay(packageName: String, defaultOverlay: Boolean): Boolean =
        if (packageName in overlayPackages) !defaultOverlay else defaultOverlay
}

internal object NotifyIconSettingsStore {
    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(NotifyIconConfig.PREFS_NAME, Context.MODE_PRIVATE)

    fun readFrom(p: SharedPreferences): NotifyIconPrefs = NotifyIconPrefs(
        enabled = p.getBoolean(NotifyIconConfig.KEY_ENABLED, true),
        iconRuleFix = p.getBoolean(NotifyIconConfig.KEY_ICON_RULE_FIX, true),
        usePlaceholder = p.getBoolean(NotifyIconConfig.KEY_USE_PLACEHOLDER, false),
        autoUpdateRules = p.getBoolean(NotifyIconConfig.KEY_AUTO_UPDATE_RULES, true),
        syncSource = p.getInt(NotifyIconConfig.KEY_SYNC_SOURCE, NotifyIconConfig.SYNC_PROXY_1)
            .coerceIn(NotifyIconConfig.SYNC_PROXY_1, NotifyIconConfig.SYNC_DIRECT),
        unlockIconCount = p.getBoolean(NotifyIconConfig.KEY_UNLOCK_ICON_COUNT, true),
        maxIconCount = p.getInt(NotifyIconConfig.KEY_MAX_ICON_COUNT, 5).coerceIn(0, 20),
        useSystemInversion = p.getBoolean(NotifyIconConfig.KEY_USE_SYSTEM_INVERSION, false),
        groupSummaryIcon = p.getBoolean(NotifyIconConfig.KEY_GROUP_SUMMARY_ICON, true),
        mediaNotifyIcon = p.getBoolean(NotifyIconConfig.KEY_MEDIA_NOTIFY_ICON, true),
        darkIconAlpha = p.getInt(NotifyIconConfig.KEY_DARK_ICON_ALPHA, 95).coerceIn(0, 100),
        lightIconAlpha = p.getInt(NotifyIconConfig.KEY_LIGHT_ICON_ALPHA, 95).coerceIn(0, 100),
        disabledPackages = p.getStringSet(NotifyIconConfig.KEY_DISABLED_PACKAGES, emptySet())
            ?.toSet() ?: emptySet(),
        overlayPackages = p.getStringSet(NotifyIconConfig.KEY_OVERLAY_PACKAGES, emptySet())
            ?.toSet() ?: emptySet(),
        lastSyncTime = p.getLong(NotifyIconConfig.KEY_LAST_SYNC_TIME, 0L),
        lastRuleTag = p.getString(NotifyIconConfig.KEY_LAST_RULE_TAG, "").orEmpty(),
        lastRuleCount = p.getInt(NotifyIconConfig.KEY_LAST_RULE_COUNT, 0),
    )

    fun load(context: Context): NotifyIconPrefs = readFrom(prefs(context))

    fun save(context: Context, value: NotifyIconPrefs, reloadRules: Boolean = false) {
        val sp = prefs(context)
        sp.edit()
            .putBoolean(NotifyIconConfig.KEY_ENABLED, value.enabled)
            .putBoolean(NotifyIconConfig.KEY_ICON_RULE_FIX, value.iconRuleFix)
            .putBoolean(NotifyIconConfig.KEY_USE_PLACEHOLDER, value.usePlaceholder)
            .putBoolean(NotifyIconConfig.KEY_AUTO_UPDATE_RULES, value.autoUpdateRules)
            .putInt(NotifyIconConfig.KEY_SYNC_SOURCE, value.syncSource)
            .putBoolean(NotifyIconConfig.KEY_UNLOCK_ICON_COUNT, value.unlockIconCount)
            .putInt(NotifyIconConfig.KEY_MAX_ICON_COUNT, value.maxIconCount.coerceIn(0, 20))
            .putBoolean(NotifyIconConfig.KEY_USE_SYSTEM_INVERSION, value.useSystemInversion)
            .putBoolean(NotifyIconConfig.KEY_GROUP_SUMMARY_ICON, value.groupSummaryIcon)
            .putBoolean(NotifyIconConfig.KEY_MEDIA_NOTIFY_ICON, value.mediaNotifyIcon)
            .putInt(NotifyIconConfig.KEY_DARK_ICON_ALPHA, value.darkIconAlpha.coerceIn(0, 100))
            .putInt(NotifyIconConfig.KEY_LIGHT_ICON_ALPHA, value.lightIconAlpha.coerceIn(0, 100))
            .putStringSet(NotifyIconConfig.KEY_DISABLED_PACKAGES, value.disabledPackages.toSet())
            .putStringSet(NotifyIconConfig.KEY_OVERLAY_PACKAGES, value.overlayPackages.toSet())
            .putLong(NotifyIconConfig.KEY_LAST_SYNC_TIME, value.lastSyncTime)
            .putString(NotifyIconConfig.KEY_LAST_RULE_TAG, value.lastRuleTag)
            .putInt(NotifyIconConfig.KEY_LAST_RULE_COUNT, value.lastRuleCount)
            .apply()
        ModernSettingsBridge.publishNotifyIcon(sp)
        notifySystemUi(context, reloadRules)
    }

    fun notifySystemUi(context: Context, reloadRules: Boolean = false) {
        runCatching {
            context.applicationContext.sendBroadcast(
                Intent(NotifyIconConfig.ACTION_REFRESH_ICONS)
                    .setPackage("com.android.systemui")
                    .putExtra(NotifyIconConfig.EXTRA_RELOAD_RULES, reloadRules),
            )
        }
    }
}
