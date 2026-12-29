package io.github.offlineglass.hook.settings

import android.app.Application
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.util.SparseArray
import android.util.TypedValue
import io.github.libxposed.api.XposedModule
import io.github.offlineglass.BuildConfig
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

/**
 * Lightweight, event-driven hooks for HyperOS System Settings (`com.android.settings`):
 *  1. Qure G2 continuous-curvature icon beautification (50 crisp 2x lossless WebP icons built-in,
 *     automatically mapping `ic_my_device` -> `ic_my_device_pad` on tablets and `ic_my_device` on
 *     phones; O(1) SparseArray lookup with near-zero overhead).
 *  2. Google Settings homepage entry unlocked via `MiuiSettings.updateHeaderList` ->
 *     `AddGoogleSettingsHeaders` (inspired by ReChronoRain/HyperCeiler, deduplicated for global ROMs).
 */
internal object SystemSettingsHook {
    private const val SETTINGS_PKG = SystemSettingsConfig.PACKAGE_NAME
    private const val GMS_PKG = "com.google.android.gms"
    private const val ASSET_DIR_FLAT = "assets/settings_icons/"
    private const val ASSET_DIR_SKEUO = "assets/settings_icons_wujie/"
    // Icons are rendered at 200x200 px (2x supersampled over stock 100px @ xxhdpi=480dpi -> 33.33dp).
    private const val ICON_BITMAP_DENSITY = 960

    @Volatile private var installed = false
    @Volatile private var enabled = SystemSettingsConfig.DEFAULT_ENABLED
    @Volatile private var iconBeautify = SystemSettingsConfig.DEFAULT_ICON_BEAUTIFY
    @Volatile private var iconStyle = SystemSettingsConfig.DEFAULT_ICON_STYLE
    @Volatile private var googleEntry = SystemSettingsConfig.DEFAULT_GOOGLE_ENTRY
    @Volatile private var isPad = false
    @Volatile private var moduleApkPath: String? = null
    @Volatile private var idToAssetName: SparseArray<String>? = null

    private val bitmapCache = ConcurrentHashMap<String, Bitmap>()
    private val mapLock = Any()
    private val zipLock = Any()
    @Volatile private var cachedZip: ZipFile? = null

    // Exact drawable resource names in `com.android.settings` matching our 50 bundled Qure G2 icons.
    // On tablets (`isPad == true`), `ic_my_device` automatically resolves to `ic_my_device_pad.webp`.
    private val ICON_RESOURCE_NAMES = listOf(
        "com_android_thememanager",
        "device_description_battery",
        "device_description_camera",
        "device_description_cpu",
        "device_description_model",
        "device_description_ram",
        "device_description_resolution",
        "device_description_screen",
        "device_description_snapdragon_cpu",
        "dynamic_item_icon",
        "healthy_use_device_icon",
        "ic_accessibility_function",
        "ic_account_settings",
        "ic_app_timer",
        "ic_battery_settings",
        "ic_bluetooth_settings",
        "ic_bugreport_settings",
        "ic_device_connection",
        "ic_display_settings",
        "ic_enhanced",
        "ic_google_settings",
        "ic_hyper_ai",
        "ic_interconnection",
        "ic_minors_control",
        "ic_miui_home_settings",
        "ic_miui_lab_settings",
        "ic_multiple_users",
        "ic_my_device",
        "ic_notification_center",
        "ic_other_advanced_settings",
        "ic_portable_wlan_hotspot_settings",
        "ic_privacy_protection",
        "ic_rear_display",
        "ic_security_center_settings",
        "ic_security_settings_settings",
        "ic_settings_dualsim",
        "ic_settings_satellite",
        "ic_sound_settings",
        "ic_stylus_and_keyboard_settings",
        "ic_sub_screen",
        "ic_system_app_settings",
        "ic_tablet_screen_settings",
        "ic_unlock_set_settings",
        "ic_vip_service_settings",
        "ic_vpn",
        "ic_wallpaper_settings",
        "ic_wifi_settings",
        "wallet_icon",
        "xiaoai",
    )

    fun install(module: XposedModule, classLoader: ClassLoader) {
        if (installed) return
        installed = true
        isPad = SystemSettingsConfig.isTabletDevice()
        moduleApkPath = runCatching { module.moduleApplicationInfo.sourceDir }.getOrNull()
        bindRemotePrefs(module)
        installIconHook()
        installGoogleEntryHook(classLoader)
        XposedBridge.log(
            "MyHyperOS SystemSettingsHook installed (isPad=$isPad, apk=${moduleApkPath != null}, " +
                "enabled=$enabled, icons=$iconBeautify, style=$iconStyle, google=$googleEntry)",
        )
    }

