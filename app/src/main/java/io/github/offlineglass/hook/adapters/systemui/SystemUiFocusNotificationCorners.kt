package io.github.offlineglass.hook.adapters.systemui

import android.content.Context
import android.graphics.Outline
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.service.notification.StatusBarNotification
import android.view.View
import android.view.ViewOutlineProvider
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.util.WeakHashMap

/**
 * Applies Glasmio G2 continuous-curvature corners and scaled notification corner radius to
 * custom-background focus notifications (such as HyperOS 4's black flashlight focus card,
 * `business = "miui_flashlight"`, `colorBg = "#1A1A1A"`).
 *
 * Root cause on HyperOS 4:
 *  - `FocusNotificationGlassCustomBgEffect.apply` and
 *    `BloomStrokeRenderEffectApplier$LayoutChangeListener.onLayoutChange` attach `bloom_stroke.sksl`
 *    (which renders a G2 supercircle SDF + specular rim highlight) to `ExpandableNotificationRow`
 *    and pass `row.getMaxRadius()` to `RuntimeShader.setFloatUniform("uGeoPxSize", w, h, r)`.
 *  - Because `getMaxRadius()` is a 7-instruction getter, ART AOT inlines it into both callers;
 *    hooking `RuntimeShader.setFloatUniform(String, float, float, float)` (a native JNI method that
 *    cannot be inlined) scoped via an O(1) ThreadLocal cleanly scales `uGeoPxSize.z` for every
 *    custom-background focus notification with zero overhead on unrelated shaders.
 *  - When `FocusNotificationNormalCustomBgEffect` runs (no `bloom_stroke.sksl`), enabling
 *    `row.clipToOutline` clips the row with `ExpandableOutlineView`'s Glasmio `getClipPath`.
 */
internal object SystemUiFocusNotificationCorners {
    private const val FLASHLIGHT = "miui_flashlight"
    private const val PLUGIN = "miui.systemui.plugin"
    private const val SYSTEM_UI = "com.android.systemui"
    private const val VIEW_EFFECT_PKG = "com.android.systemui.statusbar.notification.style.vieweffect"

    private val main = Handler(Looper.getMainLooper())
    private val bloomStrokeRow = ThreadLocal<View?>()
    private val bloomStates = WeakHashMap<View, BloomState>()
    private val normalCustomRows = WeakHashMap<View, Boolean>()
    private val boundViews = WeakHashMap<View, CornerBinding>()
    private var hostInstalled = false
    private var replayingShader = false

    private class BloomState(
        val shader: RuntimeShader,
        var width: Float,
        var height: Float,
        var rawRadius: Float,
    )

