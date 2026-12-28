package io.github.offlineglass.hook.adapters.systemui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.util.WeakHashMap

/**
 * Applies Glasmio G2 continuous-curvature corners to the expanded Super Island big card
 * (`expandedView` and `fakeExpandedView`) while preserving native HyperOS 4 materials.
 */
internal object SystemUiIslandExpanded : View.OnAttachStateChangeListener {
    private val main = Handler(Looper.getMainLooper())
    private val hooks = mutableMapOf<ClassLoader, XC_MethodHook.Unhook>()

    private class Surface(val loader: ClassLoader, val radiusResId: Int) {
        var nativeOutline: ViewOutlineProvider? = null
        var nativeClip: Boolean = false
        var attached = false
        var active = false
        var glasmio = true
        val probe = Outline()
        val layoutListener = View.OnLayoutChangeListener { v, l, t, r, b, ol, ot, or, ob ->
            if (active && (r - l != or - ol || b - t != ob - ot)) {
                v.invalidateOutline()
                if (SystemUiNativePathGlass.hasToken(v)) {
                    runCatching { SystemUiNativePathGlass.update(v) }
                }
            }
        }
        val glasmioOutline = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val w = view.width.toFloat()
                val h = view.height.toFloat()
                if (w <= 0f || h <= 0f) return
                val nativeRadius = readNativeRadius(view)
                val radius = minOf(nativeRadius, minOf(w, h) * 0.5f)
                if (radius <= 0f) {
                    nativeOutline?.getOutline(view, outline)
                    return
                }
                outline.setPath(
                    SystemUiGlassCurve.contour(w, h, radius, slider = false, glasmio = glasmio)
                )
            }
        }

        fun readNativeRadius(view: View): Float {
            probe.setEmpty()
            runCatching { nativeOutline?.getOutline(view, probe) }
            if (!probe.isEmpty && probe.radius.isFinite() && probe.radius > 0f) return probe.radius
            if (radiusResId != 0) {
                val dimen = runCatching { view.resources.getDimension(radiusResId) }.getOrDefault(0f)
                if (dimen.isFinite() && dimen > 0f) return dimen
            }
            return 0f
        }
    }

    private val surfaces = WeakHashMap<View, Surface>()

    fun install(loader: ClassLoader, context: Context) {
        if (hooks.containsKey(loader)) return
        runCatching {
            val base = loader.loadClass("miui.systemui.dynamicisland.window.content.DynamicIslandBaseContentView")
            val update = SystemUiMemberContract.unique(
                base, "updateBackgroundBg", Void.TYPE,
                View::class.java, Boolean::class.javaPrimitiveType!!
            )
            val expanded = SystemUiMemberContract.unique(base, "getExpandedView", ViewGroup::class.java)
            val replica = SystemUiMemberContract.unique(base, "getFakeExpandedView", ViewGroup::class.java)
            val radius = context.resources.getIdentifier("island_radius", "dimen", context.packageName)
            hooks[loader] = XposedBridge.hookMethod(update, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.hasThrowable() || Looper.myLooper() !== Looper.getMainLooper()) return
                    val view = p.args[0] as? ViewGroup ?: return
                    if (expanded.invoke(p.thisObject) !== view && replica.invoke(p.thisObject) !== view) return
                    val surface = surfaces.getOrPut(view) {
                        view.addOnAttachStateChangeListener(this@SystemUiIslandExpanded)
                        Surface(loader, radius)
                    }
                    sync(view, surface)
                }
            })
        }.onFailure { SystemUiGlass.diagnostic("expanded island unavailable: ${it.message}") }
    }

    // Native material mode never swaps out HyperOS 4's backdrop renderer.
    fun active(view: View) = false

    private fun sync(
        view: View,
        surface: Surface,
        enabled: Boolean = view.isAttachedToWindow &&
            SystemUiGlass.config?.let { it.enabled && it.systemUiShadeContinuousCorners } == true,
    ) {
        val config = SystemUiGlass.config
        if (enabled) {
            if (!surface.active) {
                surface.nativeOutline = view.outlineProvider
                surface.nativeClip = view.clipToOutline
                surface.active = true
            }
            if (!surface.attached) {
                view.addOnLayoutChangeListener(surface.layoutListener)
                surface.attached = true
            }
            surface.glasmio = config?.systemUiGlasmioCurve ?: true
            if (view.outlineProvider !== surface.glasmioOutline) {
                if (view.outlineProvider != null) surface.nativeOutline = view.outlineProvider
                view.outlineProvider = surface.glasmioOutline
            }
            view.clipToOutline = true
            view.invalidateOutline()
            if (view is ViewGroup) {
                SystemUiMediaCoverCorners.bindIslandRoot(view)
            }
            if (SystemUiNativePathGlass.hasToken(view)) {
                runCatching { SystemUiNativePathGlass.update(view) }
            }
        } else if (surface.active) {
            surface.active = false
            if (surface.attached) {
                view.removeOnLayoutChangeListener(surface.layoutListener)
                surface.attached = false
            }
            if (view.outlineProvider === surface.glasmioOutline) {
                view.outlineProvider = surface.nativeOutline
            }
            view.clipToOutline = surface.nativeClip
            runCatching { SystemUiNativePathGlass.clear(view) }
            view.invalidateOutline()
        }
        view.invalidate()
    }

    fun draw(view: View, canvas: Canvas) = Unit

    fun refresh() {
        if (Looper.myLooper() !== Looper.getMainLooper()) {
            main.post { refresh() }
            return
        }
        surfaces.forEach { (view, entry) -> sync(view, entry) }
    }

    override fun onViewAttachedToWindow(v: View) { surfaces[v]?.let { sync(v, it) } }
    override fun onViewDetachedFromWindow(v: View) { surfaces[v]?.let { sync(v, it, false) } }

    fun unload(loader: ClassLoader) {
        hooks.remove(loader)?.unhook()
        surfaces.keys.toList().forEach { v ->
            val entry = surfaces[v] ?: return@forEach
            if (entry.loader !== loader) return@forEach
            v.removeOnAttachStateChangeListener(this)
            sync(v, entry, false)
            surfaces.remove(v)
        }
    }
}
