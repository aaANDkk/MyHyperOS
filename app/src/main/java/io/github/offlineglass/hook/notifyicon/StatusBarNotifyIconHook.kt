package io.github.offlineglass.hook.notifyicon

import android.app.Application
import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import io.github.libxposed.api.XposedInterface
import io.github.offlineglass.config.ConfigContract
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections

/**
 * High-performance, strictly status-bar-only port of MIUINativeNotifyIcon for HyperOS 4 (SDK 35+).
 *
 * Intentionally NEVER hooks NotificationUtil.shouldSubstituteSmallIcon,
 * NotificationIconStyleProviderImpl, NotificationContentInflaterInjector,
 * NotificationViewWrapper, or NotificationHeaderViewWrapper — leaving the
 * Notification Center 100% native and bug-free.
 *
 * Because SystemUI skips native dark/light tinting when shouldSubstituteSmallIcon is left intact,
 * this hook directly drives zero-allocation SRC_IN tinting in lockstep with StatusBarIconView and
 * MiuiClock dark-mode callbacks.
 */
internal object StatusBarNotifyIconHook {
    private const val TAG = "MyHyperOS-NotifyIcon"
    private const val SYSTEM_UI = "com.android.systemui"
    private const val XMSF_PACKAGE = "com.xiaomi.xmsf"

    private const val STATE_TAG_KEY = 0x5B4D4E49 // "MNIK" monochrome(1) / colored(2)
    private const val TINT_TAG_KEY = 0x5B4D4E54 // "MNIT" per-view opaque tint color
    private const val LIMIT_TAG_KEY = 0x5B4D4E4C // "MNIL" original max-icon limit tag
    private const val MEDIA_STYLE_TAG_KEY = 0x5B4D4E4D // "MNIM" saved media badge style tag

    private const val STATE_MONOCHROME = 1
    private const val STATE_COLORED = 2

    // Pre-allocated singletons for 99.9% of status bar tint transitions (zero GC pressure)
    private val BLACK_FILTER = PorterDuffColorFilter(Color.BLACK, PorterDuff.Mode.SRC_IN)
    private val WHITE_FILTER = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var installed = false
    @Volatile private var connected = false
    @Volatile private var prefs = NotifyIconPrefs()
    @Volatile private var isDarkIconMode = false
    @Volatile private var lastBarTintColor = Color.WHITE
    @Volatile private var hostApp: Application? = null
    @Volatile private var iconContainerRef: WeakReference<ViewGroup>? = null
    @Volatile private var iconManagerRef: WeakReference<Any>? = null

    private var remotePrefs: SharedPreferences? = null
    private val hookedPluginClasses = Collections.synchronizedSet(mutableSetOf<Class<*>>())
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { sp, _ ->
        applyPrefs(NotifyIconSettingsStore.readFrom(sp), reloadRules = false)
    }

    // Cached SystemUI & framework reflection handles (resolved once; zero hot-path lookups)
    private var entryClass: Class<*>? = null
    private var entrySbnField: Field? = null
    private var entryIconsField: Field? = null
    @Volatile private var iconsSmallDescField: Field? = null
    @Volatile private var sbiIconField: Field? = null
    @Volatile private var sbiPreloadedIconField: Field? = null
    private var iconManagerUpdateIcons: Method? = null
    private var iconManagerNotifCollectionField: Field? = null
    @Volatile private var notifCollectionGetAllMethod: Method? = null
    private var containerSetMaxIconsMethod: Method? = null
    private var rowCtrlViewField: Field? = null
    private var rowGetEntryMethod: Method? = null
    private var rowGetParentMethod: Method? = null
    private var statusBarIconClass: Class<*>? = null
    private var iconSameAsMethod: Method? = null
    private var sbnOpPkgMethod: Method? = null
    private var darkGetTintMethod: Method? = null
    private var darkIsInAreasMethod: Method? = null
    @Volatile private var cachedSummaryIconId: Int = -1
    @Volatile private var cachedSummaryIcon: Icon? = null

    private class ResolvedStatusIcon(
        val icon: Icon?,
        val isColored: Boolean,
        val replaced: Boolean,
    )

    fun install(loader: ClassLoader) {
        if (installed) return
        installed = true
        runCatching {
            entryClass = findClass(loader, "$SYSTEM_UI.statusbar.notification.collection.NotificationEntry")
            entrySbnField = entryClass?.let { findField(it, "mSbn") }
            entryIconsField = entryClass?.let { findField(it, "mIcons") }
            statusBarIconClass = findClass(loader, "$SYSTEM_UI.statusbar.StatusBarIconView")
            iconSameAsMethod = runCatching { Icon::class.java.getMethod("sameAs", Icon::class.java) }.getOrNull()
            sbnOpPkgMethod = runCatching {
                StatusBarNotification::class.java.getMethod("getOpPkg")
            }.getOrNull()
            val sbiClass = findClass(loader, "com.android.internal.statusbar.StatusBarIcon")
            sbiIconField = sbiClass?.let { findField(it, "icon") }
            sbiPreloadedIconField = sbiClass?.let { findField(it, "preloadedIcon") }
            val dispatcherCls = findClass(loader, "$SYSTEM_UI.plugins.DarkIconDispatcher")
            darkGetTintMethod = dispatcherCls?.declaredMethods?.firstOrNull {
                it.name == "getTint" && it.parameterCount == 3
            }?.apply { isAccessible = true }
            darkIsInAreasMethod = dispatcherCls?.declaredMethods?.firstOrNull {
                it.name == "isInAreas" && it.parameterCount == 2
            }?.apply { isAccessible = true }
        }
        runCatching { bindRemotePrefs() }
        runCatching { installStatusBarIconBindings(loader) }
            .onFailure { Log.w(TAG, "status bar icon bindings failed", it) }
        runCatching { installStatusBarIconCount(loader) }
            .onFailure { Log.w(TAG, "status bar icon count failed", it) }
        runCatching { installGroupStatusBarRefresh(loader) }
            .onFailure { Log.w(TAG, "group status bar refresh failed", it) }
        runCatching { installMediaBadgeBindings(loader) }
            .onFailure { Log.w(TAG, "media badge bindings failed", it) }
    }

