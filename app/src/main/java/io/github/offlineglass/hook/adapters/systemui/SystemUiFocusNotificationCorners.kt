package io.github.offlineglass.hook.adapters.systemui

import android.content.Context
import android.graphics.Outline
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
 * the HyperOS 4 flashlight focus notification (`business = "miui_flashlight"`, `colorBg = "#1A1A1A"`)
 * across both rendering layers:
 *  1. SystemUI host (`FocusNotificationGlassCustomBgEffect` / `BloomStrokeRenderEffectApplier`):
 *     Feeds the exact scaled notification corner radius into `bloom_stroke.sksl`'s `uGeoPxSize.z`
 *     (`supercircle_sdf`) via an O(1) ThreadLocal-scoped hook on `ExpandableNotificationRow.getMaxRadius()`.
 *  2. Plugin focus view (`ModuleBackgroundViewHolder` / `ModuleTinyBackgroundViewHolder`):
 *     Clips `focus_container`, `focus_notify_bg_image` (which uses a `ColorDrawable` rather than
 *     a `GradientDrawable`), and any shape background drawable to the exact Glasmio G2 contour.
 *
 * Strictly event-driven on bind / effect apply / layout size change — zero per-frame hooks or polling.
 */
internal object SystemUiFocusNotificationCorners {
    private const val FLASHLIGHT = "miui_flashlight"
    private const val PLUGIN = "miui.systemui.plugin"
    private const val SYSTEM_UI = "com.android.systemui"
    private const val VIEW_EFFECT_PKG = "com.android.systemui.statusbar.notification.style.vieweffect"

    private val main = Handler(Looper.getMainLooper())
    private val bloomStrokeRow = ThreadLocal<View?>()
    private val customBgRows = WeakHashMap<View, Boolean>()
    private val boundViews = WeakHashMap<View, CornerBinding>()
    private var hostInstalled = false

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
     * Host-side hook in `com.android.systemui`: aligns `FocusNotificationGlassCustomBgEffect`
     * (`bloom_stroke.sksl` supercircle SDF) with the user's scaled notification corner radius.
     */
    fun installHost(loader: ClassLoader, rowClass: Class<*>) {
        if (hostInstalled) return
        hostInstalled = true
        runCatching {
            val getMaxRadius = rowClass.getMethod("getMaxRadius")
            require(getMaxRadius.returnType == Float::class.javaPrimitiveType)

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
                                bloomStrokeRow.set(row)
                                customBgRows[row] = true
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
                            if (rowClass.isInstance(view)) {
                                bloomStrokeRow.set(view)
                                customBgRows[view] = true
                            }
                        }

                        override fun afterHookedMethod(p: MethodHookParam) {
                            bloomStrokeRow.set(null)
                        }
                    })
                    scopeCount++
                }
            }

            if (scopeCount > 0) {
                XposedBridge.hookMethod(getMaxRadius, object : XC_MethodHook() {
                    override fun afterHookedMethod(p: MethodHookParam) {
                        val activeRow = bloomStrokeRow.get() ?: return
                        if (activeRow !== p.thisObject || p.hasThrowable()) return
                        val config = SystemUiGlass.config ?: return
                        if (!config.enabled || !config.systemUiShadeContinuousCorners) return
                        val raw = p.result as? Float ?: return
                        if (!raw.isFinite() || raw <= 0f) return
                        val scale = (config.systemUiNotificationCornerPercent / 100f).coerceIn(0f, 2f)
                        if (scale == 1f) return
                        val w = activeRow.width.toFloat()
                        val h = activeRow.height.toFloat()
                        p.result = if (w > 0f && h > 0f) {
                            SystemUiMaterial.fittedRadius(w, h, raw * scale)
                        } else {
                            raw * scale
                        }
                    }
                })
                SystemUiGlass.diagnostic("focus custom-bg bloom_stroke radius hook installed ($scopeCount)")
            }
        }.onFailure {
            SystemUiGlass.diagnostic("focus custom-bg host hook unavailable: ${it.message}")
        }
    }

    /** Plugin-side hook in `miui.systemui.plugin` for `miui_flashlight` focus notification views. */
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
        customBgRows.keys.toList().forEach { row ->
            if (row.isAttachedToWindow) {
                row.requestLayout()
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
        // 1. Direct background image view (`focus_notify_bg_image`), where `colorBg` ("#1A1A1A")
        //    is applied as a ColorDrawable (or ImageIcon / BitmapDrawable).
        val bgId = view.resources.getIdentifier("focus_notify_bg_image", "id", PLUGIN)
        val bgImage = if (bgId != 0) view.findViewById<View>(bgId) else null
        if (bgImage != null && bgImage !== view) {
            bindTarget(bgImage)
        }
        // 2. Module root view itself.
        bindTarget(view)
        // 3. Enclosing `focus_container` (which hosts both the background and foreground content).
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
            // If a stock shape drawable is present, zero its circular corners so they
            // never cut inside the Glasmio contour. Do NOT abort on ColorDrawable or null.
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