    private fun bindRemotePrefs(module: XposedModule) {
        runCatching {
            val remote = module.getRemotePreferences(SystemSettingsConfig.PREFS_NAME)
            syncFrom(remote)
            remote.registerOnSharedPreferenceChangeListener { prefs, _ -> syncFrom(prefs) }
        }.onFailure {
            XposedBridge.log("MyHyperOS SystemSettings remote prefs unavailable: ${it.message}")
        }
    }

    private fun syncFrom(prefs: SharedPreferences) {
        enabled = prefs.getBoolean(SystemSettingsConfig.KEY_ENABLED, SystemSettingsConfig.DEFAULT_ENABLED)
        iconBeautify = prefs.getBoolean(SystemSettingsConfig.KEY_ICON_BEAUTIFY, SystemSettingsConfig.DEFAULT_ICON_BEAUTIFY)
        iconStyle = SystemSettingsConfig.normalizeIconStyle(
            prefs.getString(SystemSettingsConfig.KEY_ICON_STYLE, SystemSettingsConfig.DEFAULT_ICON_STYLE),
        )
        googleEntry = prefs.getBoolean(SystemSettingsConfig.KEY_GOOGLE_ENTRY, SystemSettingsConfig.DEFAULT_GOOGLE_ENTRY)
    }

