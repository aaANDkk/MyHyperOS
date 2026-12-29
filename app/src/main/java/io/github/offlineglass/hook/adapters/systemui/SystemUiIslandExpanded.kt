package io.github.offlineglass.hook.adapters.systemui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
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
 * (`expandedView` and `fakeExpandedView`) while preserving HyperOS 4's native `MiGlass`
 * liquid-glass material AND native rounded `MiShadow` on `DynamicIslandContentView`.
 *
 * Note: `DynamicIslandContentView` owns `MiShadowUtils.setMiShadow(...)` and MUST keep its native
 * `Outline.setRoundRect(..., island_radius)` so `MiShadow` does not punch a 90° square shadow
 * cutout (which happens whenever `Outline.setPath` sets `radius == 0`). Because `RoundRect(r)`
 * encloses `Glasmio(r)` everywhere without clipping a single pixel of the G2 shoulder, the inner
 * `expandedView` cleanly renders the exact Glasmio G2 curve via `MiDrawGlassPath` + `clipPath`.
 */
internal object SystemUiIslandExpanded : View.OnAttachStateChangeListener {
    private val main = Handler(Looper.getMainLooper())
    private val hooks = mutableMapOf<ClassLoader, MutableList<XC_MethodHook.Unhook>>()

    private class Surface(val loader: ClassLoader, val radiusResId: Int) {
        var nativeOutline: ViewOutlineProvider? = null
        var nativeClip: Boolean = false
        var attached = false
        var preDrawAttached = false
        var attachedObserver: ViewTreeObserver? = null
        var active = false
        var glasmio = true
        val probe = Outline()
        val layoutListener = View.OnLayoutChangeListener { v, l, t, r, b, ol, ot, or, ob ->
            if (!active) return@OnLayoutChangeListener
            if (r - l != or - ol || b - t != ob - ot ||
                (SystemUiNativePathGlass.hasToken(v) && !SystemUiNativePathGlass.isInjected(v))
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
                if (SystemUiNativePathGlass.hasToken(view)) {
                    if (SystemUiNativePathGlass.isInjected(view) &&
                        !SystemUiNativePathGlass.isRectangularNativeBlur(view) &&
                        view.alpha > 0.01f
                    ) {
                        detachPreDraw(view)
                    } else if (SystemUiNativePathGlass.hasReadyLayer(view) &&
                        !SystemUiNativePathGlass.isInjected(view) &&
                        view.alpha > 0.01f
                    ) {
                        // Host RenderNode skipped beginRecording while alpha was 0; force re-record now.
                        SystemUiNativePathGlass.forceHostRerecord(view)
                    }
                } else {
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
                // Invoke nativeOutline first so updateExpandViewBlur$1$1 can still sync
                // RenderNode.setPosition, then clip to the exact Glasmio G2 contour with zero shadow alpha.
                probe.setEmpty()
                runCatching { nativeOutline?.getOutline(view, probe) }
                val radius = readFittedRadius(view)
                if (radius <= 0f) {
                    if (!probe.isEmpty) outline.set(probe)
                    return
                }
                outline.setPath(
                    SystemUiGlassCurve.contour(w, h, radius, slider = false, glasmio = glasmio),
                )
                outline.alpha = 0f
            }
        }

        fun attachPreDraw(view: View) {
            if (!view.isAttachedToWindow) return
            val observer = view.viewTreeObserver
            if (preDrawAttached && attachedObserver === observer && observer.isAlive) return
            detachPreDraw(view)
            targetView = view
            observer.addOnPreDrawListener(preDrawListener)
            attachedObserver = observer
            preDrawAttached = true
        }

        fun detachPreDraw(view: View) {
            if (!preDrawAttached) return
            runCatching {
                val prev = attachedObserver
                if (prev != null && prev.isAlive) prev.removeOnPreDrawListener(preDrawListener)
                val current = view.viewTreeObserver
                if (current !== prev && current.isAlive) current.removeOnPreDrawListener(preDrawListener)
            }
            attachedObserver = null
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
                    if (view.outlineProvider !== surface.glasmioOutline) {
                        surface.nativeOutline = view.outlineProvider
                    }
                    sync(view, surface)
                }
            })

