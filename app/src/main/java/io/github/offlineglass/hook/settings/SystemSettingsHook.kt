package io.github.offlineglass.hook.settings

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.LauncherApps
import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Process
import android.util.SparseArray
import android.util.TypedValue
import android.widget.ImageView
import android.widget.Toast
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.offlineglass.BuildConfig
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight, event-driven hooks for HyperOS System Settings (`com.android.settings`):
 *  1. Native VectorDrawable icon beautification (51 crisp vector icons × 2 styles: Qure flat &
 *     Wujie skeuomorphic, resolution-independent on both phones and tablets).
 *  2. Google Settings homepage entry unlocked via `MiuiSettings.updateHeaderList` ->
 *     `AddGoogleSettingsHeaders` (inspired by ReChronoRain/HyperCeiler, deduplicated for global ROMs).
 *  3. LSPosed/Vector manager homepage entry (ported from AritxOnly/HyperModifier's
 *     `SettingsHomeHooks` / `SettingsHomeHeaderPolicy` / `LsposedManagerLauncher`).
 */
internal object SystemSettingsHook {
    private const val SETTINGS_PKG = SystemSettingsConfig.PACKAGE_NAME
    private const val GMS_PKG = "com.google.android.gms"
    private const val DRAWABLE_PREFIX_FLAT = "qs_flat_"
    private const val DRAWABLE_PREFIX_SKEUO = "qs_wujie_"
    private const val LSPOSED_ICON_NAME = "ic_lsposed"
    private const val LSPOSED_HEADER_ID = 0x4d484d0002L
    private const val LSPOSED_PKG = "org.lsposed.manager"
    private const val VECTOR_PKG = "org.matrix.vector.manager"

    @Volatile private var installed = false
    @Volatile private var enabled = SystemSettingsConfig.DEFAULT_ENABLED
    @Volatile private var iconBeautify = SystemSettingsConfig.DEFAULT_ICON_BEAUTIFY
    @Volatile private var iconStyle = SystemSettingsConfig.DEFAULT_ICON_STYLE
    @Volatile private var googleEntry = SystemSettingsConfig.DEFAULT_GOOGLE_ENTRY
    @Volatile private var lsposedEntry = SystemSettingsConfig.DEFAULT_LSPOSED_ENTRY
    @Volatile private var isPad = false
    @Volatile private var frameworkName: String = ""
    @Volatile private var idToIconName: SparseArray<String>? = null
    @Volatile private var settingsResourcesRef: WeakReference<Resources>? = null
    @Volatile private var cachedModRes: Resources? = null

    private val drawableStateCache = ConcurrentHashMap<String, Drawable.ConstantState>()
    private val nonSettingsResources = WeakHashMap<Resources, Boolean>()
    private val mapLock = Any()
    private val modResLock = Any()
    private val inModuleResLoad = ThreadLocal<Boolean>()

    // Exact drawable resource names in `com.android.settings` matching our 50 bundled vector icons
    // (plus `ic_lsposed` used for the injected homepage manager entry).
    // On tablets (`isPad == true`), `ic_my_device` automatically resolves to `ic_my_device_pad`.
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
        frameworkName = runCatching { module.frameworkName }.getOrDefault("")
        bindRemotePrefs(module)
        installIconHook(module)
        installHomepageEntriesHook(classLoader)
        XposedBridge.log(
            "MyHyperOS SystemSettingsHook installed (isPad=$isPad, fw=$frameworkName, " +
                "enabled=$enabled, icons=$iconBeautify, style=$iconStyle, google=$googleEntry, lsposed=$lsposedEntry)",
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
        lsposedEntry = prefs.getBoolean(SystemSettingsConfig.KEY_LSPOSED_ENTRY, SystemSettingsConfig.DEFAULT_LSPOSED_ENTRY)
    }

