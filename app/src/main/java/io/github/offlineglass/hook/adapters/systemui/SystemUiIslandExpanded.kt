package io.github.offlineglass.hook.adapters.systemui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.util.WeakHashMap

/**
 * Applies Glasmio G2 continuous-curvature corners to the expanded Super Island big card
 * (`expandedView`, `fakeExpandedView`, and their outer clip containers in `IslandPropertyUpdater` /
 * `FakeViewAnimator`) while preserving HyperOS 4's native `MiGlass` liquid-glass material.
 */
internal object SystemUiIslandExpanded : View.OnAttachStateChangeListener {
    private val main = Handler(Looper.getMainLooper())
    private val hooks = mutableMapOf<ClassLoader, MutableList<XC_MethodHook.Unhook>>()
    private val clipRect = Rect()

    private class Surface(val loader: ClassLoader, val radiusResId: Int) {
        var nativeOutline: ViewOutlineProvider? = null
        var nativeClip: Boolean = false
        var attached = false
        var preDrawAttached = false
        var active = false
        var glasmio = true
        val probe = Outline()
        val layoutListener = View.OnLayoutChangeListener { v, l, t, r, b, ol, ot, or, ob ->
            if (!active) return@OnLayoutChangeListener
            if (r - l != or - ol || b - t != ob - ot ||
                (SystemUiNativePathGlass.hasToken(v) && !SystemUiNativePathGlass.hasLayer(v))
            ) {
                applyGeometry(v, this)
            }
        }
        val preDrawListener = ViewTreeObserver.OnPreDrawListener {
            val view = targetView ?: return@OnPreDrawListener true
            if (!active || !view.isAttachedToWindow) {
                detachPreDraw(view)
                return@OnPreDrawListener true
            }
            if (view.width > 0 && view.height > 0 && view.isShown) {
                applyGeometry(view, this)
                if (!SystemUiNativePathGlass.hasToken(view) || SystemUiNativePathGlass.hasLayer(view)) {
                    detachPreDraw(view)
                }
            }
            true
        }
        var targetView: View? = null

