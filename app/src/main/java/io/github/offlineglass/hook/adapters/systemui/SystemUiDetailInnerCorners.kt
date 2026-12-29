package io.github.offlineglass.hook.adapters.systemui

import android.graphics.Outline
import android.graphics.Path
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewOutlineProvider
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.reflect.Field
import java.util.WeakHashMap

/**
 * Applies Glasmio G2 continuous-curvature corners to Control Center detail-panel inner views:
 *  1. Wi-Fi / Mobile Data / Bluetooth expanded card inner list rows (toggle rows & grouped/single
 *     selectable rows in `QSDetailContent`, via `ViewUtils$setCustomOutline$1.getOutline`).
 *  2. Wi-Fi / Mobile Data / Bluetooth bottom "More settings" button (`DetailPanelMoreButtonView`).
 *  3. Expanded Music card bottom device selector items (`本机` selected card, unselected device
 *     cards, and the scrolling `QSControlMiPlayDetailContent` clip container).
 *
 * 100% event-driven (layout / RecyclerView bind / material update) with zero per-frame hooks,
 * zero global View hooks, and zero heap allocations during `getOutline`.
 */
internal object SystemUiDetailInnerCorners {
    private const val PLUGIN = "miui.systemui.plugin"
    private val main = Handler(Looper.getMainLooper())
    private val reusablePath = Path()
    private val outlineViews = WeakHashMap<View, Boolean>()
    private val boundViews = WeakHashMap<View, Binding>()
    private val originalRadii = WeakHashMap<GradientDrawable, Float>()

    private var hostInstalled = false

