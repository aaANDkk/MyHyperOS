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
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.WeakHashMap

/**
 * Applies Glasmio G2 continuous-curvature corners, crisp 1px edge antialiasing, and scaled
 * notification corner radius to custom-background focus notifications (such as HyperOS 4's black
 * flashlight focus card, `business = "miui_flashlight"`, `colorBg = "#1A1A1A"`).
 *
 * Root cause on HyperOS 4:
 *  - `FocusNotificationGlassCustomBgEffect.apply` and
 *    `BloomStrokeRenderEffectApplier$LayoutChangeListener.onLayoutChange` attach `bloom_stroke.sksl`
 *    directly onto `ExpandableNotificationRow` and store `BloomStrokeRenderEffectApplier$State`
 *    in `row.getTag(R.id.bloom_stroke_state)`.
 *  - Stock `bloom_stroke.sksl` has three defects relative to Glasmio G2 notifications:
 *      1. `finalAlpha = smoothstep(0.0, -min(edge, 25.0), -boxSdf * edge)` feathers alpha inward
 *         over ~5px, creating a fuzzy halo that makes the dark card look smaller and duller.
 *      2. Its `polyFit` and hardcoded `axisMix = vec2(0.0)` differ by 4–7px at the corner shoulder
 *         from `GlasmioCorner` and snap abruptly to a circle when the radius nears `height / 2`.
 *      3. `uGeoPxSize.z` uses unscaled `row.getMaxRadius()` instead of following the module's
 *         `systemUiNotificationCornerPercent`.
 *  - By reading `State.shader` directly from `row.getTag(bloom_stroke_state)` inside `apply()` and
 *    `onLayoutChange()`, we avoid hooking `RuntimeShader` globally (zero overhead on other shaders),
 *    upgrade `State.shader` once per row to a Glasmio-patched `bloom_stroke.sksl` preserving 100%
 *    of HyperOS 4's native directional bloom lighting, and keep `uGeoPxSize.z` cleanly scaled.
 */
internal object SystemUiFocusNotificationCorners {
    private const val FLASHLIGHT = "miui_flashlight"
    private const val PLUGIN = "miui.systemui.plugin"
    private const val SYSTEM_UI = "com.android.systemui"
    private const val VIEW_EFFECT_PKG = "com.android.systemui.statusbar.notification.style.vieweffect"

    private const val STOCK_POLY =
        "float polyFit = (((( -0.7391197269 * axisRatio + 2.4034927648 ) * axisRatio - 2.4907319173 ) * axisRatio + 0.4768708960 ) * axisRatio + 0.4747847594);"
    private const val GLASMIO_POLY =
        "float polyFit = (((( -0.926054 * axisRatio + 3.15601 ) * axisRatio - 3.64122 ) * axisRatio + 1.26803 ) * axisRatio + 0.268531);"

    private const val STOCK_SDF_CALL =
        "vec3 sdfResult = isCircle ? vec3(box(abs(p), b, r)) : supercircle_sdf(abs(p), b, r, vec2(0.0, 0.0));"
    private const val GLASMIO_SDF_CALL =
        "float safeR = max(r, 0.001);\n" +
            "    vec2 axisMix = clamp(vec2(2.89155704) * (vec2(1.0) - min(vec2(1.52866495), b / safeR) / 1.52866495), vec2(0.0), vec2(1.0));\n" +
            "    vec3 sdfResult = isCircle ? vec3(box(abs(p), b, r)) : supercircle_sdf(abs(p), b, r, axisMix);"

    private const val STOCK_ALPHA =
        "half finalAlpha = smoothstep(-0., -min(edge, 25.), -boxSdf * edge);"
    private const val CRISP_ALPHA =
        "half finalAlpha = smoothstep(half(0.0), -min(edge, half(14.0)), -boxSdf * edge);"

    private val main = Handler(Looper.getMainLooper())
    private val bloomRows = WeakHashMap<View, BloomEntry>()
    private val normalCustomRows = WeakHashMap<View, Boolean>()
    private val boundViews = WeakHashMap<View, CornerBinding>()

    private var hostInstalled = false
    private var bloomTagId = 0
    private var stateClass: Class<*>? = null
    private var shaderField: Field? = null
    private var getMaxRadiusMethod: Method? = null
    @Volatile private var patchedBloomSource: String? = null
    @Volatile private var patchAttempted = false