    private fun installIconHook(module: XposedModule) {
        var hooked = 0
        fun hookResMethod(method: java.lang.reflect.Method) {
            module.hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    if (!enabled || !iconBeautify) return@intercept chain.proceed()
                    val resId = chain.getArg(0) as? Int ?: return@intercept chain.proceed()
                    if (resId ushr 24 != 0x7f || inModuleResLoad.get() == true) return@intercept chain.proceed()
                    val res = chain.thisObject as? Resources ?: return@intercept chain.proceed()
                    resolveBeautifiedDrawable(res, resId) ?: chain.proceed()
                }
        }
        runCatching {
            val getDrawable = Resources::class.java.getMethod(
                "getDrawable",
                Int::class.javaPrimitiveType,
                Resources.Theme::class.java,
            )
            hookResMethod(getDrawable)
            hooked++
        }
        runCatching {
            val getForDensity = Resources::class.java.getMethod(
                "getDrawableForDensity",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Resources.Theme::class.java,
            )
            hookResMethod(getForDensity)
            hooked++
        }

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
                    module.hook(method)
                        .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                        .intercept { chain ->
                            if (!enabled || !iconBeautify) return@intercept chain.proceed()
                            val resId = chain.getArg(2) as? Int ?: return@intercept chain.proceed()
                            if (resId ushr 24 != 0x7f || inModuleResLoad.get() == true) return@intercept chain.proceed()
                            val res = chain.getArg(0) as? Resources ?: return@intercept chain.proceed()
                            resolveBeautifiedDrawable(res, resId) ?: chain.proceed()
                        }
                    hooked++
                }
            }
        }
        XposedBridge.log("MyHyperOS SystemSettings vector icon hooks installed: count=$hooked")
    }

    private fun ensureIdMap(res: Resources, sampleId: Int): SparseArray<String>? {
        idToIconName?.let { return it }
        synchronized(mapLock) {
            idToIconName?.let { return it }
            if (nonSettingsResources[res] == true) return null
            val pkg = runCatching { res.getResourcePackageName(sampleId) }.getOrNull() ?: return null
            if (pkg != SETTINGS_PKG) {
                nonSettingsResources[res] = true
                return null
            }
            val map = SparseArray<String>(ICON_RESOURCE_NAMES.size)
            for (name in ICON_RESOURCE_NAMES) {
                val id = res.getIdentifier(name, "drawable", SETTINGS_PKG)
                if (id != 0) {
                    val targetName = if (name == "ic_my_device" && isPad) "ic_my_device_pad" else name
                    map.put(id, targetName)
                }
            }
            settingsResourcesRef = WeakReference(res)
            idToIconName = map
            nonSettingsResources.clear()
            XposedBridge.log("MyHyperOS SystemSettings vector icon map ready: ${map.size()} icons (isPad=$isPad)")
            return map
        }
    }

    private fun ensureModuleResources(hostContext: Context? = null): Resources? {
        cachedModRes?.let { return it }
        synchronized(modResLock) {
            cachedModRes?.let { return it }
            val ctx = hostContext ?: runCatching {
                val at = Class.forName("android.app.ActivityThread")
                at.getMethod("currentApplication").invoke(null) as? Application
            }.getOrNull() ?: return null
            return runCatching {
                ctx.createPackageContext(BuildConfig.APPLICATION_ID, Context.CONTEXT_IGNORE_SECURITY)
                    .resources.also { cachedModRes = it }
            }.onFailure {
                XposedBridge.log("MyHyperOS SystemSettings module resources unavailable: ${it.message}")
            }.getOrNull()
        }
    }

    private fun loadModuleDrawable(res: Resources, iconName: String, hostContext: Context? = null): Drawable? {
        val prefix = if (iconStyle == SystemSettingsConfig.STYLE_SKEUOMORPHIC) DRAWABLE_PREFIX_SKEUO else DRAWABLE_PREFIX_FLAT
        val drawableName = "$prefix$iconName"
        drawableStateCache[drawableName]?.let { return it.newDrawable(res) }
        val modRes = ensureModuleResources(hostContext) ?: return null
        val prev = inModuleResLoad.get()
        inModuleResLoad.set(true)
        return try {
            val id = modRes.getIdentifier(drawableName, "drawable", BuildConfig.APPLICATION_ID)
            if (id == 0) {
                XposedBridge.log("MyHyperOS SystemSettings missing vector drawable: $drawableName")
                return null
            }
            val loaded = modRes.getDrawable(id, null) ?: return null
            val cs = loaded.constantState
            if (cs != null) {
                drawableStateCache.putIfAbsent(drawableName, cs)
                (drawableStateCache[drawableName] ?: cs).newDrawable(res)
            } else {
                loaded
            }
        } catch (t: Throwable) {
            XposedBridge.log("MyHyperOS SystemSettings load vector failed ($drawableName): ${t.message}")
            null
        } finally {
            inModuleResLoad.set(prev)
        }
    }

    private fun resolveBeautifiedDrawable(res: Resources, resId: Int): Drawable? {
        val map = ensureIdMap(res, resId) ?: return null
        val iconName = map.get(resId) ?: return null
        if (res !== settingsResourcesRef?.get()) {
            val pkg = runCatching { res.getResourcePackageName(resId) }.getOrNull()
            if (pkg != SETTINGS_PKG) return null
            settingsResourcesRef = WeakReference(res)
        }
        return loadModuleDrawable(res, iconName)
    }

    private fun resolveManagerPackage(): String {
        val lower = frameworkName.lowercase(Locale.ROOT)
        return if (lower.contains("vector")) VECTOR_PKG else LSPOSED_PKG
    }

    private fun installHomepageEntriesHook(classLoader: ClassLoader) {
        val miuiSettings = runCatching {
            Class.forName("com.android.settings.MiuiSettings", false, classLoader)
        }.onFailure {
            XposedBridge.log("MyHyperOS SystemSettings MiuiSettings unavailable: ${it.message}")
        }.getOrNull() ?: return

        val headerCls = runCatching {
            Class.forName("com.android.settingslib.miuisettings.preference.PreferenceActivity\$Header", false, classLoader)
        }.getOrNull() ?: return

        val headerIdField = runCatching { headerCls.getField("id") }.getOrNull() ?: return
        val addGoogleHeaders = miuiSettings.declaredMethods.firstOrNull { m ->
            m.name == "AddGoogleSettingsHeaders" && m.parameterCount == 1 &&
                List::class.java.isAssignableFrom(m.parameterTypes[0])
        }?.apply { isAccessible = true }

        // 1. Hook updateHeaderList for Google entry + LSPosed/Vector manager entry.
        runCatching {
            val updateHeaderList = miuiSettings.declaredMethods.firstOrNull { m ->
                m.name == "updateHeaderList" && m.parameterCount == 1 &&
                    List::class.java.isAssignableFrom(m.parameterTypes[0])
            }?.apply { isAccessible = true } ?: return@runCatching

            var intentField: Field? = null
            XposedBridge.hookMethod(updateHeaderList, object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    @Suppress("UNCHECKED_CAST")
                    val list = p.args.getOrNull(0) as? MutableList<Any?> ?: return
                    removeInjectedHeader(list, headerIdField)
                }

                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.hasThrowable() || !enabled) return
                    @Suppress("UNCHECKED_CAST")
                    val list = p.args.getOrNull(0) as? MutableList<Any?> ?: return
                    val context = p.thisObject as? Context ?: return

                    if (googleEntry && addGoogleHeaders != null) {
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

                    if (lsposedEntry) {
                        runCatching { insertLsposedHeader(context, list, headerCls, headerIdField) }
                            .onFailure { XposedBridge.log("MyHyperOS insertLsposedHeader failed: ${it.message}") }
                    }
                }
            })
        }.onFailure {
            XposedBridge.log("MyHyperOS SystemSettings updateHeaderList hook failed: ${it.message}")
        }

        // 2. Hook onHeaderClick to launch LSPosed / Vector manager (ported from HyperModifier).
        runCatching {
            val onHeaderClick = miuiSettings.getDeclaredMethod("onHeaderClick", headerCls, Int::class.javaPrimitiveType)
            onHeaderClick.isAccessible = true
            XposedBridge.hookMethod(onHeaderClick, object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    val header = p.args.getOrNull(0) ?: return
                    val id = runCatching { headerIdField.getLong(header) }.getOrDefault(0L)
                    if (id != LSPOSED_HEADER_ID) return
                    val activity = p.thisObject as? Activity ?: return
                    openFrameworkManager(activity, resolveManagerPackage())
                    p.result = null
                }
            })
        }.onFailure {
            XposedBridge.log("MyHyperOS SystemSettings onHeaderClick hook failed: ${it.message}")
        }

        // 3. Hook HeaderAdapter.setIcon to bind our crisp native VectorDrawable LSPosed icon.
        runCatching {
            val adapterCls = Class.forName("com.android.settings.MiuiSettings\$HeaderAdapter", false, classLoader)
            val holderCls = Class.forName("com.android.settings.MiuiSettings\$HeaderViewHolder", false, classLoader)
            val iconField = holderCls.getDeclaredField("icon").apply { isAccessible = true }
            val setIcon = adapterCls.getDeclaredMethod("setIcon", holderCls, headerCls).apply { isAccessible = true }
            XposedBridge.hookMethod(setIcon, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    val header = p.args.getOrNull(1) ?: return
                    val id = runCatching { headerIdField.getLong(header) }.getOrDefault(0L)
                    if (id != LSPOSED_HEADER_ID) return
                    val iconView = runCatching { iconField.get(p.args.getOrNull(0)) as? ImageView }.getOrNull() ?: return
                    val drawable = loadModuleDrawable(iconView.resources, LSPOSED_ICON_NAME, iconView.context) ?: return
                    iconView.imageTintList = null
                    iconView.clearColorFilter()
                    iconView.setImageDrawable(drawable)
                }
            })
        }.onFailure {
            XposedBridge.log("MyHyperOS SystemSettings setIcon hook failed: ${it.message}")
        }
    }

    private fun removeInjectedHeader(headers: MutableList<Any?>, headerIdField: Field) {
        val it = headers.iterator()
        while (it.hasNext()) {
            val item = it.next() ?: continue
            val id = runCatching { headerIdField.getLong(item) }.getOrDefault(0L)
            if (id == LSPOSED_HEADER_ID) it.remove()
        }
    }

    private fun insertLsposedHeader(
        context: Context,
        headers: MutableList<Any?>,
        headerCls: Class<*>,
        headerIdField: Field,
    ) {
        val managerPkg = resolveManagerPackage()
        val title = if (managerPkg == VECTOR_PKG) "Vector" else "LSPosed"
        val deviceId = context.resources.getIdentifier("my_device", "id", SETTINGS_PKG)
        if (deviceId == 0) return

        val groupField = headerCls.getField("groupId")
        for (i in headers.indices) {
            val item = headers[i] ?: continue
            val id = runCatching { headerIdField.getLong(item) }.getOrDefault(0L)
            if (id != deviceId.toLong()) continue
            val nativeGroup = runCatching { groupField.getInt(item) }.getOrDefault(-1)
            if (nativeGroup < 0) return
            var pos = i + 1
            while (pos < headers.size) {
                val next = headers[pos]
                val nextGroup = if (next != null) runCatching { groupField.getInt(next) }.getOrDefault(-1) else -1
                if (nextGroup != nativeGroup) break
                pos++
            }
            val header = headerCls.getDeclaredConstructor().newInstance()
            headerIdField.setLong(header, LSPOSED_HEADER_ID)
            headerCls.getField("title").set(header, title)
            headerCls.getField("titleRes").setInt(header, 0)
            headerCls.getField("summary").set(header, "")
            headerCls.getField("extras").set(header, Bundle())
            runCatching { headerCls.getField("key").set(header, "myhyperos-entry-lsposed") }
            groupField.setInt(header, nativeGroup)
            val fallbackIcon = context.resources.getIdentifier("ic_settings_24dp", "drawable", SETTINGS_PKG)
            headerCls.getField("iconRes").setInt(
                header,
                if (fallbackIcon != 0) fallbackIcon else android.R.drawable.ic_menu_preferences,
            )
            headerCls.getField("intent").set(header, Intent(Intent.ACTION_MAIN).setPackage(managerPkg))
            headers.add(pos, header)
            return
        }
    }

    private fun openFrameworkManager(context: Context, managerPkg: String) {
        val pm = context.packageManager
        val standalone = runCatching { pm.getLaunchIntentForPackage(managerPkg) }.getOrNull()
        if (standalone != null) {
            val launched = runCatching {
                context.startActivity(standalone.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
            if (launched) return
        }
        // Matches HyperModifier's LsposedManagerLauncher: LSPosed uses a fixed root secret-code bridge.
        if (managerPkg == LSPOSED_PKG) {
            val request = Intent().setClassName(BuildConfig.APPLICATION_ID, ManagerLaunchActivity.CLASS_NAME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val launched = runCatching {
                context.startActivity(request)
                true
            }.onFailure {
                XposedBridge.log("MyHyperOS ManagerLaunchActivity failed: ${it.message}")
            }.getOrDefault(false)
            if (launched) return
            Toast.makeText(context, "无法进入管理器启动页，请确认本模块已安装。", Toast.LENGTH_SHORT).show()
            return
        }
        // Vector: launch official shortcut exposed by com.android.shell (matches HyperModifier).
        runCatching {
            val launcher = context.getSystemService(LauncherApps::class.java) ?: return@runCatching false
            val query = LauncherApps.ShortcutQuery()
                .setPackage("com.android.shell")
                .setQueryFlags(
                    LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED_BY_ANY_LAUNCHER or
                        LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC,
                )
            val token = "vector"
            val shortcuts = launcher.getShortcuts(query, Process.myUserHandle()) ?: return@runCatching false
            for (shortcut in shortcuts) {
                if (!shortcut.isEnabled) continue
                val idMatch = shortcut.id.lowercase(Locale.ROOT).contains(token)
                val labelMatch = shortcut.shortLabel?.toString()?.equals(token, ignoreCase = true) == true
                val categoryMatch = shortcut.intents?.any { it.hasCategory("$managerPkg.LAUNCH_MANAGER") } == true
                if (idMatch || labelMatch || categoryMatch) {
                    launcher.startShortcut(shortcut, null, null)
                    return@runCatching true
                }
            }
            false
        }.onSuccess { opened ->
            if (opened) return
        }.onFailure {
            XposedBridge.log("MyHyperOS openFrameworkManager shortcut failed: ${it.message}")
        }
        Toast.makeText(context, "无法打开管理器，请使用框架自身的启动入口。", Toast.LENGTH_SHORT).show()
    }
}
