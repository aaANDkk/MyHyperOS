package io.github.offlineglass.hook.adapters.securitycenter

import android.app.Application
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RelativeLayout
import io.github.offlineglass.config.ConfigContract
import io.github.offlineglass.config.DESKTOP_GLASMIO_CURVE_PERCENT
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.HookConfigReader
import io.github.offlineglass.hook.adapters.personalassistant.AssistantWidgetContour
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.reflect.Method
import java.util.WeakHashMap

/**
 * MyHyperOS: Pure Glasmio continuous-corner outline hook for Xiaomi SecurityCenter
 * floating sidebar (com.miui.securitycenter:ui). Leaves native material & blur untouched.
 */
internal object SidebarGlass {
    private const val TAG = "MyHyperOSSidebar"
    private val main = Handler(Looper.getMainLooper())
    private val panels = WeakHashMap<RelativeLayout, Unit>()
    private val contours = WeakHashMap<View, AssistantWidgetContour>()
    private lateinit var getter: Method
    private lateinit var appsGetter: Method
    private var previewGetter: Method? = null
    private lateinit var dockType: Class<*>
    private lateinit var appsType: Class<*>
    private var io: Handler? = null
    private var enabled = true
    private var settingsLoaded = false
    private var observer: ContentObserver? = null
    private var refreshSettings: (() -> Unit)? = null
    private var boundLoader: ClassLoader? = null

    fun installAtAttach() {
        val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java)
        XposedBridge.hookMethod(attach, object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) {
                val context = p.args[0] as? Context ?: return
                if (p.hasThrowable() || context.packageName != SECURITY_PACKAGE) return
                observe(context)
                runCatching { install(context.classLoader) }
                    .onFailure { Log.w(TAG, "Sidebar corner bind failed", it) }
            }
        })
    }

    fun install(loader: ClassLoader) {
        if (boundLoader === loader) return
        val panel = Class.forName("com.miui.gamebooster.windowmanager.newbox.TurboLayout", false, loader)
        require(RelativeLayout::class.java.isAssignableFrom(panel))
        getter = panel.declaredMethods.single {
            it.name == "getDockLayout" && it.parameterCount == 0 && FrameLayout::class.java.isAssignableFrom(it.returnType)
        }
        appsGetter = panel.declaredMethods.single {
            it.name == "getAppsLayout" && it.parameterCount == 0 && LinearLayout::class.java.isAssignableFrom(it.returnType)
        }
        previewGetter = panel.declaredMethods.singleOrNull {
            it.name == "getAbstractDockLayout" && it.parameterCount == 0 && it.returnType == View::class.java
        }
        dockType = getter.returnType
        appsType = appsGetter.returnType

        XposedBridge.hookMethod(
            View::class.java.getMethod("setOutlineProvider", ViewOutlineProvider::class.java),
            object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.hasThrowable() || Looper.myLooper() != main.looper) return
                    val view = p.thisObject as? View ?: return
                    if (p.args[0] is AssistantWidgetContour) return
                    val parent = view.parent as? RelativeLayout ?: return
                    if (parent !in panels) return
                    if (isTrackedTarget(view, parent)) {
                        main.post { applyCorner(view) }
                    }
                }
            },
        )

        XposedBridge.hookAllConstructors(panel, object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) {
                if (p.hasThrowable() || Looper.myLooper() != main.looper) return
                val owner = p.thisObject as RelativeLayout
                if (panels.put(owner, Unit) != null) return
                owner.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updatePanel(owner) }
                owner.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) {
                        observe(owner.context.applicationContext)
                        updatePanel(owner)
                    }
                    override fun onViewDetachedFromWindow(v: View) {
                        targetsOf(owner).forEach(::restoreCorner)
                    }
                })
            }
        })
        boundLoader = loader
        Log.i(TAG, "Sidebar pure Glasmio continuous-corner hook bound")
    }

    private fun isTrackedTarget(view: View, panel: RelativeLayout): Boolean =
        dockType.isInstance(view) || appsType.isInstance(view) ||
            runCatching { previewGetter?.invoke(panel) === view }.getOrDefault(false)

    private fun targetsOf(panel: RelativeLayout): List<View> = buildList {
        runCatching { (getter.invoke(panel) as? View)?.let(::add) }
        runCatching { (appsGetter.invoke(panel) as? View)?.let(::add) }
        runCatching { (previewGetter?.invoke(panel) as? View)?.let(::add) }
    }

    private fun updatePanel(panel: RelativeLayout) {
        if (!panel.isAttachedToWindow) return
        targetsOf(panel).forEach { view ->
            if (enabled) applyCorner(view) else restoreCorner(view)
        }
    }

    private fun applyCorner(view: View) {
        if (!enabled || !view.isAttachedToWindow) {
            restoreCorner(view)
            return
        }
        val current = view.outlineProvider ?: return
        val existing = contours[view]
        val contour = if (current is AssistantWidgetContour) current
            else if (existing != null && existing.nativeProvider() === current) existing
            else AssistantWidgetContour(current).also { contours[view] = it }
        val changed = contour.configure(100f, DESKTOP_GLASMIO_CURVE_PERCENT.toFloat())
        if (current !== contour) {
            view.outlineProvider = contour
            view.clipToOutline = true
        } else if (changed) {
            view.invalidateOutline()
        }
    }

    private fun restoreCorner(view: View) {
        contours.remove(view)?.restore(view)
    }

    private fun observe(context: Context) {
        val app = context.applicationContext ?: context
        if (io == null) {
            val thread = HandlerThread("MyHyperOS-SidebarConfig").apply { start() }
            io = Handler(thread.looper)
        }
        if (refreshSettings == null) {
            refreshSettings = {
                val cfg = HookConfigReader.readStartupConfig(app, SECURITY_PACKAGE) ?: GlassConfig()
                val next = cfg.enabled
                main.post {
                    val changed = !settingsLoaded || enabled != next
                    settingsLoaded = true
                    enabled = next
                    if (changed) panels.keys.toList().forEach(::updatePanel)
                }
            }
        }
        if (observer == null) {
            val contentObserver = object : ContentObserver(io) {
                override fun onChange(selfChange: Boolean) {
                    refreshSettings?.invoke()
                }
            }
            runCatching {
                app.contentResolver.registerContentObserver(ConfigContract.URI, true, contentObserver)
                observer = contentObserver
            }
        }
        io?.post { refreshSettings?.invoke() }
    }
}