    fun connect(app: Application) {
        if (connected) return
        connected = true
        hostApp = app
        runCatching { bindRemotePrefs() }
        runCatching { readInitialDarkMode(app.classLoader) }
        runCatching {
            app.registerReceiver(
                object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) {
                        if (intent.action != NotifyIconConfig.ACTION_REFRESH_ICONS) return
                        val reloadRules = intent.getBooleanExtra(NotifyIconConfig.EXTRA_RELOAD_RULES, false)
                        val sp = remotePrefs
                        val next = if (sp != null) NotifyIconSettingsStore.readFrom(sp) else prefs
                        applyPrefs(next, reloadRules = reloadRules)
                    }
                },
                IntentFilter(NotifyIconConfig.ACTION_REFRESH_ICONS),
                ConfigContract.CONFIG_SYNC_PERMISSION,
                mainHandler,
                Context.RECEIVER_EXPORTED,
            )
        }.onFailure { Log.w(TAG, "refresh receiver failed", it) }
        Thread({
            val loaded = AnipRuleRepository.loadFromRemoteInHost(app)
            if (loaded > 0) {
                Log.i(TAG, "Loaded $loaded ANIP icon rules in SystemUI")
            }
            mainHandler.post { refreshAll() }
        }, "MyHyperOS-AnipHostLoad").start()
    }

    private fun readInitialDarkMode(loader: ClassLoader) {
        val depCls = findClass(loader, "$SYSTEM_UI.Dependency") ?: return
        val dispCls = findClass(loader, "$SYSTEM_UI.plugins.DarkIconDispatcher") ?: return
        val dep = findField(depCls, "sDependency")?.get(null) ?: return
        val getInner = findMethod(dep.javaClass, "getDependencyInner", 1) ?: return
        val disp = runCatching { getInner.invoke(dep, dispCls) }.getOrNull() ?: return
        val intensity = findField(disp.javaClass, "mDarkIntensity")?.get(disp) as? Float ?: return
        isDarkIconMode = intensity >= 0.5f
        lastBarTintColor = if (isDarkIconMode) Color.BLACK else Color.WHITE
    }

    private fun bindRemotePrefs() {
        if (remotePrefs != null) return
        val sp = runCatching {
            XposedBridge.framework().getRemotePreferences(NotifyIconConfig.PREFS_NAME)
        }.getOrNull() ?: return
        remotePrefs = sp
        prefs = NotifyIconSettingsStore.readFrom(sp)
        sp.registerOnSharedPreferenceChangeListener(prefListener)
    }

    private fun applyPrefs(next: NotifyIconPrefs, reloadRules: Boolean) {
        prefs = next
        ContrastBitmapHelper.clearResourceCache()
        if (reloadRules) {
            val app = hostApp
            if (app != null) {
                Thread({
                    AnipRuleRepository.loadFromRemoteInHost(app)
                    mainHandler.post { refreshAll() }
                }, "MyHyperOS-AnipReload").start()
                return
            }
        }
        mainHandler.post { refreshAll() }
    }

    private fun refreshAll() {
        refreshStatusBarIconCount()
        refreshStatusBarIcons()
        refreshMediaBadges()
    }

    // =========================================================================
    // 1. Status bar icon optimization + ANIP rules + placeholder + tint/alpha
    // =========================================================================

    private fun installStatusBarIconBindings(loader: ClassLoader) {
        val iconManagerCls = findClass(loader, "$SYSTEM_UI.statusbar.notification.icon.IconManager") ?: return
        val importantMethod = findMethod(iconManagerCls, "isImportantConversation", 1)
        val toStatusBarIcon = iconManagerCls.declaredMethods.firstOrNull {
            it.name == "toStatusBarIcon" && it.parameterCount == 3 &&
                it.parameterTypes[0] == Icon::class.java && it.parameterTypes[2].isEnum
        }?.apply { isAccessible = true }
        val smallIconEnum = toStatusBarIcon?.parameterTypes?.get(2)?.enumConstants
            ?.firstOrNull { (it as Enum<*>).name == "NotifSmallIcon" }
        iconManagerUpdateIcons = iconManagerCls.declaredMethods.firstOrNull {
            it.name == "updateIconsSafe" && it.parameterCount == 1
        }?.apply { isAccessible = true }
            ?: iconManagerCls.declaredMethods.firstOrNull {
                it.name == "updateIcons" && it.parameterCount == 1
            }?.apply { isAccessible = true }
        iconManagerNotifCollectionField = findField(iconManagerCls, "notifCollection")

        // Hook IconManager.getIconDescriptor(entry, useAppIcon) -> return smallIcon descriptor ONLY for status bar
        if (importantMethod != null && toStatusBarIcon != null && smallIconEnum != null) {
            val getDescriptor = iconManagerCls.declaredMethods.firstOrNull {
                it.name == "getIconDescriptor" && it.parameterCount == 2 &&
                    it.parameterTypes[1] == Boolean::class.javaPrimitiveType
            }?.apply { isAccessible = true }
            if (getDescriptor != null) {
                XposedBridge.framework().hook(getDescriptor)
                    .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                    .intercept { chain ->
                        if (!prefs.enabled) return@intercept chain.proceed()
                        val entry = chain.getArg(0) ?: return@intercept chain.proceed()
                        val mgr = chain.thisObject ?: return@intercept chain.proceed()
                        if (runCatching { importantMethod.invoke(mgr, entry) == true }.getOrDefault(false)) {
                            return@intercept chain.proceed()
                        }
                        val sbn = getEntrySbn(entry) ?: return@intercept chain.proceed()
                        val icons = entryIconsField?.get(entry) ?: return@intercept chain.proceed()
                        val smallField = iconsSmallDescField ?: findField(icons.javaClass, "mSmallIconDescriptor")
                            ?.also { iconsSmallDescField = it }
                            ?: return@intercept chain.proceed()
                        val cached = smallField.get(icons)
                        if (cached != null) return@intercept cached
                        val smallIcon = sbn.notification?.smallIcon ?: return@intercept chain.proceed()
                        val created = runCatching {
                            toStatusBarIcon.invoke(mgr, smallIcon, entry, smallIconEnum)
                        }.getOrNull() ?: return@intercept chain.proceed()
                        runCatching { smallField.set(icons, created) }
                        created
                    }
            }
        }

        // Hook IconManager.setIcon(entry, statusBarIcon, statusBarIconView)
        val iconViewCls = statusBarIconClass
        val containerCls = findClass(loader, "$SYSTEM_UI.statusbar.phone.NotificationIconContainer")
        iconManagerCls.declaredMethods.filter { it.name == "setIcon" && it.parameterCount == 3 }.forEach { method ->
            val types = method.parameterTypes
            val entryIdx = types.indexOfFirst { entryClass?.isAssignableFrom(it) == true }
            val descIdx = types.indexOfFirst { it.name == "com.android.internal.statusbar.StatusBarIcon" }
            val viewIdx = types.indexOfFirst { iconViewCls?.isAssignableFrom(it) == true }
            if (entryIdx < 0 || descIdx < 0 || viewIdx < 0) return@forEach
            method.isAccessible = true
            XposedBridge.framework().hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    val current = prefs
                    val view = chain.getArg(viewIdx) as? ImageView
                    if (!current.enabled || view == null) {
                        if (view != null && view.getTag(STATE_TAG_KEY) != null) {
                            resetViewState(view)
                        }
                        return@intercept chain.proceed()
                    }
                    val entry = chain.getArg(entryIdx)
                    val mgr = chain.thisObject
                    if (mgr != null) iconManagerRef = WeakReference(mgr)
                    val parent = view.parent
                    if (parent is ViewGroup && containerCls?.isInstance(parent) == true) {
                        iconContainerRef = WeakReference(parent)
                    }
                    val isImportant = if (entry != null && mgr != null && importantMethod != null) {
                        runCatching { importantMethod.invoke(mgr, entry) == true }.getOrDefault(false)
                    } else false
                    if (isImportant) {
                        if (view.getTag(STATE_TAG_KEY) != null) resetViewState(view)
                        return@intercept chain.proceed()
                    }
                    val sbn = entry?.let(::getEntrySbn)
                    val descriptor = chain.getArg(descIdx)
                    if (sbn != null && descriptor != null) {
                        runCatching {
                            val original = sbn.notification?.smallIcon
                            if (original != null) {
                                val resolved = resolveStatusBarIcon(view.context, sbn, original, current)
                                val iconField = sbiIconField ?: findField(descriptor.javaClass, "icon")
                                    ?.also { sbiIconField = it }
                                if (iconField != null) {
                                    iconField.set(descriptor, if (resolved.replaced && resolved.icon != null) resolved.icon else original)
                                }
                                (sbiPreloadedIconField ?: findField(descriptor.javaClass, "preloadedIcon")
                                    ?.also { sbiPreloadedIconField = it })?.set(descriptor, null)
                                view.setTag(
                                    STATE_TAG_KEY,
                                    if (resolved.isColored) STATE_COLORED else STATE_MONOCHROME,
                                )
                            }
                        }
                    }
                    val res = chain.proceed()
                    applyPreparedStatusBarTint(view)
                    res
                }
        }

        // Hook StatusBarIconView tint / dark-mode updates (zero-allocation intercept)
        if (iconViewCls != null) {
            findAllMethods(iconViewCls, "updateIconColor") { it.parameterCount == 0 }.forEach { m ->
                XposedBridge.framework().hook(m)
                    .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                    .intercept { chain ->
                        val res = chain.proceed()
                        if (prefs.enabled) (chain.thisObject as? ImageView)?.let { applyPreparedStatusBarTint(it) }
                        res
                    }
            }
            findAllMethods(iconViewCls, "setStaticDrawableColor") {
                it.parameterCount == 1 && it.parameterTypes[0] == Int::class.javaPrimitiveType
            }.forEach { m ->
                XposedBridge.framework().hook(m)
                    .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                    .intercept { chain ->
                        val res = chain.proceed()
                        if (prefs.enabled) {
                            val view = chain.thisObject as? ImageView
                            val color = chain.getArg(0) as? Int ?: 0
                            if (view != null) {
                                if (color != 0) {
                                    val opaque = color or 0xFF000000.toInt()
                                    val dark = isDarkColor(opaque)
                                    isDarkIconMode = dark
                                    lastBarTintColor = opaque
                                    view.setTag(TINT_TAG_KEY, opaque)
                                    applyPreparedStatusBarTint(view, opaque)
                                } else {
                                    applyPreparedStatusBarTint(view)
                                }
                            }
                        }
                        res
                    }
            }
            findAllMethods(iconViewCls, "onDarkChanged") { it.parameterCount >= 3 }
                .plus(findAllMethods(iconViewCls, "updateLightDarkTint") { it.parameterCount >= 3 })
                .forEach { m ->
                    val paramCount = m.parameterCount
                    XposedBridge.framework().hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                        .intercept { chain ->
                            val res = chain.proceed()
                            if (prefs.enabled) {
                                val view = chain.thisObject as? ImageView
                                if (view != null) {
                                    val resolvedTint = resolveDarkCallbackTint(view, chain, paramCount)
                                    if (resolvedTint != 0) {
                                        view.setTag(TINT_TAG_KEY, resolvedTint)
                                        applyPreparedStatusBarTint(view, resolvedTint)
                                    } else {
                                        applyPreparedStatusBarTint(view)
                                    }
                                }
                            }
                            res
                        }
                }
        }

        // Track MiuiClock.onDarkChanged in lockstep: HyperOS always delivers dark/light state to the clock
        // sitting directly next to the notification icons, even if StatusBarIconView skips tinting.
        val clockCls = findClass(loader, "$SYSTEM_UI.statusbar.views.MiuiClock")
        if (clockCls != null) {
            findAllMethods(clockCls, "onDarkChanged") { it.parameterCount >= 3 }.forEach { m ->
                val paramCount = m.parameterCount
                XposedBridge.framework().hook(m)
                    .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                    .intercept { chain ->
                        val res = chain.proceed()
                        if (!prefs.enabled) return@intercept res
                        val view = chain.thisObject as? View ?: return@intercept res
                        val prevTint = lastBarTintColor
                        val prevDark = isDarkIconMode
                        val resolvedTint = resolveDarkCallbackTint(view, chain, paramCount)
                        if (resolvedTint != 0 && (resolvedTint != prevTint || isDarkIconMode != prevDark)) {
                            val container = iconContainerRef?.get()
                            if (container != null) {
                                val count = container.childCount
                                for (i in 0 until count) {
                                    val child = container.getChildAt(i) as? ImageView ?: continue
                                    if (child.getTag(STATE_TAG_KEY) != null) {
                                        child.setTag(TINT_TAG_KEY, resolvedTint)
                                        applyPreparedStatusBarTint(child, resolvedTint)
                                    }
                                }
                            }
                        }
                        res
                    }
            }
        }
    }

    private fun resetViewState(view: ImageView) {
        view.setTag(STATE_TAG_KEY, null)
        view.setTag(TINT_TAG_KEY, null)
        view.colorFilter = null
        view.imageAlpha = 255
    }

    /**
     * Resolves the opaque tint color from either 3-arg (areas, darkIntensity, tint) or
     * HyperOS 6-arg (areas, darkIntensity, tint, lightColor, darkColor, useTint) dark callbacks.
     */
    private fun resolveDarkCallbackTint(view: View, chain: XposedInterface.Chain, argCount: Int): Int {
        val areas = chain.getArg(0)
        val intensity = chain.getArg(1) as? Float ?: return 0
        val tintArg = chain.getArg(2) as? Int ?: 0
        if (intensity <= 0.01f) {
            isDarkIconMode = false
        } else if (intensity >= 0.99f) {
            isDarkIconMode = true
        }
        val rawColor: Int = if (argCount >= 6 && chain.getArg(5) is Boolean) {
            val lightColor = chain.getArg(3) as? Int ?: Color.WHITE
            val darkColor = chain.getArg(4) as? Int ?: Color.BLACK
            val useTint = chain.getArg(5) as Boolean
            if (useTint) {
                computeTintFromDispatcher(areas, view, tintArg, intensity)
            } else {
                val inArea = isViewInAreas(areas, view)
                when {
                    !inArea -> lightColor
                    intensity >= 0.99f -> darkColor
                    intensity <= 0.01f -> lightColor
                    else -> lerpOpaqueColor(lightColor, darkColor, intensity)
                }
            }
        } else {
            computeTintFromDispatcher(areas, view, tintArg, intensity)
        }
        val opaque = if (rawColor != 0) {
            rawColor or 0xFF000000.toInt()
        } else {
            if (isDarkIconMode) Color.BLACK else Color.WHITE
        }
        lastBarTintColor = opaque
        isDarkIconMode = isDarkColor(opaque)
        return opaque
    }

    private fun computeTintFromDispatcher(areas: Any?, view: View, tintArg: Int, intensity: Float): Int {
        val m = darkGetTintMethod
        if (m != null && areas != null) {
            val fromDisp = runCatching { m.invoke(null, areas, view, tintArg) as? Int }.getOrNull()
            if (fromDisp != null && fromDisp != 0) return fromDisp
        }
        return when {
            intensity >= 0.99f -> Color.BLACK
            intensity <= 0.01f -> Color.WHITE
            tintArg != 0 -> tintArg
            else -> lerpOpaqueColor(Color.WHITE, Color.BLACK, intensity)
        }
    }

    private fun isViewInAreas(areas: Any?, view: View): Boolean {
        val m = darkIsInAreasMethod ?: return true
        if (areas == null) return true
        return runCatching { m.invoke(null, areas, view) as? Boolean }.getOrNull() ?: true
    }

    private fun lerpOpaqueColor(startColor: Int, endColor: Int, fraction: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        val sr = (startColor shr 16) and 0xFF
        val sg = (startColor shr 8) and 0xFF
        val sb = startColor and 0xFF
        val er = (endColor shr 16) and 0xFF
        val eg = (endColor shr 8) and 0xFF
        val eb = endColor and 0xFF
        val r = (sr + (er - sr) * t).toInt().coerceIn(0, 255)
        val g = (sg + (eg - sg) * t).toInt().coerceIn(0, 255)
        val b = (sb + (eb - sb) * t).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun isDarkColor(color: Int): Boolean {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return ((r * 77 + g * 150 + b * 29) shr 8) < 128
    }

    private fun applyPreparedStatusBarTint(view: ImageView, explicitTint: Int = 0) {
        val state = view.getTag(STATE_TAG_KEY) as? Int ?: return
        if (state == STATE_COLORED) {
            if (view.imageTintList != null) view.imageTintList = null
            if (view.colorFilter != null) view.colorFilter = null
            if (view.imageAlpha != 255) view.imageAlpha = 255
            return
        }
        // Monochrome status bar icon: explicitly apply SRC_IN color filter so it stays crisp
        // black on light status bars and crisp white on dark bars without touching Notification Center.
        val tintColor = when {
            explicitTint != 0 -> explicitTint
            else -> (view.getTag(TINT_TAG_KEY) as? Int)?.takeIf { it != 0 }
                ?: lastBarTintColor.takeIf { it != 0 }
                ?: if (isDarkIconMode) Color.BLACK else Color.WHITE
        } or 0xFF000000.toInt()
        val filter = when (tintColor) {
            Color.BLACK -> BLACK_FILTER
            Color.WHITE -> WHITE_FILTER
            else -> PorterDuffColorFilter(tintColor, PorterDuff.Mode.SRC_IN)
        }
        if (view.imageTintList != null) view.imageTintList = null
        if (view.colorFilter !== filter) view.colorFilter = filter
        val dark = isDarkColor(tintColor)
        val alphaPct = if (dark) prefs.darkIconAlpha else prefs.lightIconAlpha
        val targetAlpha = (alphaPct.coerceIn(0, 100) * 255 + 50) / 100
        if (view.imageAlpha != targetAlpha) view.imageAlpha = targetAlpha
    }

    private fun resolveStatusBarIcon(
        context: Context,
        sbn: StatusBarNotification,
        original: Icon,
        current: NotifyIconPrefs,
    ): ResolvedStatusIcon {
        // 1. Group summary icon check
        val groupResult = selectGroupSummaryIcon(context, sbn, current)
        if (groupResult != null) return groupResult

        val pkgName = resolveRealPackageName(sbn)
        val rule = if (current.iconRuleFix) AnipRuleRepository.getEntry(pkgName) else null
        val ruleKey = rule?.packageName ?: pkgName
        val ruleEnabled = rule != null &&
            current.isPackageRuleEnabled(pkgName) &&
            current.isPackageRuleEnabled(ruleKey)
        val forceOverlay = ruleEnabled && current.isPackageOverlay(ruleKey, rule!!.defaultOverlay)

        // 2. Ultra-fast path: ANIP force-overlay skips loadDrawable + grayscale scanning entirely!
        if (forceOverlay) {
            val cachedIcon = AnipRuleRepository.getStatusBarIcon(rule!!, context, hostApp)
            if (cachedIcon != null) {
                return ResolvedStatusIcon(icon = cachedIcon, isColored = false, replaced = true)
            }
        }

        // 3. Fast path for resource-backed smallIcons: check cached grayscale before loading Drawable
        var loadedDrawable: Drawable? = null
        val cachedGray = ContrastBitmapHelper.getCachedResourceGrayscale(original, current.useSystemInversion)
        val isGrayscale: Boolean = if (cachedGray != null) {
            cachedGray
        } else {
            loadedDrawable = loadIconDrawableSafely(context, original, pkgName)
                ?: return ResolvedStatusIcon(icon = null, isColored = false, replaced = false)
            ContrastBitmapHelper.isGrayscaleIcon(context, loadedDrawable, current.useSystemInversion).also {
                ContrastBitmapHelper.putCachedResourceGrayscale(original, current.useSystemInversion, it)
            }
        }

        // 4. Native monochrome icon (and not force-overlaid): keep original Icon directly (zero alloc!)
        if (isGrayscale) {
            return ResolvedStatusIcon(icon = original, isColored = false, replaced = false)
        }

        // 5. Colored icon -> try ANIP rule first
        if (rule != null) {
            if (ruleEnabled) {
                val cachedIcon = AnipRuleRepository.getStatusBarIcon(rule, context, hostApp)
                if (cachedIcon != null) {
                    return ResolvedStatusIcon(icon = cachedIcon, isColored = false, replaced = true)
                }
            }
            // Rule exists but user disabled it (or bitmap missing) -> keep original colored shape
            val drawable = loadedDrawable ?: loadIconDrawableSafely(context, original, pkgName)
            return if (drawable != null) {
                val bmp = ContrastBitmapHelper.toStatusBarBitmap(context, drawable, hostApp)
                ResolvedStatusIcon(icon = Icon.createWithBitmap(bmp), isColored = true, replaced = true)
            } else {
                ResolvedStatusIcon(icon = original, isColored = true, replaced = false)
            }
        }

        // 6. Colored icon NOT in ANIP -> optional monochrome placeholder
        if (current.usePlaceholder) {
            val placeholder = ContrastBitmapHelper.getPlaceholderIcon(context, hostApp)
            return ResolvedStatusIcon(icon = placeholder, isColored = false, replaced = true)
        }

        // 7. Unadapted colored icon without placeholder -> preserve original color at status bar size
        val drawable = loadedDrawable ?: loadIconDrawableSafely(context, original, pkgName)
        return if (drawable != null) {
            val bmp = ContrastBitmapHelper.toStatusBarBitmap(context, drawable, hostApp)
            ResolvedStatusIcon(icon = Icon.createWithBitmap(bmp), isColored = true, replaced = true)
        } else {
            ResolvedStatusIcon(icon = original, isColored = true, replaced = false)
        }
    }

    private fun selectGroupSummaryIcon(
        context: Context,
        sbn: StatusBarNotification,
        current: NotifyIconPrefs,
    ): ResolvedStatusIcon? {
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0) return null
        val children = currentNotifications()?.filter {
            it.key != sbn.key && it.groupKey == sbn.groupKey && it.user == sbn.user &&
                it.packageName == sbn.packageName &&
                it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0
        } ?: return null
        if (current.groupSummaryIcon) {
            val iconId = cachedSummaryIconId.takeIf { it >= 0 }
                ?: context.resources.getIdentifier("ic_notification_summary_auto", "drawable", "android")
                    .also { cachedSummaryIconId = it }
            if (iconId != 0) {
                val iter = children.mapNotNull { it.notification.smallIcon }.iterator()
                if (!iter.hasNext()) return null
                val first = iter.next()
                if (!iter.hasNext()) return null
                val sameAs = iconSameAsMethod ?: return null
                val differs = iter.asSequence().any {
                    runCatching { sameAs.invoke(first, it) == false }.getOrDefault(false)
                }
                if (differs) {
                    val summaryIcon = cachedSummaryIcon ?: runCatching {
                        context.getDrawable(iconId)?.let { d ->
                            Icon.createWithBitmap(ContrastBitmapHelper.toStatusBarBitmap(context, d, hostApp))
                        }
                    }.getOrNull()?.also { cachedSummaryIcon = it } ?: return null
                    return ResolvedStatusIcon(icon = summaryIcon, isColored = false, replaced = true)
                }
            }
        }
        val latest = children.maxByOrNull { it.postTime } ?: return null
        val childIcon = latest.notification.smallIcon ?: return null
        val resolved = resolveStatusBarIcon(context, latest, childIcon, current)
        return ResolvedStatusIcon(
            icon = resolved.icon ?: childIcon,
            isColored = resolved.isColored,
            replaced = true,
        )
    }

    private fun resolveRealPackageName(sbn: StatusBarNotification): String {
        val extras = sbn.notification?.extras
        extras?.getString("app_package")?.takeIf { it.isNotBlank() }?.let { return it }
        val opPkg = runCatching { sbnOpPkgMethod?.invoke(sbn) as? String }.getOrNull()
        if (opPkg == XMSF_PACKAGE || sbn.packageName == XMSF_PACKAGE) {
            extras?.getString("xmsf_target_package")?.takeIf { it.isNotBlank() }?.let { return it }
            extras?.getString("target_package")?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return sbn.packageName
    }

    private fun loadIconDrawableSafely(context: Context, icon: Icon, pkgName: String): Drawable? =
        runCatching { icon.loadDrawable(context) }.getOrNull()
            ?: runCatching {
                icon.loadDrawable(context.createPackageContext(pkgName, Context.CONTEXT_IGNORE_SECURITY))
            }.getOrNull()

    // =========================================================================
    // 2. Status bar max icon count unlock (zero-alloc intercept)
    // =========================================================================

    private fun installStatusBarIconCount(loader: ClassLoader) {
        val containerCls = findClass(loader, "$SYSTEM_UI.statusbar.phone.NotificationIconContainer") ?: return
        val setMax = containerCls.declaredMethods.firstOrNull {
            it.name == "setMaxIconsAmount" && it.parameterCount == 1 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType
        }?.apply { isAccessible = true } ?: return
        containerSetMaxIconsMethod = setMax
        XposedBridge.framework().hook(setMax)
            .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
            .intercept { chain ->
                val container = chain.thisObject as? ViewGroup ?: return@intercept chain.proceed()
                val amount = chain.getArg(0) as? Int ?: return@intercept chain.proceed()
                iconContainerRef = WeakReference(container)
                container.setTag(LIMIT_TAG_KEY, amount)
                val current = prefs
                if (current.enabled && current.unlockIconCount && amount > 0) {
                    return@intercept chain.proceed(arrayOf(current.maxIconCount.coerceIn(0, 20)))
                }
                chain.proceed()
            }
    }

    private fun refreshStatusBarIconCount() {
        val container = iconContainerRef?.get() ?: return
        val originalLimit = container.getTag(LIMIT_TAG_KEY) as? Int ?: return
        val setMax = containerSetMaxIconsMethod ?: return
        runCatching { setMax.invoke(container, originalLimit) }
    }

    // =========================================================================
    // 3. Group summary refresh (ONLY status bar IconManager, zero panel touch)
    // =========================================================================

    private fun installGroupStatusBarRefresh(loader: ClassLoader) {
        val movingChild = ThreadLocal<Boolean>()
        val rowCtrlCls = findClass(loader, "$SYSTEM_UI.statusbar.notification.row.ExpandableNotificationRowController")
        val rowCls = findClass(loader, "$SYSTEM_UI.statusbar.notification.row.ExpandableNotificationRow")
        rowCtrlViewField = rowCtrlCls?.let { findField(it, "mView") }
        rowGetEntryMethod = rowCls?.let { findMethod(it, "getEntry", 0) }
        rowGetParentMethod = rowCls?.let { findMethod(it, "getNotificationParent", 0) }
        rowCtrlCls?.declaredMethods?.firstOrNull {
            it.name == "moveChildTo" && it.parameterCount == 2
        }?.let { m ->
            m.isAccessible = true
            XposedBridge.framework().hook(m)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    movingChild.set(true)
                    try {
                        val res = chain.proceed()
                        if (prefs.enabled) {
                            val row = chain.thisObject?.let { rowCtrlViewField?.get(it) }
                            if (row != null) refreshGroupSummaryInStatusBar(row)
                        }
                        res
                    } finally {
                        movingChild.remove()
                    }
                }
        }
        rowCls?.declaredMethods?.firstOrNull {
            it.name == "onAttachedChildrenCountChanged" && it.parameterCount == 0
        }?.let { m ->
            m.isAccessible = true
            XposedBridge.framework().hook(m)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    val res = chain.proceed()
                    if (prefs.enabled && movingChild.get() != true) {
                        val self = chain.thisObject
                        val parent = self?.let { runCatching { rowGetParentMethod?.invoke(it) }.getOrNull() } ?: self
                        if (parent != null) refreshGroupSummaryInStatusBar(parent)
                    }
                    res
                }
        }
    }

    private fun refreshGroupSummaryInStatusBar(row: Any) {
        val entry = runCatching { rowGetEntryMethod?.invoke(row) }.getOrNull() ?: return
        val sbn = getEntrySbn(entry) ?: return
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0) return
        val mgr = currentIconManager() ?: return
        val update = iconManagerUpdateIcons ?: return
        runCatching { update.invoke(mgr, entry) }
    }

    // =========================================================================
    // 4. Media notification app badge icon (direct zero-wrapper intercepts)
    // =========================================================================

    private fun installMediaBadgeBindings(loader: ClassLoader) {
        listOf(
            "$SYSTEM_UI.statusbar.notification.mediacontrol.MiuiMediaViewControllerImpl",
            "$SYSTEM_UI.statusbar.notification.mediaisland.MiuiIslandMediaViewBinderImpl",
        ).forEach { name ->
            val cls = findClass(loader, name) ?: return@forEach
            val bind = cls.declaredMethods.firstOrNull {
                it.name == "bindMediaData" && it.parameterCount == 1
            }?.apply { isAccessible = true } ?: return@forEach
            XposedBridge.framework().hook(bind)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    val res = chain.proceed()
                    val controller = chain.thisObject
                    if (controller != null) runCatching { bindMediaCardBadge(controller) }
                    res
                }
        }
        val pluginFactory = findClass(loader, "$SYSTEM_UI.shared.plugins.PluginInstance\$PluginFactory")
        pluginFactory?.declaredMethods?.firstOrNull {
            it.name == "createPluginContext" && it.parameterCount == 0
        }?.let { m ->
            m.isAccessible = true
            XposedBridge.framework().hook(m)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    val res = chain.proceed()
                    val ctx = res as? Context
                    if (ctx != null && ctx.packageName == "miui.systemui.plugin") {
                        installControlCenterMediaBadge(ctx.classLoader)
                    }
                    res
                }
        }
        val injector = findClass(loader, "com.miui.systemui.plugin.PluginInstanceInjector")
            ?: findClass(loader, "$SYSTEM_UI.shared.plugins.PluginInstance")
        runCatching {
            val map = injector?.let { findField(it, "sClassLoaders")?.get(null) as? Map<*, *> }
            (map?.get("miui.systemui.plugin") as? ClassLoader)?.let(::installControlCenterMediaBadge)
        }
    }

    private fun installControlCenterMediaBadge(pluginLoader: ClassLoader) {
        val headerCls = findClass(pluginLoader, "com.android.systemui.QSControlMiPlayDetailHeader") ?: return
        if (!hookedPluginClasses.add(headerCls)) return
        headerCls.declaredMethods.firstOrNull {
            it.name == "getApplicationIconSafely" && it.parameterCount == 1 &&
                it.parameterTypes[0] == String::class.java
        }?.let { m ->
            m.isAccessible = true
            XposedBridge.framework().hook(m)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    val res = chain.proceed()
                    val current = prefs
                    if (!current.enabled || !current.mediaNotifyIcon) return@intercept res
                    val pkg = chain.getArg(0) as? String ?: return@intercept res
                    val header = chain.thisObject as? View ?: return@intercept res
                    val sbn = findMediaNotificationForPackage(pkg) ?: return@intercept res
                    val badge = buildMediaBadgeBitmap(header.context, sbn, current) ?: return@intercept res
                    if (Looper.myLooper() == Looper.getMainLooper()) clearMediaBadgeHostStyle(header)
                    else header.post { clearMediaBadgeHostStyle(header) }
                    BitmapDrawable(header.resources, badge)
                }
        }
        headerCls.declaredMethods.firstOrNull {
            it.name == "prepareShowPanel" && it.parameterCount == 0
        }?.let { m ->
            m.isAccessible = true
            XposedBridge.framework().hook(m)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    val res = chain.proceed()
                    (chain.thisObject as? View)?.let(::clearMediaBadgeHostStyle)
                    res
                }
        }
    }

    private fun bindMediaCardBadge(controller: Any) {
        val data = readField(controller, "mediaData") ?: return
        val drawableField = findField(controller.javaClass, "appIconDrawable") ?: return
        val views = listOf("holder", "dummyHolder").mapNotNull { holderName ->
            val holder = readField(controller, holderName) ?: return@mapNotNull null
            readField(holder, "appIcon") as? ImageView
        }
        val first = views.firstOrNull() ?: return
        val current = prefs
        if (!current.enabled || !current.mediaNotifyIcon) {
            if (first.getTag(MEDIA_STYLE_TAG_KEY) == null) return
            val nativeIcon = loadNativeMediaIcon(first.context, data, controller) ?: return
            drawableField.set(controller, nativeIcon)
            views.forEach { v ->
                restoreMediaBadgeStyle(v)
                v.setImageDrawable(nativeIcon.constantState?.newDrawable(v.resources)?.mutate() ?: nativeIcon)
            }
            return
        }
        val key = readField(data, "notificationKey") as? String ?: return
        val sbn = currentNotifications()?.firstOrNull { it.key == key } ?: return
        val badge = buildMediaBadgeBitmap(first.context, sbn, current) ?: return
        views.forEach { v ->
            saveMediaBadgeStyle(v)
            v.background = null
            v.colorFilter = null
            v.imageTintList = null
            v.clipToOutline = false
            v.setPadding(0, 0, 0, 0)
            v.setImageDrawable(BitmapDrawable(v.resources, badge))
        }
        drawableField.set(controller, BitmapDrawable(first.resources, badge))
    }

    private fun clearMediaBadgeHostStyle(header: View) {
        val iconView = readField(header, "appIcon") as? ImageView ?: return
        val current = prefs
        if (!current.enabled || !current.mediaNotifyIcon) {
            restoreMediaBadgeStyle(iconView)
            (iconView.parent as? View)?.let(::restoreMediaBadgeStyle)
            return
        }
        saveMediaBadgeStyle(iconView)
        iconView.background = null
        iconView.colorFilter = null
        iconView.imageTintList = null
        iconView.outlineProvider = null
        iconView.clipToOutline = false
        iconView.setPadding(0, 0, 0, 0)
        (iconView.parent as? View)?.let { parent ->
            saveMediaBadgeStyle(parent)
            parent.background = null
            parent.outlineProvider = null
            parent.clipToOutline = false
        }
    }

    private fun buildMediaBadgeBitmap(context: Context, sbn: StatusBarNotification, current: NotifyIconPrefs): Bitmap? {
        val smallIcon = sbn.notification?.smallIcon ?: return null
        val pkgName = resolveRealPackageName(sbn)
        val rawDrawable = loadIconDrawableSafely(context, smallIcon, pkgName) ?: return null
        val isGrayscale = ContrastBitmapHelper.isGrayscaleIcon(context, rawDrawable, current.useSystemInversion)
        val rule = if (current.iconRuleFix) AnipRuleRepository.getEntry(pkgName) else null
        val ruleKey = rule?.packageName ?: pkgName
        val useRule = rule != null &&
            current.isPackageRuleEnabled(pkgName) &&
            current.isPackageRuleEnabled(ruleKey) &&
            (!isGrayscale || current.isPackageOverlay(ruleKey, rule.defaultOverlay))
        val glyphDrawable: Drawable = if (useRule) {
            val bmp = AnipRuleRepository.getBitmap(rule!!)
            if (bmp != null) BitmapDrawable(context.resources, bmp) else rawDrawable
        } else rawDrawable
        val glyphIsMono = useRule || isGrayscale
        val density = context.resources.displayMetrics.density
        val size = (40f * density).toInt().coerceAtLeast(48)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        if (!glyphIsMono) {
            val bmp = ContrastBitmapHelper.rasterize(glyphDrawable, size, size)
            canvas.drawBitmap(bmp, 0f, 0f, null)
            return out
        }
        val bgColor = when {
            sbn.notification.color != Notification.COLOR_DEFAULT -> sbn.notification.color
            rule != null && rule.color != 0 -> rule.color
            else -> 0xFF3A7AFE.toInt()
        }
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bgColor }
        val r = size * 0.5f
        canvas.drawRoundRect(RectF(0f, 0f, size.toFloat(), size.toFloat()), r, r, bgPaint)
        val inset = (size * 0.22f).toInt()
        val inner = (size - inset * 2).coerceAtLeast(1)
        val tinted = (glyphDrawable.constantState?.newDrawable(context.resources) ?: glyphDrawable).mutate()
        tinted.setTint(Color.WHITE)
        tinted.setBounds(inset, inset, inset + inner, inset + inner)
        tinted.draw(canvas)
        return out
    }

    private fun saveMediaBadgeStyle(view: View) {
        if (view.getTag(MEDIA_STYLE_TAG_KEY) != null) return
        view.setTag(
            MEDIA_STYLE_TAG_KEY,
            arrayOf(
                view.background,
                view.outlineProvider,
                view.clipToOutline,
                view.paddingLeft,
                view.paddingTop,
                view.paddingRight,
                view.paddingBottom,
                (view as? ImageView)?.imageTintList,
                (view as? ImageView)?.colorFilter,
            ),
        )
    }

    private fun restoreMediaBadgeStyle(view: View) {
        val style = view.getTag(MEDIA_STYLE_TAG_KEY) as? Array<*> ?: return
        view.background = style[0] as? Drawable
        view.outlineProvider = style[1] as? ViewOutlineProvider
        view.clipToOutline = style[2] as? Boolean ?: false
        view.setPadding(style[3] as Int, style[4] as Int, style[5] as Int, style[6] as Int)
        if (view is ImageView) {
            view.imageTintList = style[7] as? ColorStateList
            view.colorFilter = style[8] as? ColorFilter
        }
        view.setTag(MEDIA_STYLE_TAG_KEY, null)
    }

    private fun loadNativeMediaIcon(context: Context, data: Any, controller: Any): Drawable? {
        val icon = readField(data, "appIcon") as? Icon
        if (icon != null) {
            runCatching { icon.loadDrawable(context) }.getOrNull()?.let { return it }
        }
        val acquire = controller.javaClass.declaredMethods.firstOrNull {
            it.name == "acquireApplicationIcon" && it.parameterCount == 1
        }?.apply { isAccessible = true }
        return runCatching { acquire?.invoke(controller, data) as? Drawable }.getOrNull()
    }

    // =========================================================================
    // Host SystemUI lookups (never retain entries/notifications across calls)
    // =========================================================================

    private fun getEntrySbn(entry: Any): StatusBarNotification? =
        runCatching {
            val f = entrySbnField
            if (f != null && entryClass?.isInstance(entry) == true) {
                f.get(entry) as? StatusBarNotification
            } else {
                readField(entry, "mSbn") as? StatusBarNotification
            }
        }.getOrNull()

    private fun currentIconManager(): Any? {
        iconManagerRef?.get()?.let { return it }
        val app = hostApp ?: return null
        val component = readField(app, "mSysUIComponent") ?: return null
        val provider = readField(component, "iconManagerProvider")
            ?: readField(component, "provideIconManagerProvider")
            ?: return null
        return callNoArg(provider, "get")?.also { iconManagerRef = WeakReference(it) }
    }

    private fun refreshStatusBarIcons() {
        val mgr = currentIconManager() ?: return
        val update = iconManagerUpdateIcons ?: return
        val collection = runCatching { iconManagerNotifCollectionField?.get(mgr) }.getOrNull()
            ?: readField(mgr, "notifCollection") ?: return
        val getAll = notifCollectionGetAllMethod ?: findMethod(collection.javaClass, "getAllNotifs", 0)
            ?.also { notifCollectionGetAllMethod = it } ?: return
        val entries = runCatching { getAll.invoke(collection) as? Collection<*> }.getOrNull() ?: return
        entries.filterNotNull().forEach { entry ->
            runCatching { update.invoke(mgr, entry) }
        }
    }

    private fun refreshMediaBadges() {
        val app = hostApp ?: return
        val component = readField(app, "mSysUIComponent") ?: return
        listOf("miuiMediaViewControllerImplProvider", "miuiIslandMediaViewBinderImplProvider").forEach { field ->
            val provider = readField(component, field) ?: return@forEach
            val controller = callNoArg(provider, "get") ?: return@forEach
            runCatching { bindMediaCardBadge(controller) }
        }
    }

    private fun currentNotifications(): Sequence<StatusBarNotification>? {
        if (Looper.myLooper() != Looper.getMainLooper()) return null
        val mgr = currentIconManager() ?: return null
        val collection = runCatching { iconManagerNotifCollectionField?.get(mgr) }.getOrNull()
            ?: readField(mgr, "notifCollection") ?: return null
        val getAll = notifCollectionGetAllMethod ?: findMethod(collection.javaClass, "getAllNotifs", 0)
            ?.also { notifCollectionGetAllMethod = it } ?: return null
        val entries = runCatching { getAll.invoke(collection) as? Collection<*> }.getOrNull() ?: return null
        return entries.asSequence().filterNotNull().mapNotNull(::getEntrySbn)
    }

    private fun findMediaNotificationForPackage(packageName: String): StatusBarNotification? {
        val app = hostApp ?: return null
        val component = readField(app, "mSysUIComponent") ?: return null
        val provider = readField(component, "provideNotificationListenerProvider") ?: return null
        val listener = callNoArg(provider, "get") as? NotificationListenerService ?: return null
        return runCatching {
            listener.getActiveNotifications(null)?.filter {
                it.packageName == packageName &&
                    it.notification.extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true &&
                    it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0
            }?.maxByOrNull { it.postTime }
        }.getOrNull()
    }

    private fun findClass(loader: ClassLoader, name: String): Class<*>? =
        runCatching { Class.forName(name, false, loader) }.getOrNull()

    private fun findField(cls: Class<*>, name: String): Field? {
        var c: Class<*>? = cls
        while (c != null) {
            runCatching { c.getDeclaredField(name) }.getOrNull()?.let {
                it.isAccessible = true
                return it
            }
            c = c.superclass
        }
        return null
    }

    private fun readField(obj: Any, name: String): Any? =
        runCatching { findField(obj.javaClass, name)?.get(obj) }.getOrNull()

    private fun findMethod(cls: Class<*>, name: String, paramCount: Int): Method? {
        var c: Class<*>? = cls
        while (c != null) {
            c.declaredMethods.firstOrNull { it.name == name && it.parameterCount == paramCount }?.let {
                it.isAccessible = true
                return it
            }
            c = c.superclass
        }
        return null
    }

    private fun findAllMethods(cls: Class<*>, name: String, predicate: (Method) -> Boolean): List<Method> {
        val result = ArrayList<Method>()
        val seen = HashSet<String>()
        var c: Class<*>? = cls
        while (c != null && c != Object::class.java) {
            c.declaredMethods.forEach { m ->
                if (m.name == name && predicate(m)) {
                    val sig = m.parameterTypes.joinToString(",") { it.name }
                    if (seen.add(sig)) {
                        m.isAccessible = true
                        result.add(m)
                    }
                }
            }
            c = c.superclass
        }
        return result
    }

    private fun callNoArg(obj: Any, name: String): Any? =
        runCatching { findMethod(obj.javaClass, name, 0)?.invoke(obj) }.getOrNull()
}