    private class BloomEntry(
        val stateObj: Any,
        val originalShader: RuntimeShader,
        var glasmioShader: RuntimeShader? = null,
        var usingGlasmio: Boolean = false,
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
     * Host-side hook in `com.android.systemui`: intercepts `FocusNotificationGlassCustomBgEffect.apply`
     * and `BloomStrokeRenderEffectApplier$LayoutChangeListener.onLayoutChange` directly, mutating
     * `State.shader` in-place with zero global `RuntimeShader` hooks.
     */
    fun installHost(loader: ClassLoader, rowClass: Class<*>) {
        if (hostInstalled) return
        hostInstalled = true
        runCatching {
            val sCls = Class.forName("$VIEW_EFFECT_PKG.BloomStrokeRenderEffectApplier\$State", false, loader)
            val sField = sCls.getDeclaredField("shader").apply { isAccessible = true }
            stateClass = sCls
            shaderField = sField
            getMaxRadiusMethod = runCatching {
                rowClass.getMethod("getMaxRadius").apply { isAccessible = true }
            }.getOrNull()

            var hookedCount = 0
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
                        override fun afterHookedMethod(p: MethodHookParam) {
                            if (p.hasThrowable()) return
                            val row = p.args.getOrNull(0) as? View ?: return
                            if (!rowClass.isInstance(row)) return
                            normalCustomRows.remove(row)
                            val ctx = p.args.getOrNull(1) as? Context ?: row.context
                            syncBloomRow(row, ctx)
                        }
                    })
                    hookedCount++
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
                        override fun afterHookedMethod(p: MethodHookParam) {
                            if (p.hasThrowable()) return
                            val row = p.args.getOrNull(0) as? View ?: return
                            if (!rowClass.isInstance(row)) return
                            syncBloomRow(row, row.context)
                        }
                    })
                    hookedCount++
                }
            }

            // 3. Non-glass fallback (`FocusNotificationNormalCustomBgEffect`): clip via row's Glasmio outline.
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
                            bloomRows.remove(row)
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

            if (hookedCount > 0) {
                SystemUiGlass.diagnostic("focus bloom_stroke direct state hook installed ($hookedCount)")
            }
        }.onFailure {
            SystemUiGlass.diagnostic("focus custom-bg host hook unavailable: ${it.message}")
        }
    }

    private fun resolveBloomTagId(ctx: Context): Int {
        if (bloomTagId != 0) return bloomTagId
        val id = ctx.resources.getIdentifier("bloom_stroke_state", "id", SYSTEM_UI)
        if (id != 0) bloomTagId = id
        return id
    }

    private fun resolvePatchedSource(ctx: Context): String? {
        if (patchAttempted) return patchedBloomSource
        patchAttempted = true
        val res = ctx.resources
        val rawId = res.getIdentifier("bloom_stroke", "raw", SYSTEM_UI)
            .takeIf { it != 0 }
            ?: res.getIdentifier("bloom_stroke_for_mtk", "raw", SYSTEM_UI)
        if (rawId == 0) return null
        val raw = runCatching {
            res.openRawResource(rawId).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull() ?: return null
        var patched = raw
        if (patched.contains(STOCK_POLY)) {
            patched = patched.replace(STOCK_POLY, GLASMIO_POLY)
        }
        if (patched.contains(STOCK_SDF_CALL)) {
            patched = patched.replace(STOCK_SDF_CALL, GLASMIO_SDF_CALL)
        }
        if (patched.contains(STOCK_ALPHA)) {
            patched = patched.replace(STOCK_ALPHA, CRISP_ALPHA)
        }
        if (patched == raw) return null
        // Pre-validate shader compilation once so we never crash on an unexpected ROM SkSL variant.
        return runCatching {
            RuntimeShader(patched)
            patchedBloomSource = patched
            patched
        }.onFailure {
            SystemUiGlass.diagnostic("glasmio bloom_stroke compile failed: ${it.message}")
        }.getOrNull()
    }

    private fun buildGlasmioBloomShader(ctx: Context): RuntimeShader? {
        val source = resolvePatchedSource(ctx) ?: return null
        return runCatching {
            RuntimeShader(source).apply {
                setFloatUniform("uGeoPxPos", 0f, 0f)
                setFloatUniform("uShapeEdgePow", 3.0f)
                setFloatUniform("uColorPow", 1.2f)
                setFloatUniform("uColorAdd", 0f)
                setFloatUniform("uAlpha", 1.0f)
                setFloatUniform("uShapeEdgePx", 24.0f)
                setFloatUniform("uDarker", 0f)
                setFloatUniform("uDarkerRange", 0.4f, 0.5f)
                setFloatUniform("uScale", 1.0f, 1.0f)
                setFloatUniform("uRotationTrig", 1.0f, 0f)
                setFloatUniform("uDirectionalLightDirection", -0.6f, 0.7f, -0.05f)
                setFloatUniform("uDirectionalLightIntensity", 1.8f)
                setFloatUniform("uDirectionalLightOppositeIntensity", 1.2f)
                setFloatUniform("uDirectionalLightAngleRange", 0.7f)
                setFloatUniform("uDirectionalLightMinLight", -0.5f)
                setFloatUniform("uDirectionalLightLightWidth", 8.0f)
            }
        }.getOrNull()
    }

    private fun readRawMaxRadius(row: View): Float {
        val fromRow = runCatching { getMaxRadiusMethod?.invoke(row) as? Float }
            .getOrNull()?.takeIf { it.isFinite() && it > 0f }
        if (fromRow != null) return fromRow
        val id = row.resources.getIdentifier("notification_item_bg_radius", "dimen", SYSTEM_UI)
        return if (id != 0) runCatching { row.resources.getDimension(id) }.getOrDefault(0f) else 0f
    }

    private fun syncBloomRow(row: View, ctx: Context) {
        val sCls = stateClass ?: return
        val sField = shaderField ?: return
        val tagId = resolveBloomTagId(ctx)
        if (tagId == 0) return
        val stateObj = row.getTag(tagId) ?: return
        if (!sCls.isInstance(stateObj)) return
        val currentShader = runCatching { sField.get(stateObj) as? RuntimeShader }.getOrNull() ?: return

        val entry = bloomRows[row]?.takeIf { it.stateObj === stateObj } ?: BloomEntry(
            stateObj = stateObj,
            originalShader = currentShader,
        ).also { bloomRows[row] = it }

        val config = SystemUiGlass.config
        val active = config?.enabled == true && config.systemUiShadeContinuousCorners
        val wantGlasmio = active && config!!.systemUiGlasmioCurve

        val targetShader = if (wantGlasmio) {
            val upgraded = entry.glasmioShader ?: buildGlasmioBloomShader(ctx)?.also { entry.glasmioShader = it }
            if (upgraded != null) {
                entry.usingGlasmio = true
                upgraded
            } else {
                entry.usingGlasmio = false
                entry.originalShader
            }
        } else {
            entry.usingGlasmio = false
            entry.originalShader
        }

        val swapped = currentShader !== targetShader
        if (swapped) {
            runCatching { sField.set(stateObj, targetShader) }
        }

        val w = row.width.toFloat()
        val h = row.height.toFloat()
        if (w <= 0f || h <= 0f) return
        val rawR = readRawMaxRadius(row)
        if (!rawR.isFinite() || rawR <= 0f) return
        val radius = scaledBloomRadius(w, h, rawR)
        if (swapped || radius != rawR) {
            runCatching {
                targetShader.setFloatUniform("uGeoPxSize", w, h, radius)
                row.setRenderEffect(RenderEffect.createRuntimeShaderEffect(targetShader, "uBgColorTex"))
                row.invalidate()
            }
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
        bloomRows.keys.toList().forEach { row ->
            if (!row.isAttachedToWindow) return@forEach
            syncBloomRow(row, row.context)
            // Force reapply even when shader wasn't swapped (e.g., slider percent changed).
            val entry = bloomRows[row] ?: return@forEach
            val w = row.width.toFloat()
            val h = row.height.toFloat()
            val rawR = readRawMaxRadius(row)
            if (w > 0f && h > 0f && rawR > 0f) {
                val shader = if (entry.usingGlasmio) entry.glasmioShader ?: entry.originalShader else entry.originalShader
                val radius = scaledBloomRadius(w, h, rawR)
                runCatching {
                    shader.setFloatUniform("uGeoPxSize", w, h, radius)
                    row.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "uBgColorTex"))
                    row.invalidate()
                }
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