    private class Binding(
        val dimenName: String,
        val fallbackDp: Float,
    ) {
        var nativeOutline: ViewOutlineProvider? = null
        var nativeClip: Boolean = false
        var active = false
        var cachedRadius = Float.NaN
        var cachedDensity = Float.NaN
        val provider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val w = view.width.toFloat()
                val h = view.height.toFloat()
                if (w <= 0f || h <= 0f) return
                val config = SystemUiGlass.config
                if (config?.enabled != true || !config.systemUiShadeContinuousCorners) {
                    nativeOutline?.getOutline(view, outline)
                    return
                }
                val base = resolveBaseRadius(view)
                if (base <= 0f) {
                    nativeOutline?.getOutline(view, outline)
                    return
                }
                val scale = (config.systemUiShadeCornerPercent / 100f).coerceIn(0f, 2f)
                val r = SystemUiMaterial.fittedRadius(w, h, base * scale)
                if (r <= 0f) {
                    nativeOutline?.getOutline(view, outline)
                    return
                }
                writeContour(reusablePath, w, h, r, r, config.systemUiGlasmioCurve)
                outline.setPath(reusablePath)
            }
        }

        private fun resolveBaseRadius(view: View): Float {
            val density = view.resources.displayMetrics.density
            if (cachedRadius.isFinite() && cachedRadius > 0f && cachedDensity == density) {
                return cachedRadius
            }
            val res = view.resources
            val id = res.getIdentifier(dimenName, "dimen", PLUGIN)
                .takeIf { it != 0 }
                ?: res.getIdentifier(dimenName, "dimen", view.context.packageName)
            val value = if (id != 0) runCatching { res.getDimension(id) }.getOrDefault(0f) else 0f
            val resolved = if (value.isFinite() && value > 0f) value else fallbackDp * density
            cachedRadius = resolved
            cachedDensity = density
            return resolved
        }
    }

    /** Host-side hook (`com.android.systemui`): Wi-Fi / Mobile Data / Bluetooth `QSDetailContent` rows. */
    fun installHost(loader: ClassLoader) {
        if (hostInstalled) return
        hostInstalled = true
        runCatching {
            val outlineCls = Class.forName(
                "com.android.systemui.util.ViewUtils\$setCustomOutline\$1",
                false,
                loader,
            )
            val fTL = outlineCls.getDeclaredField("\$topLeft").apply { isAccessible = true }
            val fTR = outlineCls.getDeclaredField("\$topRight").apply { isAccessible = true }
            val fBR = outlineCls.getDeclaredField("\$bottomRight").apply { isAccessible = true }
            val fBL = outlineCls.getDeclaredField("\$bottomLeft").apply { isAccessible = true }
            val getOutline = outlineCls.getDeclaredMethod("getOutline", View::class.java, Outline::class.java)
            XposedBridge.hookMethod(getOutline, object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    if (Looper.myLooper() !== Looper.getMainLooper()) return
                    val view = p.args[0] as? View ?: return
                    val outline = p.args[1] as? Outline ?: return
                    outlineViews[view] = true
                    val config = SystemUiGlass.config
                    if (config?.enabled != true || !config.systemUiShadeContinuousCorners) return
                    val w = view.width.toFloat()
                    val h = view.height.toFloat()
                    if (w <= 0f || h <= 0f) return
                    val topRaw = maxOf(fTL.getFloat(p.thisObject), fTR.getFloat(p.thisObject))
                    val bottomRaw = maxOf(fBL.getFloat(p.thisObject), fBR.getFloat(p.thisObject))
                    if (topRaw <= 0f && bottomRaw <= 0f) return
                    val scale = (config.systemUiShadeCornerPercent / 100f).coerceIn(0f, 2f)
                    var top = if (topRaw > 0f) SystemUiMaterial.fittedRadius(w, h, topRaw * scale) else 0f
                    var bottom = if (bottomRaw > 0f) SystemUiMaterial.fittedRadius(w, h, bottomRaw * scale) else 0f
                    if (top > 0f && bottom > 0f && top + bottom > h) {
                        val k = h / (top + bottom)
                        top *= k
                        bottom *= k
                    }
                    flattenDrawableCorners(view.background, flatten = true)
                    writeContour(reusablePath, w, h, top, bottom, config.systemUiGlasmioCurve)
                    outline.setPath(reusablePath)
                    p.result = null
                }
            })
            SystemUiGlass.diagnostic("QSDetailContent inner item Glasmio corners installed")
        }.onFailure {
            hostInstalled = false
            SystemUiGlass.diagnostic("QSDetailContent inner corners unavailable: ${it.message}")
        }
    }

    /** Plugin-side hooks (`miui.systemui.plugin`): More-settings button + Music expanded device selector. */
    fun installPlugin(loader: ClassLoader, handles: MutableList<XC_MethodHook.Unhook>) {
        // 1. Wi-Fi / Mobile Data / Bluetooth bottom "More settings" button (`DetailPanelMoreButtonView`).
        runCatching {
            val delegateCls = Class.forName(
                "miui.systemui.controlcenter.panel.secondary.detail.DetailPanelDelegate",
                false,
                loader,
            )
            val bindingField = delegateCls.getDeclaredField("binding").apply { isAccessible = true }
            val moreButtonField = bindingField.type.getDeclaredField("moreButton").apply { isAccessible = true }
            val updateRes = delegateCls.declaredMethods.firstOrNull {
                it.name == "updateResources" && it.parameterCount == 1 &&
                    it.parameterTypes[0] == Boolean::class.javaPrimitiveType
            }?.apply { isAccessible = true }
            if (updateRes != null) {
                handles += XposedBridge.hookMethod(updateRes, object : XC_MethodHook() {
                    override fun afterHookedMethod(p: MethodHookParam) {
                        if (p.hasThrowable()) return
                        val bindingObj = runCatching { bindingField.get(p.thisObject) }.getOrNull() ?: return
                        val button = runCatching { moreButtonField.get(bindingObj) as? View }.getOrNull() ?: return
                        bindView(button, "detail_panel_more_button_corner_radius", 16f)
                    }
                })
                SystemUiGlass.diagnostic("detail more_button Glasmio corners installed")
            }
        }.onFailure { SystemUiGlass.diagnostic("detail more_button corners unavailable: ${it.message}") }

        // 2. Music expanded card bottom device selector items (`QSControlMiPlayDetailContent$Adapter2`).
        runCatching {
            val adapterCls = Class.forName(
                "com.android.systemui.QSControlMiPlayDetailContent\$Adapter2",
                false,
                loader,
            )
            var itemViewField: Field? = null
            val onCreate = adapterCls.declaredMethods.firstOrNull {
                it.name == "onCreateViewHolder" && it.parameterCount == 2
            }?.apply { isAccessible = true }
            if (onCreate != null) {
                handles += XposedBridge.hookMethod(onCreate, object : XC_MethodHook() {
                    override fun afterHookedMethod(p: MethodHookParam) {
                        if (p.hasThrowable()) return
                        val holder = p.result ?: return
                        val field = itemViewField ?: resolveField(holder.javaClass, "itemView")?.also {
                            itemViewField = it
                        } ?: return
                        val itemView = runCatching { field.get(holder) as? View }.getOrNull() ?: return
                        bindView(itemView, "selector_qs_control_miplay_device_item_bg_radius", 20f)
                    }
                })
            }

            val extCls = Class.forName("com.android.systemui.MiPlayExtentionsKt", false, loader)
            val setBg = extCls.declaredMethods.firstOrNull {
                it.name == "setItemViewBlurAndBackground" && it.parameterCount == 2 &&
                    it.parameterTypes[0] == View::class.java &&
                    it.parameterTypes[1] == Boolean::class.javaPrimitiveType
            }?.apply { isAccessible = true }
            if (setBg != null) {
                handles += XposedBridge.hookMethod(setBg, object : XC_MethodHook() {
                    override fun afterHookedMethod(p: MethodHookParam) {
                        if (p.hasThrowable()) return
                        val itemView = p.args[0] as? View ?: return
                        bindView(itemView, "selector_qs_control_miplay_device_item_bg_radius", 20f)
                    }
                })
            }
            SystemUiGlass.diagnostic("MiPlay device selector item Glasmio corners installed")
        }.onFailure { SystemUiGlass.diagnostic("MiPlay device selector corners unavailable: ${it.message}") }

        // 3. Music expanded card scrolling container clip (`QSControlMiPlayDetailContent$onFinishInflate$1`).
        runCatching {
            val providerCls = Class.forName(
                "com.android.systemui.QSControlMiPlayDetailContent\$onFinishInflate\$1",
                false,
                loader,
            )
            val radiusField = providerCls.getDeclaredField("radius").apply { isAccessible = true }
            val getOutline = providerCls.getDeclaredMethod("getOutline", View::class.java, Outline::class.java)
            handles += XposedBridge.hookMethod(getOutline, object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    if (Looper.myLooper() !== Looper.getMainLooper()) return
                    val view = p.args[0] as? View ?: return
                    val outline = p.args[1] as? Outline ?: return
                    outlineViews[view] = true
                    val config = SystemUiGlass.config
                    if (config?.enabled != true || !config.systemUiShadeContinuousCorners) return
                    val w = view.width.toFloat()
                    val h = view.height.toFloat()
                    val raw = radiusField.getInt(p.thisObject).toFloat()
                    if (w <= 0f || h <= 0f || raw <= 0f) return
                    val scale = (config.systemUiShadeCornerPercent / 100f).coerceIn(0f, 2f)
                    val r = SystemUiMaterial.fittedRadius(w, h, raw * scale)
                    if (r <= 0f) return
                    writeContour(reusablePath, w, h, r, r, config.systemUiGlasmioCurve)
                    outline.setPath(reusablePath)
                    p.result = null
                }
            })
            SystemUiGlass.diagnostic("MiPlay detail container Glasmio clip installed")
        }.onFailure { SystemUiGlass.diagnostic("MiPlay detail container clip unavailable: ${it.message}") }
    }

    fun refresh() {
        if (Looper.myLooper() !== Looper.getMainLooper()) {
            main.post { refresh() }
            return
        }
        val active = SystemUiGlass.config?.let { it.enabled && it.systemUiShadeContinuousCorners } == true
        outlineViews.keys.toList().forEach { view ->
            if (!view.isAttachedToWindow) return@forEach
            flattenDrawableCorners(view.background, flatten = active)
            view.invalidateOutline()
            view.invalidate()
        }
        boundViews.entries.toList().forEach { (view, binding) ->
            apply(view, binding)
        }
    }

    fun forget(loader: ClassLoader) {
        boundViews.keys.removeAll { it.javaClass.classLoader === loader || !it.isAttachedToWindow }
        outlineViews.keys.removeAll { it.javaClass.classLoader === loader || !it.isAttachedToWindow }
    }

    fun bindMoreButton(view: View) {
        bindView(view, "detail_panel_more_button_corner_radius", 16f)
    }

    private fun bindView(view: View, dimenName: String, fallbackDp: Float) {
        val binding = boundViews.getOrPut(view) { Binding(dimenName, fallbackDp) }
        apply(view, binding)
    }

    private fun apply(view: View, binding: Binding) {
        val config = SystemUiGlass.config
        val enabled = config?.enabled == true && config.systemUiShadeContinuousCorners
        if (enabled) {
            if (!binding.active) {
                if (view.outlineProvider !== binding.provider) {
                    binding.nativeOutline = view.outlineProvider
                }
                binding.nativeClip = view.clipToOutline
                binding.active = true
            }
            if (view.outlineProvider !== binding.provider) {
                binding.nativeOutline = view.outlineProvider
                view.outlineProvider = binding.provider
            }
            if (!view.clipToOutline) view.clipToOutline = true
            flattenDrawableCorners(view.background, flatten = true)
            view.invalidateOutline()
            view.invalidate()
        } else if (binding.active) {
            binding.active = false
            if (view.outlineProvider === binding.provider) {
                view.outlineProvider = binding.nativeOutline
            }
            view.clipToOutline = binding.nativeClip
            flattenDrawableCorners(view.background, flatten = false)
            view.invalidateOutline()
            view.invalidate()
        }
    }

    private fun flattenDrawableCorners(drawable: Drawable?, flatten: Boolean) {
        drawable ?: return
        when (drawable) {
            is GradientDrawable -> flattenGradient(drawable, flatten)
            is StateListDrawable -> {
                val mutated = if (flatten) drawable.mutate() as? StateListDrawable ?: drawable else drawable
                for (i in 0 until mutated.stateCount) {
                    val child = mutated.getStateDrawable(i)
                    if (child is GradientDrawable) flattenGradient(child, flatten)
                }
            }
        }
    }

    private fun flattenGradient(gd: GradientDrawable, flatten: Boolean) {
        if (flatten) {
            val current = gd.cornerRadius
            if (current > 0f) {
                val mutated = gd.mutate() as? GradientDrawable ?: gd
                if (!originalRadii.containsKey(mutated)) originalRadii[mutated] = current
                mutated.cornerRadius = 0f
            }
        } else {
            val saved = originalRadii.remove(gd) ?: return
            gd.cornerRadius = saved
        }
    }

    private fun writeContour(out: Path, w: Float, h: Float, top: Float, bottom: Float, glasmio: Boolean) {
        if (glasmio) {
            SystemUiGlasmioCurve.setContour(out, w, h, top, bottom)
        } else {
            out.set(SystemUiGlassCurve.contour(w, h, top, bottom))
        }
    }

    private fun resolveField(type: Class<*>, name: String): Field? {
        var cur: Class<*>? = type
        while (cur != null) {
            runCatching { return cur.getDeclaredField(name).apply { isAccessible = true } }
            cur = cur.superclass
        }
        return null
    }
}
