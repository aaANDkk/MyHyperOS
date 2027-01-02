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
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections

/**
 * Clean, strictly status-bar-only port of MIUINativeNotifyIcon for HyperOS 4 (SDK 35+).
 *
 * Intentionally NEVER hooks NotificationUtil.shouldSubstituteSmallIcon,
 * NotificationIconStyleProviderImpl, NotificationContentInflaterInjector,
 * NotificationViewWrapper, or NotificationHeaderViewWrapper — leaving the
 * Notification Center 100% native and bug-free.
 */
internal object StatusBarNotifyIconHook {
    private const val TAG = "MyHyperOS-NotifyIcon"
    private const val SYSTEM_UI = "com.android.systemui"
    private const val STATE_TAG_KEY = 0x5B4D4E49 // "MNIK" unique view tag
    private const val LIMIT_TAG_KEY = 0x5B4D4E4C // "MNIL" original max-icon limit tag
    private const val MEDIA_STYLE_TAG_KEY = 0x5B4D4E4D // "MNIM" saved media badge style tag

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var installed = false
    @Volatile private var connected = false
    @Volatile private var prefs = NotifyIconPrefs()
    @Volatile private var isDarkIconMode = false
    @Volatile private var hostApp: Application? = null
    @Volatile private var iconContainerRef: WeakReference<ViewGroup>? = null
    @Volatile private var iconManagerRef: WeakReference<Any>? = null

    private var remotePrefs: SharedPreferences? = null
    private val hookedPluginClasses = Collections.synchronizedSet(mutableSetOf<Class<*>>())
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { sp, _ ->
        applyPrefs(NotifyIconSettingsStore.readFrom(sp), reloadRules = false)
    }

    // Cached SystemUI reflection handles
    private var entryClass: Class<*>? = null
    private var entrySbnField: Field? = null
    private var iconManagerUpdateIcons: Method? = null
    private var statusBarIconClass: Class<*>? = null
    private var iconSameAsMethod: Method? = null