    private class CornerBinding(view: View) {
        var nativeOutline: ViewOutlineProvider? = view.outlineProvider
        var nativeClip: Boolean = view.clipToOutline
        var active = false
        var attached = false
        var glasmio = true
        var scale = 1f
        val probe = Outline()
        val layoutListener = View.OnLayoutChangeListener { v, l, t, r, b, ol, ot, or, ob ->
            if (active && (r - l != or - ol || b - t != ob - ot)) {
                v.invalidateOutline()
            }
        }
        val provider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                val width = v.width.toFloat()
                val height = v.height.toFloat()
                if (width <= 0f || height <= 0f) return
                val baseRadius = resolveBaseRadius(v)
                if (baseRadius <= 0f) {
                    nativeOutline?.getOutline(v, outline)
                    return
                }
                val fitted = SystemUiMaterial.fittedRadius(width, height, baseRadius * scale)
                outline.setPath(
                    SystemUiGlassCurve.contour(width, height, fitted, glasmio = glasmio),
                )
            }
        }

        private fun resolveBaseRadius(v: View): Float {
            probe.setEmpty()
            runCatching { nativeOutline?.getOutline(v, probe) }
            if (!probe.isEmpty && probe.radius.isFinite() && probe.radius > 0f) return probe.radius
            val res = v.resources
            for (pkg in listOf(PLUGIN, SYSTEM_UI, v.context.packageName)) {
                val id = res.getIdentifier("notification_item_bg_radius", "dimen", pkg)
                if (id != 0) {
                    val value = runCatching { res.getDimension(id) }.getOrDefault(0f)
                    if (value.isFinite() && value > 0f) return value
                }
            }
            return 0f
        }
    }

    /**
     * Host-side hook in `com.android.systemui`: intercepts `uGeoPxSize` on `bloom_stroke.sksl`
     * inside `FocusNotificationGlassCustomBgEffect` / `BloomStrokeRenderEffectApplier$LayoutChangeListener`
     * via the non-inlinable JNI `RuntimeShader.setFloatUniform(String, float, float, float)` method.
     */
    fun installHost(loader: ClassLoader, rowClass: Class<*>) {
        if (hostInstalled) return
        hostInstalled = true
        runCatching {
            var scopeCount = 0
            // 1. FocusNotificationGlassCustomBgEffect.apply(row, context)
            runCatching {
                val effectCls = Class.forName("$VIEW_EFFECT_PKG.FocusNotificationGlassCustomBgEffect", false, loader)
                val candidates = effectCls.declaredMethods.filter { m ->
                    m.name == "apply" && m.parameterCount == 2 &&
                        Context::class.java.isAssignableFrom(m.parameterTypes[1])
                }
                val applyMethod = (candidates.firstOrNull { it.parameterTypes[0] != Any::class.java }
                    ?: candidates.firstOrNull())?.apply { isAccessible = true }
                if (applyMethod != null) {
                    XposedBridge.hookMethod(applyMethod, object : XC_MethodHook() {
                        override fun beforeHookedMethod(p: MethodHookParam) {
                            val row = p.args.getOrNull(0) as? View ?: return
                            if (rowClass.isInstance(row)) {
                                normalCustomRows.remove(row)
                                bloomStrokeRow.set(row)
                            }
                        }

                        override fun afterHookedMethod(p: MethodHookParam) {
                            bloomStrokeRow.set(null)
                        }
                    })
                    scopeCount++
                }
            }

            // 2. BloomStrokeRenderEffectApplier$LayoutChangeListener.onLayoutChange(v, ...)
            runCatching {
                val listenerCls = Class.forName(
                    "$VIEW_EFFECT_PKG.BloomStrokeRenderEffectApplier\$LayoutChangeListener",
                    false,
                    loader,
                )
                val onLayoutChange = listenerCls.declaredMethods.firstOrNull {
                    it.name == "onLayoutChange" && it.parameterCount == 9
                }?.apply { isAccessible = true }
                if (onLayoutChange != null) {
                    XposedBridge.hookMethod(onLayoutChange, object : XC_MethodHook() {
                        override fun beforeHookedMethod(p: MethodHookParam) {
                            val view = p.args.getOrNull(0) as? View ?: return
                            if (rowClass.isInstance(view)) bloomStrokeRow.set(view)
                        }

                        override fun afterHookedMethod(p: MethodHookParam) {
                            bloomStrokeRow.set(null)
                        }
                    })
                    scopeCount++
                }
            }

            // 3. Intercept RuntimeShader.setFloatUniform("uGeoPxSize", w, h, r) — JNI, never inlined.
            if (scopeCount > 0) {
                val floatType = Float::class.javaPrimitiveType!!
                val setUniform3 = RuntimeShader::class.java.getMethod(
                    "setFloatUniform",
                    String::class.java,
                    floatType,
                    floatType,
                    floatType,
                )
                XposedBridge.hookMethod(setUniform3, object : XC_MethodHook() {
                    override fun beforeHookedMethod(p: MethodHookParam) {
                        if (replayingShader) return
                        val row = bloomStrokeRow.get() ?: return
                        if (p.args[0] != "uGeoPxSize") return
                        val shader = p.thisObject as? RuntimeShader ?: return
                        val w = p.args[1] as? Float ?: return
                        val h = p.args[2] as? Float ?: return
                        val rawR = p.args[3] as? Float ?: return
                        if (!w.isFinite() || !h.isFinite() || !rawR.isFinite() || w <= 0f || h <= 0f || rawR <= 0f) return
                        val state = bloomStates[row]
                        if (state != null && state.shader === shader) {
                            state.width = w
                            state.height = h
                            state.rawRadius = rawR
                        } else {
                            bloomStates[row] = BloomState(shader, w, h, rawR)
                        }
                        val scaled = scaledBloomRadius(w, h, rawR)
                        if (scaled != rawR) p.args[3] = scaled
                    }
                })
                SystemUiGlass.diagnostic("focus bloom_stroke uGeoPxSize hook installed ($scopeCount)")
            }

            // 4. Non-glass fallback (`FocusNotificationNormalCustomBgEffect`): clip via row's Glasmio outline.
            runCatching {
                val normalCls = Class.forName("$VIEW_EFFECT_PKG.FocusNotificationNormalCustomBgEffect", false, loader)
                val candidates = normalCls.declaredMethods.filter { m ->
                    m.name == "apply" && m.parameterCount == 2 &&
                        Context::class.java.isAssignableFrom(m.parameterTypes[1])
                }
                val applyMethod = (candidates.firstOrNull { it.parameterTypes[0] != Any::class.java }
                    ?: candidates.firstOrNull())?.apply { isAccessible = true }
                if (applyMethod != null) {
                    XposedBridge.hookMethod(applyMethod, object : XC_MethodHook() {
                        override fun afterHookedMethod(p: MethodHookParam) {
                            if (p.hasThrowable()) return
                            val row = p.args.getOrNull(0) as? View ?: return
                            if (!rowClass.isInstance(row)) return
                            bloomStates.remove(row)
                            normalCustomRows[row] = true
                            val config = SystemUiGlass.config
                            if (config?.enabled == true && config.systemUiShadeContinuousCorners) {
                                row.clipToOutline = true
                                row.invalidateOutline()
                            }
                        }
                    })
                }
            }
        }.onFailure {
            SystemUiGlass.diagnostic("focus custom-bg host hook unavailable: ${it.message}")
        }
    }

    private fun scaledBloomRadius(w: Float, h: Float, rawR: Float): Float {
        val config = SystemUiGlass.config ?: return rawR
        if (!config.enabled || !config.systemUiShadeContinuousCorners) return rawR
        val scale = (config.systemUiNotificationCornerPercent / 100f).coerceIn(0f, 2f)
        return SystemUiMaterial.fittedRadius(w, h, rawR * scale)
    }

    /** Plugin-side fallback hook in `miui.systemui.plugin` for `miui_flashlight` focus views. */
    fun install(loader: ClassLoader, handles: MutableList<XC_MethodHook.Unhook>) {
        for (className in listOf(
            "miui.systemui.notification.focus.moduleV3.ModuleBackgroundViewHolder",
            "miui.systemui.notification.focus.moduleV3.ModuleTinyBackgroundViewHolder",
        )) {
            runCatching {
                val holder = Class.forName(className, false, loader)
                val bind = holder.declaredMethods.firstOrNull {
                    it.name == "bind" &&
                        it.parameterCount == 2 &&
                        it.parameterTypes[1] == StatusBarNotification::class.java
                } ?: return@runCatching
                val getView = holder.getMethod("getView")
                handles += XposedBridge.hookMethod(bind, object : XC_MethodHook() {
                    override fun afterHookedMethod(p: MethodHookParam) {
                        if (p.hasThrowable()) return
                        val sbn = p.args[1] as? StatusBarNotification ?: return
                        if (!isFlashlight(sbn)) return
                        val view = runCatching { getView.invoke(p.thisObject) as? View }.getOrNull() ?: return
                        if (Looper.myLooper() == Looper.getMainLooper()) applyWithCard(view)
                        else main.post { applyWithCard(view) }
                    }
                })
            }.onFailure {
                SystemUiGlass.diagnostic("$className focus background unavailable: ${it.message}")
            }
        }
    }

    fun refresh() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { refresh() }
            return
        }
        boundViews.entries.toList().forEach { (view, binding) -> apply(view, binding) }
        bloomStates.entries.toList().forEach { (row, state) ->
            if (!row.isAttachedToWindow) return@forEach
            val w = if (row.width > 0) row.width.toFloat() else state.width
            val h = if (row.height > 0) row.height.toFloat() else state.height
            if (w <= 0f || h <= 0f) return@forEach
            val radius = scaledBloomRadius(w, h, state.rawRadius)
            runCatching {
                replayingShader = true
                try {
                    state.shader.setFloatUniform("uGeoPxSize", w, h, radius)
                } finally {
                    replayingShader = false
                }
                row.setRenderEffect(RenderEffect.createRuntimeShaderEffect(state.shader, "uBgColorTex"))
                row.invalidate()
            }
        }
        val normalActive = SystemUiGlass.config?.let { it.enabled && it.systemUiShadeContinuousCorners } == true
        normalCustomRows.keys.toList().forEach { row ->
            if (row.isAttachedToWindow) {
                row.clipToOutline = normalActive
                row.invalidateOutline()
                row.invalidate()
            }
        }
    }

    private fun isFlashlight(sbn: StatusBarNotification): Boolean {
        val param = sbn.notification?.extras?.getString("miui.focus.param") ?: return false
        return param.contains(FLASHLIGHT)
    }

    private fun applyWithCard(view: View) {
        val bgId = view.resources.getIdentifier("focus_notify_bg_image", "id", PLUGIN)
        val bgImage = if (bgId != 0) view.findViewById<View>(bgId) else null
        if (bgImage != null && bgImage !== view) {
            bindTarget(bgImage)
        }
        bindTarget(view)
        var parent = view.parent
        var depth = 0
        while (depth++ < 8) {
            val node = parent as? View ?: break
            val name = if (node.id == View.NO_ID) null
            else runCatching { node.resources.getResourceEntryName(node.id) }.getOrNull()
            if (name == "focus_container") {
                bindTarget(node)
                return
            }
            parent = node.parent
        }
    }

    private fun bindTarget(view: View) {
        val binding = boundViews.getOrPut(view) { CornerBinding(view) }
        apply(view, binding)
    }

    private fun apply(view: View, binding: CornerBinding) {
        val config = SystemUiGlass.config
        val enabled = config?.enabled == true && config.systemUiShadeContinuousCorners
        if (enabled) {
            val bg = view.background
            if (bg is GradientDrawable) {
                runCatching { (bg.mutate() as? GradientDrawable)?.setCornerRadius(0f) }
            }
            if (!binding.active) {
                if (view.outlineProvider !== binding.provider) {
                    binding.nativeOutline = view.outlineProvider
                }
                binding.nativeClip = view.clipToOutline
                binding.active = true
            }
            if (!binding.attached) {
                view.addOnLayoutChangeListener(binding.layoutListener)
                binding.attached = true
            }
            binding.glasmio = config!!.systemUiGlasmioCurve
            binding.scale = (config.systemUiNotificationCornerPercent / 100f).coerceIn(0f, 2f)
            if (view.outlineProvider !== binding.provider) {
                binding.nativeOutline = view.outlineProvider
                view.outlineProvider = binding.provider
            }
            view.clipToOutline = true
            view.invalidateOutline()
            view.invalidate()
        } else if (binding.active) {
            binding.active = false
            if (binding.attached) {
                view.removeOnLayoutChangeListener(binding.layoutListener)
                binding.attached = false
            }
            if (view.outlineProvider === binding.provider) {
                view.outlineProvider = binding.nativeOutline
            }
            view.clipToOutline = binding.nativeClip
            view.invalidateOutline()
            view.invalidate()
        }
    }
}
