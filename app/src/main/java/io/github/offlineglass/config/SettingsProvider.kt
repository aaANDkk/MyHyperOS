package io.github.offlineglass.config

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle

class SettingsProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        // Also covers upgrades where the manager UI is not opened before a
        // hooked application requests its configuration.
        context?.let {
            LocalSettings.applyFormalDefaultsOnce(it)
        }
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val context = requireNotNull(context)
        if (io.github.offlineglass.BuildConfig.INCLUDE_SYSTEM_UI && method == ControlCenterBlueprint.REPORT)
            return ControlCenterBlueprint.receiveOrder(context, extras)
        if (io.github.offlineglass.BuildConfig.INCLUDE_SYSTEM_UI && method == ControlCenterBlueprint.CARD_LABEL_REPORT)
            return ControlCenterBlueprint.receiveCardLabel(context, extras)
        if (io.github.offlineglass.BuildConfig.INCLUDE_SYSTEM_UI && method == ControlCenterBlueprint.TILE_ICON_REPORT)
            return ControlCenterBlueprint.receiveTileIcon(context, extras)
        if (io.github.offlineglass.BuildConfig.INCLUDE_SYSTEM_UI && method == ControlCenterBlueprint.FUSION_MODE_REPORT)
            return ControlCenterBlueprint.receiveFusionMode(context, extras)
        if (io.github.offlineglass.BuildConfig.INCLUDE_SYSTEM_UI && method == io.github.offlineglass.hook.adapters.systemui.SystemUiBlur.REPORT) {
            return io.github.offlineglass.hook.adapters.systemui.SystemUiBlur.receiveReport(context, extras)
        }
        return when (method) {
            ConfigContract.METHOD_DOUYIN_TOP_TABS -> {
                val callers = context.packageManager.getPackagesForUid(android.os.Binder.getCallingUid()).orEmpty()
                val accepted = "com.ss.android.ugc.aweme" in callers && arg == "com.ss.android.ugc.aweme"
                if (accepted) extras?.getString(ConfigContract.KEY_DOUYIN_TOP_TABS)?.let {
                    LocalSettings.reportDouyinTopChannels(context, it)
                }
                Bundle().apply { putBoolean("accepted", accepted) }
            }
            ConfigContract.METHOD_NETEASE_TABS -> {
                val callers = context.packageManager.getPackagesForUid(android.os.Binder.getCallingUid()).orEmpty()
                val observed = extras?.getInt(ConfigContract.KEY_HIDDEN_MASK, -1) ?: -1
                if ("com.netease.cloudmusic" in callers && observed and 6 == observed)
                    LocalSettings.reconcileNeteaseTabs(context, observed)
                else Bundle.EMPTY
            }
            ConfigContract.METHOD_SPOTIFY_TABS -> {
                val callers = context.packageManager.getPackagesForUid(android.os.Binder.getCallingUid()).orEmpty()
                val bundle = extras
                val accepted = "com.spotify.music" in callers && arg == "com.spotify.music" && bundle != null
                if (accepted && bundle != null) {
                    val changed = bundle.getInt("changed_mask") and 24
                    val current = LocalSettings.configFor(context, "com.spotify.music")
                    val hidden = bundle.getInt(ConfigContract.KEY_HIDDEN_MASK)
                    val available = bundle.getBoolean(ConfigContract.KEY_SPOTIFY_PREMIUM_AVAILABLE, true)
                    val next = current.copy(hiddenMask = (current.hiddenMask and changed.inv()) or (hidden and changed),
                        spotifyPremiumAvailable = available,
                        spotifyCreateCommand = current.spotifyCreateCommand && changed and 16 == 0)
                    if (next != current) LocalSettings.setAppConfig(context, "com.spotify.music", next, spotifyNativeOrigin = changed and 16 != 0)
                }
                Bundle().apply { putBoolean("accepted", accepted) }
            }
            ConfigContract.METHOD_REPORT_NAVIGATION -> {
                val packageName = arg.orEmpty()
                val callers = context.packageManager.getPackagesForUid(android.os.Binder.getCallingUid()).orEmpty()
                if (packageName in callers) {
                    extras?.getStringArrayList(ConfigContract.KEY_NAVIGATION_LABELS)?.let {
                        LocalSettings.reportNavigationLabels(context, packageName, it)
                    }
                }
                Bundle.EMPTY
            }
            ConfigContract.METHOD_GET -> {
                val packageName = arg.orEmpty()
                LocalSettings.configSnapshot(context, packageName).apply {
                    // The provider runs in the module's own process, whose
                    // configuration still tracks the real device state even
                    // when a hooked app's process is pinned to the day
                    // configuration by HyperOS force-dark.
                    putBoolean(ConfigContract.KEY_SYSTEM_DARK, SystemTheme.isDark(context))
                }
            }

            ConfigContract.METHOD_REPORT_ACTIVE -> {
                arg?.takeIf { it.isNotBlank() }?.let { LocalSettings.reportActive(context, it) }
                Bundle.EMPTY
            }

            ConfigContract.METHOD_SNAPSHOT -> {
                val settings = LocalSettings.snapshot(context)
                Bundle().apply {
                    putString(ConfigContract.KEY_LAST_ACTIVE_PACKAGE, settings.lastActivePackage)
                    putLong(ConfigContract.KEY_LAST_ACTIVE_TIME, settings.lastActiveTime)
                }
            }

            ConfigContract.METHOD_MI_MARKET_TAB_GET -> {
                Bundle().apply {
                    putBoolean(
                        ConfigContract.KEY_MI_MARKET_TAB_ENABLED,
                        LocalSettings.miMarketTabEnabled(context, arg.orEmpty()),
                    )
                }
            }

            ConfigContract.METHOD_MI_MARKET_TAB_SET -> {
                val callingUid = android.os.Binder.getCallingUid()
                val callers = context.packageManager.getPackagesForUid(callingUid).orEmpty()
                val accepted = callingUid == android.os.Process.myUid() || "com.xiaomi.market" in callers
                if (accepted) {
                    val enabled = extras?.getBoolean(ConfigContract.KEY_MI_MARKET_TAB_ENABLED, true) ?: true
                    LocalSettings.setMiMarketTabEnabled(context, arg.orEmpty(), enabled)
                }
                Bundle().apply { putBoolean("accepted", accepted) }
            }

            else -> super.call(method, arg, extras) ?: Bundle.EMPTY
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val packageName = selectionArgs?.firstOrNull().orEmpty()
        val config = LocalSettings.configFor(requireNotNull(context), packageName)
        return MatrixCursor(arrayOf("package", "enabled", "blur", "light_alpha", "dark_alpha")).apply {
            addRow(arrayOf<Any?>(
                packageName,
                if (config.enabled) 1 else 0,
                config.blurRadius,
                config.lightAlpha,
                config.darkAlpha,
            ))
        }
    }

    override fun getType(uri: Uri): String = "vnd.android.cursor.item/vnd.offlineglass.config"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