            // Keep NativePathGlass synced when DynamicIslandContentView.updateExpandViewBlur updates outline.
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
                        if (surface.active) {
                            applyGeometry(view, surface)
                        }
                    }
                })
            }

            // Hook DynamicIslandExpandedView lifecycle methods (REAL package: miui.systemui.dynamicisland.view)
            // so rapid two-island switches that toggle visibility or swap fakeExpandedView -> expandedView
            // always re-arm PATH_MODE + host RenderNode display list recording without turning transparent.
            runCatching {
                val expandedCls = loader.loadClass("miui.systemui.dynamicisland.view.DynamicIslandExpandedView")
                val rearmHook = object : XC_MethodHook() {
                    override fun afterHookedMethod(p: MethodHookParam) {
                        if (p.hasThrowable() || Looper.myLooper() !== Looper.getMainLooper()) return
                        val view = p.thisObject as? View ?: return
                        val surface = surfaces[view] ?: return
                        if (!surface.active) return
                        SystemUiNativePathGlass.markDirty(view)
                        surface.attachPreDraw(view)
                        if (view.isShown && view.width > 0 && view.height > 0) {
                            applyGeometry(view, surface)
                        }
                    }
                }
                runCatching {
                    val onVis = expandedCls.getDeclaredMethod(
                        "onVisibilityChanged",
                        View::class.java,
                        Int::class.javaPrimitiveType!!,
                    ).apply { isAccessible = true }
                    handles += XposedBridge.hookMethod(onVis, object : XC_MethodHook() {
                        override fun afterHookedMethod(p: MethodHookParam) {
                            if (p.hasThrowable() || Looper.myLooper() !== Looper.getMainLooper()) return
                            val view = p.thisObject as? View ?: return
                            val surface = surfaces[view] ?: return
                            if (!surface.active) return
                            if (p.args[1] == View.VISIBLE || view.isShown) {
                                SystemUiNativePathGlass.markDirty(view)
                                SystemUiNativePathGlass.forceHostRerecord(view)
                                surface.attachPreDraw(view)
                                view.invalidate()
                            }
                        }
                    })
                }
                expandedCls.declaredMethods.forEach { m ->
                    val n = m.name
                    if (n.startsWith("syncInterruptAnimWithSwitchFromFakeToReal") ||
                        n.startsWith("detachFromInterruptedAnimWithSync") ||
                        n.startsWith("setContentView")
                    ) {
                        m.isAccessible = true
                        handles += XposedBridge.hookMethod(m, rearmHook)
                    }
                }
            }

            // Re-verify all active expanded island views when state changes or animation ends/cancels
            // (expandedChangedAnimation$3/$4 overwrite outlineProvider and rapid switches can finish
            // animating after visibility settled).
            runCatching {
                val stateType = loader.loadClass("miui.systemui.dynamicisland.event.DynamicIslandState")
                val setState = SystemUiMemberContract.unique(base, "setState", Void.TYPE, stateType)
                handles += XposedBridge.hookMethod(setState, object : XC_MethodHook() {
                    override fun afterHookedMethod(p: MethodHookParam) {
                        if (p.hasThrowable() || Looper.myLooper() !== Looper.getMainLooper()) return
                        val view = runCatching { expanded.invoke(p.thisObject) as? View }.getOrNull() ?: return
                        val surface = surfaces[view] ?: return
                        if (!surface.active) return
                        SystemUiNativePathGlass.markDirty(view)
                        surface.attachPreDraw(view)
                        if (view.isShown && view.width > 0 && view.height > 0) {
                            SystemUiNativePathGlass.forceHostRerecord(view)
                        }
                    }
                })
            }
            runCatching {
                val delegateCls = loader.loadClass("miui.systemui.dynamicisland.anim.DynamicIslandAnimationDelegate")
                val setAnimating = SystemUiMemberContract.unique(
                    delegateCls,
                    "setAnimating",
                    Void.TYPE,
                    Boolean::class.javaPrimitiveType!!,
                )
                handles += XposedBridge.hookMethod(setAnimating, object : XC_MethodHook() {
                    override fun afterHookedMethod(p: MethodHookParam) {
                        if (p.hasThrowable() || Looper.myLooper() !== Looper.getMainLooper()) return
                        if (p.args[0] != false) return
                        surfaces.forEach { (view, surface) ->
                            if (surface.active && view.isAttachedToWindow && view.isShown) {
                                SystemUiNativePathGlass.markDirty(view)
                                surface.attachPreDraw(view)
                                if (!SystemUiNativePathGlass.isInjected(view)) {
                                    SystemUiNativePathGlass.forceHostRerecord(view)
                                } else {
                                    applyGeometry(view, surface)
                                }
                            }
                        }
                    }
                })
            }

            // Disable MiShadow's circular interior punchout (`isClip = true`) on DynamicIslandBaseContentView
            // so the shadow flows seamlessly from the inner Glasmio G2 shoulder without leaving a 2-3px
            // unshadowed bright crescent sliver between Circle(R) and Glasmio(R).
            runCatching {
                val shadowUtils = Class.forName("miuix.core.util.MiShadowUtils", false, loader)
                val f = Float::class.javaPrimitiveType!!
                val setMiShadow = shadowUtils.getDeclaredMethod(
                    "setMiShadow",
                    View::class.java,
                    Int::class.javaPrimitiveType!!,
                    f,
                    f,
                    f,
                    f,
                    Boolean::class.javaPrimitiveType!!,
                ).apply { isAccessible = true }
                handles += XposedBridge.hookMethod(setMiShadow, object : XC_MethodHook() {
                    override fun beforeHookedMethod(p: MethodHookParam) {
                        val config = SystemUiGlass.config ?: return
                        if (!config.enabled || !config.systemUiShadeContinuousCorners) return
                        if (p.args[6] == true && base.isInstance(p.args[0])) {
                            p.args[6] = false
                        }
                    }
                })
            }
        }.onFailure { SystemUiGlass.diagnostic("expanded island unavailable: ${it.message}") }
    }

    // Native material mode never swaps out HyperOS 4's backdrop renderer.
    fun active(view: View) = false

    fun isTracked(view: View): Boolean = surfaces.containsKey(view)

    private fun restoreNativeOutline(view: View, surface: Surface) {
        if (view.outlineProvider === surface.glasmioOutline && surface.nativeOutline != null) {
            view.outlineProvider = surface.nativeOutline
            view.invalidateOutline()
        }
    }

    /** Called right before HWUI enables rectangular blur (mode=1) so Path outline never drops blur. */
    fun onBeforeRectangularBlur(view: View) {
        val surface = surfaces[view] ?: return
        if (!surface.active) return
        restoreNativeOutline(view, surface)
    }

    /** Called immediately when PATH_MODE glass is dropped (e.g. island collapse) so next expand starts clean. */
    fun onNativeGlassDropped(view: View) {
        val surface = surfaces[view] ?: return
        restoreNativeOutline(view, surface)
    }

    /**
     * Called after setMiGlass / setMiViewBlurMode(1) so expanded island upgrades atomically
     * on the next onPreDraw (after updateBackgroundBg finishes setting mMaterialType + token).
     */
    fun onNativeGlassPending(view: View) {
        val surface = surfaces[view] ?: return
        if (!surface.active) return
        surface.attachPreDraw(view)
        if (view.isAttachedToWindow) view.invalidate()
    }

    /** Called after setMiGlass / setMiViewBlurMode(1) so expanded island upgrades cleanly without losing blur. */
    fun onNativeGlassStateChanged(view: View) {
        val surface = surfaces[view] ?: return
        if (!surface.active) return
        applyGeometry(view, surface)
    }

    private fun applyGeometry(view: View, surface: Surface) {
        val radius = surface.readFittedRadius(view)
        if (SystemUiNativePathGlass.hasToken(view)) {
            if (radius > 0f && view.isAttachedToWindow && view.isShown && view.width > 0 && view.height > 0) {
                runCatching {
                    SystemUiNativePathGlass.update(view, radiusOverride = radius, clipBoundsPath = true)
                }
            }
            // Strict invariant: NEVER apply a Path outline while mode=1 rectangular blur is active,
            // or while the view is hidden / not yet laid out (which caused 1st expand after song
            // change or lock/unlock to drop all blur!).
            if (SystemUiNativePathGlass.hasReadyLayer(view) &&
                !SystemUiNativePathGlass.isRectangularNativeBlur(view) &&
                view.isAttachedToWindow && view.isShown && view.width > 0 && view.height > 0
            ) {
                if (view.outlineProvider !== surface.glasmioOutline) {
                    if (view.outlineProvider != null) surface.nativeOutline = view.outlineProvider
                    view.outlineProvider = surface.glasmioOutline
                }
                view.clipToOutline = true
                view.invalidateOutline()
            } else {
                restoreNativeOutline(view, surface)
                surface.attachPreDraw(view)
            }
            return
        }

        if (SystemUiNativePathGlass.isRectangularNativeBlur(view)) {
            restoreNativeOutline(view, surface)
            SystemUiNativeCorners.update(view)
            return
        }

        // Never pre-apply a Path outline before the view is laid out and shown, because HyperOS may
        // enable rectangular native blur right afterward and HWUI drops blur on Path outlines.
        if (!view.isAttachedToWindow || !view.isShown || view.width <= 0 || view.height <= 0) {
            restoreNativeOutline(view, surface)
            surface.attachPreDraw(view)
            return
        }

        if (view.outlineProvider !== surface.glasmioOutline) {
            if (view.outlineProvider != null) surface.nativeOutline = view.outlineProvider
            view.outlineProvider = surface.glasmioOutline
        }
        view.clipToOutline = true
        view.invalidateOutline()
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