    private fun installIconHook() {
        var hooked = 0
        // 1. Public Resources APIs (ImageView.setImageResource, Context.getDrawable, ContextCompat.getDrawable)
        runCatching {
            val getDrawable = Resources::class.java.getMethod(
                "getDrawable",
                Int::class.javaPrimitiveType,
                Resources.Theme::class.java,
            )
            XposedBridge.hookMethod(getDrawable, object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    if (!enabled || !iconBeautify) return
                    val resId = p.args[0] as? Int ?: return
                    if (resId ushr 24 != 0x7f) return
                    val res = p.thisObject as? Resources ?: return
                    val drawable = resolveBeautifiedDrawable(res, resId) ?: return
                    p.result = drawable
                }
            })
            hooked++
        }
        runCatching {
            val getForDensity = Resources::class.java.getMethod(
                "getDrawableForDensity",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Resources.Theme::class.java,
            )
            XposedBridge.hookMethod(getForDensity, object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    if (!enabled || !iconBeautify) return
                    val resId = p.args[0] as? Int ?: return
                    if (resId ushr 24 != 0x7f) return
                    val res = p.thisObject as? Resources ?: return
                    val drawable = resolveBeautifiedDrawable(res, resId) ?: return
                    p.result = drawable
                }
            })
            hooked++
        }

        // 2. MiuiResourcesImpl + ResourcesImpl loadDrawable (XML LayoutInflater / TypedArray / MIUI Theme overlay)
        for (implName in listOf("android.content.res.MiuiResourcesImpl", "android.content.res.ResourcesImpl")) {
            runCatching {
                val implCls = Class.forName(implName)
                val methods = implCls.declaredMethods.filter { m ->
                    m.name == "loadDrawable" &&
                        m.parameterCount >= 3 &&
                        m.parameterTypes[0] == Resources::class.java &&
                        m.parameterTypes[1] == TypedValue::class.java &&
                        m.parameterTypes[2] == Int::class.javaPrimitiveType
                }
                for (method in methods) {
                    method.isAccessible = true
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(p: MethodHookParam) {
                            if (!enabled || !iconBeautify) return
                            val resId = p.args[2] as? Int ?: return
                            if (resId ushr 24 != 0x7f) return
                            val res = p.args[0] as? Resources ?: return
                            val drawable = resolveBeautifiedDrawable(res, resId) ?: return
                            p.result = drawable
                        }
                    })
                    hooked++
                }
            }
        }
        XposedBridge.log("MyHyperOS SystemSettings icon hooks installed: count=$hooked")
    }

    private fun ensureIdMap(res: Resources, sampleId: Int): SparseArray<String>? {
        idToAssetName?.let { return it }
        val pkg = runCatching { res.getResourcePackageName(sampleId) }.getOrNull() ?: return null
        if (pkg != SETTINGS_PKG) return null
        synchronized(mapLock) {
            idToAssetName?.let { return it }
            val map = SparseArray<String>(ICON_RESOURCE_NAMES.size)
            for (name in ICON_RESOURCE_NAMES) {
                val id = res.getIdentifier(name, "drawable", SETTINGS_PKG)
                if (id != 0) {
                    val assetName = if (name == "ic_my_device" && isPad) "ic_my_device_pad" else name
                    map.put(id, assetName)
                }
            }
            idToAssetName = map
            XposedBridge.log("MyHyperOS SystemSettings icon map ready: ${map.size()} icons (isPad=$isPad)")
            return map
        }
    }

    private fun resolveBeautifiedDrawable(res: Resources, resId: Int): BitmapDrawable? {
        val map = ensureIdMap(res, resId) ?: return null
        val assetName = map.get(resId) ?: return null
        val pkg = runCatching { res.getResourcePackageName(resId) }.getOrNull()
        if (pkg != SETTINGS_PKG) return null
        val dir = if (iconStyle == SystemSettingsConfig.STYLE_SKEUOMORPHIC) ASSET_DIR_SKEUO else ASSET_DIR_FLAT
        val bitmap = loadBitmap("$dir$assetName.webp") ?: return null
        return BitmapDrawable(res, bitmap)
    }

    private fun resolveModuleApkPath(): String? {
        moduleApkPath?.let { return it }
        val resolved = runCatching {
            val at = Class.forName("android.app.ActivityThread")
            val app = at.getMethod("currentApplication").invoke(null) as? Application
            app?.packageManager?.getApplicationInfo(BuildConfig.APPLICATION_ID, 0)?.sourceDir
        }.getOrNull()
        if (resolved != null) moduleApkPath = resolved
        return resolved
    }

    private fun openModuleZip(): ZipFile? {
        cachedZip?.let { return it }
        val path = resolveModuleApkPath() ?: return null
        synchronized(zipLock) {
            cachedZip?.let { return it }
            return runCatching { ZipFile(path).also { cachedZip = it } }
                .onFailure { XposedBridge.log("MyHyperOS SystemSettings ZipFile open failed: ${it.message}") }
                .getOrNull()
        }
    }

    private fun decodeBytes(bytes: ByteArray): Bitmap? {
        val opts = BitmapFactory.Options().apply {
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.apply {
            density = ICON_BITMAP_DENSITY
        }
    }

    private fun loadBitmap(assetPath: String): Bitmap? {
        bitmapCache[assetPath]?.let { return it }
        val bytes: ByteArray? =
            // Tier 1: Direct ZipFile read from module APK (reliable under LSPosed InMemoryDexClassLoader).
            runCatching {
                val zip = openModuleZip() ?: return@runCatching null
                val entry = zip.getEntry(assetPath) ?: return@runCatching null
                synchronized(zipLock) { zip.getInputStream(entry).use { it.readBytes() } }
            }.getOrNull()
                // Tier 2: Module AssetManager via createPackageContext (system UID 1000).
                ?: runCatching {
                    val at = Class.forName("android.app.ActivityThread")
                    val app = at.getMethod("currentApplication").invoke(null) as? Application ?: return@runCatching null
                    val modCtx = app.createPackageContext(BuildConfig.APPLICATION_ID, 0)
                    modCtx.assets.open(assetPath.removePrefix("assets/")).use { it.readBytes() }
                }.getOrNull()
                // Tier 3: ClassLoader resource fallback.
                ?: runCatching {
                    SystemSettingsHook::class.java.classLoader?.getResourceAsStream(assetPath)?.use { it.readBytes() }
                }.getOrNull()

        if (bytes == null) {
            XposedBridge.log("MyHyperOS SystemSettings missing icon asset: $assetPath")
            return null
        }
        val decoded = decodeBytes(bytes) ?: return null
        bitmapCache.putIfAbsent(assetPath, decoded)
        return bitmapCache[assetPath] ?: decoded
    }

    private fun installGoogleEntryHook(classLoader: ClassLoader) {
        runCatching {
            val miuiSettings = Class.forName("com.android.settings.MiuiSettings", false, classLoader)
            val updateHeaderList = miuiSettings.declaredMethods.firstOrNull { m ->
                m.name == "updateHeaderList" && m.parameterCount == 1 &&
                    List::class.java.isAssignableFrom(m.parameterTypes[0])
            }?.apply { isAccessible = true } ?: return
            val addGoogleHeaders = miuiSettings.declaredMethods.firstOrNull { m ->
                m.name == "AddGoogleSettingsHeaders" && m.parameterCount == 1 &&
                    List::class.java.isAssignableFrom(m.parameterTypes[0])
            }?.apply { isAccessible = true } ?: return

            var intentField: java.lang.reflect.Field? = null

            XposedBridge.hookMethod(updateHeaderList, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.hasThrowable() || !enabled || !googleEntry) return
                    val list = p.args.getOrNull(0) as? MutableList<*> ?: return
                    val alreadyPresent = list.any { header ->
                        if (header == null) return@any false
                        val field = intentField ?: runCatching {
                            header.javaClass.getField("intent").apply { isAccessible = true }
                        }.getOrNull()?.also { intentField = it } ?: return@any false
                        val intent = runCatching { field.get(header) as? Intent }.getOrNull()
                        val pkg = intent?.component?.packageName ?: intent?.`package`
                        pkg == GMS_PKG
                    }
                    if (!alreadyPresent) {
                        runCatching { addGoogleHeaders.invoke(p.thisObject, list) }
                            .onFailure { XposedBridge.log("MyHyperOS AddGoogleSettingsHeaders failed: ${it.message}") }
                    }
                }
            })
        }.onFailure {
            XposedBridge.log("MyHyperOS SystemSettings Google entry hook unavailable: ${it.message}")
        }
    }
}