    fun install(loader: ClassLoader) {
        if (installed) return
        installed = true
        runCatching {
            entryClass = findClass(loader, "$SYSTEM_UI.statusbar.notification.collection.NotificationEntry")
            entrySbnField = entryClass?.let { findField(it, "mSbn") }
            statusBarIconClass = findClass(loader, "$SYSTEM_UI.statusbar.StatusBarIconView")
            iconSameAsMethod = runCatching { Icon::class.java.getMethod("sameAs", Icon::class.java) }.getOrNull()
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
                mainHandler.post { refreshAll() }
            }
        }, "MyHyperOS-AnipHostLoad").start()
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
    // 1. Status bar icon optimization + ANIP rules + group summary + tint/alpha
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
            it.name == "updateIcons" && it.parameterCount == 1
        }?.apply { isAccessible = true }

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
                        val sbn = readField(entry, "mSbn") as? StatusBarNotification
                            ?: return@intercept chain.proceed()
                        val icons = readField(entry, "mIcons") ?: return@intercept chain.proceed()
                        val smallField = findField(icons.javaClass, "mSmallIconDescriptor")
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
                            view.setTag(STATE_TAG_KEY, null)
                            view.imageAlpha = 255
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
                        if (view.getTag(STATE_TAG_KEY) != null) view.imageAlpha = 255
                        view.setTag(STATE_TAG_KEY, null)
                        return@intercept chain.proceed()
                    }
                    val sbn = entry?.let { readField(it, "mSbn") as? StatusBarNotification }
                    val descriptor = chain.getArg(descIdx)
                    if (sbn != null && descriptor != null) {
                        runCatching {
                            val original = sbn.notification?.smallIcon
                            if (original != null) {
                                val loaded = original.loadDrawable(view.context)
                                val (resolvedDrawable, replaced) = resolveStatusBarIcon(view.context, sbn, loaded, current)
                                val iconField = findField(descriptor.javaClass, "icon")
                                if (iconField != null) {
                                    if (replaced && resolvedDrawable != null) {
                                        val bmp = ContrastBitmapHelper.toStatusBarBitmap(view.context, resolvedDrawable, hostApp)
                                        iconField.set(descriptor, Icon.createWithBitmap(bmp))
                                    } else {
                                        iconField.set(descriptor, original)
                                    }
                                }
                                findField(descriptor.javaClass, "preloadedIcon")?.set(descriptor, null)
                                val colored = resolvedDrawable != null &&
                                    !ContrastBitmapHelper.isGrayscaleIcon(view.context, resolvedDrawable, current.useSystemInversion)
                                val state = (if (!colored) 1 else 0) or (if (colored) 2 else 0)
                                view.setTag(STATE_TAG_KEY, state)
                            }
                        }
                    }
                    val res = chain.proceed()
                    applyPreparedStatusBarTint(view)
                    res
                }
        }

        // Hook StatusBarIconView tint / dark-mode updates (zero-alloc intercept)
        if (iconViewCls != null) {
            iconViewCls.declaredMethods.firstOrNull {
                it.name == "updateIconColor" && it.parameterCount == 0
            }?.let { m ->
                m.isAccessible = true
                XposedBridge.framework().hook(m)
                    .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                    .intercept { chain ->
                        val res = chain.proceed()
                        if (prefs.enabled) (chain.thisObject as? ImageView)?.let(::applyPreparedStatusBarTint)
                        res
                    }
            }
            iconViewCls.declaredMethods.filter {
                (it.name == "onDarkChanged" || it.name == "updateLightDarkTint") && it.parameterCount >= 3
            }.forEach { m ->
                m.isAccessible = true
                XposedBridge.framework().hook(m)
                    .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                    .intercept { chain ->
                        val res = chain.proceed()
                        val intensity = chain.getArg(1) as? Float
                        if (intensity == 0f || intensity == 1f) isDarkIconMode = intensity == 1f
                        if (prefs.enabled) (chain.thisObject as? ImageView)?.let(::applyPreparedStatusBarTint)
                        res
                    }
            }
        }
    }

    private fun applyPreparedStatusBarTint(view: ImageView) {
        val state = view.getTag(STATE_TAG_KEY) as? Int ?: return
        if (state and 2 != 0) {
            view.imageTintList = null
            view.colorFilter = null
        }
        val alphaPct = if (isDarkIconMode) prefs.darkIconAlpha else prefs.lightIconAlpha
        val alpha = if (state and 1 != 0) (alphaPct.coerceIn(0, 100) * 255 + 50) / 100 else 255
        view.imageAlpha = alpha
    }

    private fun resolveStatusBarIcon(
        context: Context,
        sbn: StatusBarNotification,
        originalDrawable: Drawable?,
        current: NotifyIconPrefs,
    ): Pair<Drawable?, Boolean> {
        val groupIcon = selectGroupSummaryIcon(context, sbn, current)
        if (groupIcon != null) {
            val (source, drawable) = groupIcon
            if (source.key == sbn.key) return drawable to true
            val resolved = resolveStatusBarIcon(context, source, drawable, current)
            return resolved.first to true
        }
        if (originalDrawable == null) return null to false
        val isGrayscale = ContrastBitmapHelper.isGrayscaleIcon(context, originalDrawable, current.useSystemInversion)
        val pkgName = sbn.notification.extras?.getString("app_package")?.takeIf { it.isNotBlank() }
            ?: sbn.packageName
        if (current.iconRuleFix) {
            val rule = AnipRuleRepository.getEntry(pkgName)
            if (rule != null && current.isPackageRuleEnabled(pkgName)) {
                val shouldReplace = !isGrayscale || current.isPackageOverlay(pkgName, rule.defaultOverlay)
                if (shouldReplace) {
                    val bmp = AnipRuleRepository.getBitmap(rule)
                    if (bmp != null) {
                        return BitmapDrawable(context.resources, bmp) to true
                    }
                }
            }
        }
        return if (!isGrayscale) originalDrawable to true else originalDrawable to false
    }

    private fun selectGroupSummaryIcon(
        context: Context,
        sbn: StatusBarNotification,
        current: NotifyIconPrefs,
    ): Pair<StatusBarNotification, Drawable>? {
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0) return null
        val children = currentNotifications()?.filter {
            it.key != sbn.key && it.groupKey == sbn.groupKey && it.user == sbn.user &&
                it.packageName == sbn.packageName &&
                it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0
        } ?: return null
        if (current.groupSummaryIcon) {
            val iconId = context.resources.getIdentifier("ic_notification_summary_auto", "drawable", "android")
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
                    val summaryDrawable = runCatching { context.getDrawable(iconId) }.getOrNull() ?: return null
                    return sbn to summaryDrawable
                }
            }
        }
        val latest = children.maxByOrNull { it.postTime } ?: return null
        val icon = latest.notification.smallIcon ?: return null
        val drawable = icon.loadDrawable(context) ?: runCatching {
            icon.loadDrawable(context.createPackageContext(latest.packageName, Context.CONTEXT_IGNORE_SECURITY))
        }.getOrNull() ?: return null
        return latest to drawable
    }

    // =========================================================================
    // 2. Status bar max icon count unlock (zero-alloc intercept)
    // =========================================================================

    private fun installStatusBarIconCount(loader: ClassLoader) {
        val containerCls = findClass(loader, "$SYSTEM_UI.statusbar.phone.NotificationIconContainer") ?: return
        val setMax = containerCls.declaredMethods.firstOrNull {
            it.name == "setMaxIconsAmount" && it.parameterCount == 1 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType
        }?.apply { isAccessible = true } ?: return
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
        val setMax = container.javaClass.declaredMethods.firstOrNull {
            it.name == "setMaxIconsAmount" && it.parameterCount == 1 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType
        }?.apply { isAccessible = true } ?: return
        runCatching { setMax.invoke(container, originalLimit) }
    }

    // =========================================================================
    // 3. Group summary refresh (ONLY status bar IconManager, zero panel touch)
    // =========================================================================

    private fun installGroupStatusBarRefresh(loader: ClassLoader) {
        val movingChild = ThreadLocal<Boolean>()
        val rowCtrlCls = findClass(loader, "$SYSTEM_UI.statusbar.notification.row.ExpandableNotificationRowController")
        val rowCls = findClass(loader, "$SYSTEM_UI.statusbar.notification.row.ExpandableNotificationRow")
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
                            val row = chain.thisObject?.let { readField(it, "mView") }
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
                        val parent = self?.let { callNoArg(it, "getNotificationParent") } ?: self
                        if (parent != null) refreshGroupSummaryInStatusBar(parent)
                    }
                    res
                }
        }
    }

    private fun refreshGroupSummaryInStatusBar(row: Any) {
        val entry = callNoArg(row, "getEntry") ?: return
        val sbn = readField(entry, "mSbn") as? StatusBarNotification ?: return
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0) return
        val mgr = currentIconManager() ?: return
        val update = iconManagerUpdateIcons ?: return
        runCatching { update.invoke(mgr, entry) }
    }

    // =========================================================================
    // 4. Media notification app badge icon (media card / island / QS media panel)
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
            XposedBridge.hookMethod(bind, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val controller = param.thisObject ?: return
                    runCatching { bindMediaCardBadge(controller) }
                }
            })
        }
        // Hook Control Center expanded media panel app badge via SystemUI plugin loader
        val pluginFactory = findClass(loader, "$SYSTEM_UI.shared.plugins.PluginInstance\$PluginFactory")
        pluginFactory?.declaredMethods?.firstOrNull {
            it.name == "createPluginContext" && it.parameterCount == 0
        }?.let { m ->
            m.isAccessible = true
            XposedBridge.hookMethod(m, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val ctx = param.result as? Context ?: return
                    if (ctx.packageName == "miui.systemui.plugin") {
                        installControlCenterMediaBadge(ctx.classLoader)
                    }
                }
            })
        }
        // Also hook already-loaded plugin if present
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
            XposedBridge.hookMethod(m, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val current = prefs
                    if (!current.enabled || !current.mediaNotifyIcon) return
                    val pkg = param.args[0] as? String ?: return
                    val header = param.thisObject as? View ?: return
                    val sbn = findMediaNotificationForPackage(pkg) ?: return
                    val badge = buildMediaBadgeBitmap(header.context, sbn, current) ?: return
                    param.result = BitmapDrawable(header.resources, badge)
                    if (Looper.myLooper() == Looper.getMainLooper()) clearMediaBadgeHostStyle(header)
                    else header.post { clearMediaBadgeHostStyle(header) }
                }
            })
        }
        headerCls.declaredMethods.firstOrNull {
            it.name == "prepareShowPanel" && it.parameterCount == 0
        }?.let { m ->
            m.isAccessible = true
            XposedBridge.hookMethod(m, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    (param.thisObject as? View)?.let(::clearMediaBadgeHostStyle)
                }
            })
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
        val rawDrawable = smallIcon.loadDrawable(context) ?: return null
        val isGrayscale = ContrastBitmapHelper.isGrayscaleIcon(context, rawDrawable, current.useSystemInversion)
        val pkgName = sbn.notification.extras?.getString("app_package")?.takeIf { it.isNotBlank() }
            ?: sbn.packageName
        val rule = if (current.iconRuleFix) AnipRuleRepository.getEntry(pkgName) else null
        val useRule = rule != null && current.isPackageRuleEnabled(pkgName) &&
            (!isGrayscale || current.isPackageOverlay(pkgName, rule.defaultOverlay))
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
            icon.loadDrawable(context)?.let { return it }
        }
        val acquire = controller.javaClass.declaredMethods.firstOrNull {
            it.name == "acquireApplicationIcon" && it.parameterCount == 1
        }?.apply { isAccessible = true }
        return runCatching { acquire?.invoke(controller, data) as? Drawable }.getOrNull()
    }

    // =========================================================================
    // Host SystemUI lookups (never retain entries/notifications across calls)
    // =========================================================================

    private fun currentIconManager(): Any? {
        iconManagerRef?.get()?.let { return it }
        val app = hostApp ?: return null
        val component = readField(app, "mSysUIComponent") ?: return null
        val provider = readField(component, "iconManagerProvider")
            ?: readField(component, "provideIconManagerProvider")
            ?: return null
        return callNoArg(provider, "get")
    }

    private fun refreshStatusBarIcons() {
        val mgr = currentIconManager() ?: return
        val update = iconManagerUpdateIcons ?: return
        val collection = readField(mgr, "notifCollection") ?: return
        val entries = callNoArg(collection, "getAllNotifs") as? Collection<*> ?: return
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
        val collection = readField(mgr, "notifCollection") ?: return null
        val entries = callNoArg(collection, "getAllNotifs") as? Collection<*> ?: return null
        val field = entrySbnField
        return entries.asSequence().filterNotNull().mapNotNull { entry ->
            (if (field != null && entryClass?.isInstance(entry) == true) field.get(entry) else readField(entry, "mSbn"))
                as? StatusBarNotification
        }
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

    private fun callNoArg(obj: Any, name: String): Any? =
        runCatching { findMethod(obj.javaClass, name, 0)?.invoke(obj) }.getOrNull()
}