        val glasmioOutline = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val w = view.width.toFloat()
                val h = view.height.toFloat()
                if (w <= 0f || h <= 0f) return
                probe.setEmpty()
                runCatching { nativeOutline?.getOutline(view, probe) }
                // Preserve flat zero-radius outlines from updateExpandViewBlur (which also calls
                // RenderNode.setPosition and delegates outer rounding to DynamicIslandContentView).
                if (!probe.isEmpty && probe.radius == 0f) {
                    outline.set(probe)
                    return
                }
                val radius = readFittedRadius(view)
                if (radius <= 0f) {
                    if (!probe.isEmpty) outline.set(probe)
                    return
                }
                outline.setPath(
                    SystemUiGlassCurve.contour(w, h, radius, slider = false, glasmio = glasmio),
                )
            }
        }

        fun attachPreDraw(view: View) {
            if (preDrawAttached || !view.isAttachedToWindow) return
            targetView = view
            view.viewTreeObserver.addOnPreDrawListener(preDrawListener)
            preDrawAttached = true
        }

        fun detachPreDraw(view: View) {
            if (!preDrawAttached) return
            runCatching {
                val observer = view.viewTreeObserver
                if (observer.isAlive) observer.removeOnPreDrawListener(preDrawListener)
            }
            preDrawAttached = false
        }

        fun readFittedRadius(view: View): Float {
            val w = view.width.toFloat()
            val h = view.height.toFloat()
            if (w <= 0f || h <= 0f) return 0f
            val nativeRadius = readNativeRadius(view)
            if (!nativeRadius.isFinite() || nativeRadius <= 0f) return 0f
            return SystemUiMaterial.fittedRadius(w, h, nativeRadius)
        }

        fun readNativeRadius(view: View): Float {
            if (radiusResId != 0) {
                val dimen = runCatching { view.resources.getDimension(radiusResId) }.getOrDefault(0f)
                if (dimen.isFinite() && dimen > 0f) return dimen
            }
            probe.setEmpty()
            runCatching { nativeOutline?.getOutline(view, probe) }
            if (!probe.isEmpty && probe.radius.isFinite() && probe.radius > 0f) return probe.radius
            return 0f
        }
    }

    private val surfaces = WeakHashMap<View, Surface>()

    fun install(loader: ClassLoader, context: Context) {
        if (hooks.containsKey(loader)) return
        val handles = mutableListOf<XC_MethodHook.Unhook>()
        hooks[loader] = handles
        val radius = context.resources.getIdentifier("island_radius", "dimen", context.packageName)

        // 1. Expanded view background / native MiGlass upgrade (`expandedView` & `fakeExpandedView`).
        runCatching {
            val base = loader.loadClass("miui.systemui.dynamicisland.window.content.DynamicIslandBaseContentView")
            val update = SystemUiMemberContract.unique(
                base,
                "updateBackgroundBg",
                Void.TYPE,
                View::class.java,
                Boolean::class.javaPrimitiveType!!,
            )
            val expanded = SystemUiMemberContract.unique(base, "getExpandedView", ViewGroup::class.java)
            val replica = SystemUiMemberContract.unique(base, "getFakeExpandedView", ViewGroup::class.java)
            handles += XposedBridge.hookMethod(update, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.hasThrowable() || Looper.myLooper() !== Looper.getMainLooper()) return
                    val view = p.args[0] as? ViewGroup ?: return
                    if (expanded.invoke(p.thisObject) !== view && replica.invoke(p.thisObject) !== view) return
                    val surface = surfaces.getOrPut(view) {
                        view.addOnAttachStateChangeListener(this@SystemUiIslandExpanded)
                        Surface(loader, radius)
                    }
                    // Capture the fresh native outline installed by updateBackgroundBg.
                    if (view.outlineProvider !== surface.glasmioOutline) {
                        surface.nativeOutline = view.outlineProvider
                    }
                    sync(view, surface)
                }
            })

            // Keep NativePathGlass synced when DynamicIslandContentView.updateExpandViewBlur resets outline.
            runCatching {
                val contentCls = loader.loadClass("miui.systemui.dynamicisland.window.content.DynamicIslandContentView")
                val updateBlur = SystemUiMemberContract.unique(
                    contentCls,
                    "updateExpandViewBlur",
                    Void.TYPE,
                    Int::class.javaPrimitiveType!!,
                )
                handles += XposedBridge.hookMethod(updateBlur, object : XC_MethodHook() {
                    override fun afterHookedMethod(p: MethodHookParam) {
                        if (p.hasThrowable() || Looper.myLooper() !== Looper.getMainLooper()) return
                        val view = runCatching { expanded.invoke(p.thisObject) as? View }.getOrNull() ?: return
                        val surface = surfaces[view] ?: return
                        if (surface.active && SystemUiNativePathGlass.hasToken(view)) {
                            applyGeometry(view, surface)
                        }
                    }
                })
            }
        }.onFailure { SystemUiGlass.diagnostic("expanded island unavailable: ${it.message}") }

        // 2. Outer container clip outlines (`DynamicIslandContentView` / `DynamicIslandContentFakeView`).
        // These container FrameLayouts have no MiGlass pass; replacing their circular Outline.setRoundRect
        // with Glasmio G2 eliminates the circular outer clip that previously overrode the expanded card.
        val containerOutlineClasses = listOf(
            "miui.systemui.dynamicisland.anim.ui.animator.IslandPropertyUpdater\$updateContainer\$1",
            "miui.systemui.dynamicisland.anim.ui.animator.FakeViewAnimator\$updateFakeViewState\$1",
            "miui.systemui.dynamicisland.anim.ui.animator.FakeViewAnimator\$updateFakeViewStateForAppAnim\$1",
            "miui.systemui.dynamicisland.window.content.DynamicIslandContentFakeView\$updateOutline\$1",
        )
        var containerCount = 0
        for (className in containerOutlineClasses) {
            runCatching {
                val cls = Class.forName(className, false, loader)
                val getOutline = cls.getDeclaredMethod("getOutline", View::class.java, Outline::class.java)
                handles += XposedBridge.hookMethod(getOutline, object : XC_MethodHook() {
                    override fun afterHookedMethod(p: MethodHookParam) {
                        if (p.hasThrowable() || Looper.myLooper() !== Looper.getMainLooper()) return
                        val config = SystemUiGlass.config ?: return
                        if (!config.enabled || !config.systemUiShadeContinuousCorners) return
                        val outline = p.args[1] as? Outline ?: return
                        if (outline.isEmpty || !outline.getRect(clipRect) || clipRect.isEmpty) return
                        val rawRadius = outline.radius
                        if (!rawRadius.isFinite() || rawRadius <= 0f) return
                        val w = clipRect.width().toFloat()
                        val h = clipRect.height().toFloat()
                        if (w <= 0f || h <= 0f) return
                        // Collapsed pill / full semicircle ends already have continuous curvature.
                        if (rawRadius >= minOf(w, h) * 0.5f - 0.5f) return
                        val fitted = SystemUiMaterial.fittedRadius(w, h, rawRadius)
                        if (fitted <= 0f) return
                        val path = SystemUiGlassCurve.contour(
                            w,
                            h,
                            fitted,
                            slider = false,
                            glasmio = config.systemUiGlasmioCurve,
                        )
                        path.offset(clipRect.left.toFloat(), clipRect.top.toFloat())
                        val alpha = outline.alpha
                        outline.setPath(path)
                        outline.alpha = alpha
                    }
                })
                containerCount++
            }
        }
        if (containerCount > 0) {
            SystemUiGlass.diagnostic("expanded island container outline hooks installed ($containerCount)")
        }
    }

    // Native material mode never swaps out HyperOS 4's backdrop renderer.
    fun active(view: View) = false

    private fun applyGeometry(view: View, surface: Surface) {
        val radius = surface.readFittedRadius(view)
        if (SystemUiNativePathGlass.hasToken(view)) {
            if (radius > 0f && view.isAttachedToWindow && view.isShown && view.width > 0 && view.height > 0) {
                runCatching { SystemUiNativePathGlass.update(view, radiusOverride = radius) }
            }
            if (SystemUiNativePathGlass.hasLayer(view)) {
                // PATH_MODE is active (MiViewBlurMode=0); safe to clip children with Glasmio path.
                if (view.outlineProvider !== surface.glasmioOutline) {
                    if (view.outlineProvider != null) surface.nativeOutline = view.outlineProvider
                    view.outlineProvider = surface.glasmioOutline
                }
                view.clipToOutline = true
                view.invalidateOutline()
            } else {
                // Keep rectangular outline while BACKGROUND_MODE=1 is active so MiGlass never degrades
                // to flat matte blur, and retry on the next pre-draw once the view is visible/laid out.
                if (view.outlineProvider === surface.glasmioOutline && surface.nativeOutline != null) {
                    view.outlineProvider = surface.nativeOutline
                    view.invalidateOutline()
                }
                surface.attachPreDraw(view)
            }
            return
        }

        // Classic blur (no MiGlass token) or solid fallback:
        // Never publish a non-rectangular path outline while HWUI rectangular blur is active.
        if (SystemUiNativePathGlass.isRectangularNativeBlur(view)) {
            if (view.outlineProvider === surface.glasmioOutline && surface.nativeOutline != null) {
                view.outlineProvider = surface.nativeOutline
                view.invalidateOutline()
            }
            SystemUiNativeCorners.update(view)
        } else {
            if (view.outlineProvider !== surface.glasmioOutline) {
                if (view.outlineProvider != null) surface.nativeOutline = view.outlineProvider
                view.outlineProvider = surface.glasmioOutline
            }
            view.clipToOutline = true
            view.invalidateOutline()
        }
    }

    private fun sync(
        view: View,
        surface: Surface,
        enabled: Boolean = view.isAttachedToWindow &&
            SystemUiGlass.config?.let { it.enabled && it.systemUiShadeContinuousCorners } == true,
    ) {
        val config = SystemUiGlass.config
        if (enabled) {
            if (!surface.active) {
                if (view.outlineProvider !== surface.glasmioOutline) {
                    surface.nativeOutline = view.outlineProvider
                }
                surface.nativeClip = view.clipToOutline
                surface.active = true
            }
            if (!surface.attached) {
                view.addOnLayoutChangeListener(surface.layoutListener)
                surface.attached = true
            }
            surface.glasmio = config?.systemUiGlasmioCurve ?: true
            applyGeometry(view, surface)
            if (view is ViewGroup) {
                SystemUiMediaCoverCorners.bindIslandRoot(view)
            }
        } else if (surface.active) {
            surface.active = false
            surface.detachPreDraw(view)
            if (surface.attached) {
                view.removeOnLayoutChangeListener(surface.layoutListener)
                surface.attached = false
            }
            if (view.outlineProvider === surface.glasmioOutline) {
                view.outlineProvider = surface.nativeOutline
            }
            view.clipToOutline = surface.nativeClip
            runCatching { SystemUiNativePathGlass.clear(view) }
            runCatching { SystemUiNativeCorners.clear(view) }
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
        hooks.remove(loader)?.forEach { it.unhook() }
        surfaces.keys.toList().forEach { v ->
            val entry = surfaces[v] ?: return@forEach
            if (entry.loader !== loader) return@forEach
            v.removeOnAttachStateChangeListener(this)
            sync(v, entry, false)
            surfaces.remove(v)
        }
    }
}
