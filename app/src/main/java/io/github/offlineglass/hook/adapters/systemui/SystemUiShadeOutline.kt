package io.github.offlineglass.hook.adapters.systemui

import android.graphics.Outline
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.os.Looper
import android.view.View
import io.github.libxposed.api.XposedInterface
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.WeakHashMap

/** Publish the adjusted geometry after the vendor provider has updated animation bounds.
 * The provider itself remains an unscaled source for the glass and subsequent frames. */
internal object SystemUiShadeOutline {
    private class Binding(view: View, plate: View) {
        val host = WeakReference(view)
        val surface = WeakReference(plate)
        val rect = Rect()
        val output = Outline()
        val curveBounds = Rect()
        var curveRadius = Float.NaN
        private val animatedPath by lazy(LazyThreadSafetyMode.NONE) { Path() }
        fun publishGlasmio(top: Float, bottom: Float = top) {
            val alpha = output.alpha
            SystemUiGlasmioCurve.setContour(animatedPath, rect.width().toFloat(), rect.height().toFloat(), top, bottom)
            animatedPath.offset(rect.left.toFloat(), rect.top.toFloat())
            output.setPath(animatedPath)
            output.alpha = alpha
            curveRadius = Float.NaN
        }
        var glasmio = false
        var sliderCurve = false
        var preserveRadiusExtent = false
    }

    private val bindings = WeakHashMap<RenderNode, Binding>()
    private var getNode: Method? = null

    fun install() {
        runCatching {
            val getter = SystemUiMemberContract.unique(View::class.java, "getRenderNode", RenderNode::class.java)
            val publish = SystemUiMemberContract.unique(RenderNode::class.java, "setOutline",
                Boolean::class.javaPrimitiveType, Outline::class.java)
            XposedBridge.framework().hook(publish)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    if (bindings.isEmpty()) return@intercept chain.proceed()
                    val config = SystemUiGlass.config ?: return@intercept chain.proceed()
                    if (!config.enabled || Looper.myLooper() != Looper.getMainLooper()) return@intercept chain.proceed()
                    val binding = bindings[chain.thisObject] ?: return@intercept chain.proceed()
                    val surface = binding.surface.get() ?: return@intercept chain.proceed()
                    if (!config.lockEnabled && SystemUiGlass.modeFor(surface) == SystemUiScope.Mode.LOCKSCREEN_NOTIFICATION) {
                        return@intercept chain.proceed()
                    }
                    val host = binding.host.get() ?: return@intercept chain.proceed()
                    val source = chain.getArg(0) as? Outline ?: return@intercept chain.proceed()
                    if (SystemUiVolumePopup.publish(host, source, binding.output, binding.rect)) {
                        if (config.systemUiGlasmioCurve &&
                            (SystemUiNativePathGlass.hasLayer(surface) || !SystemUiNativePathGlass.isRectangularNativeBlur(surface))) {
                            binding.publishGlasmio(binding.output.radius)
                        }
                        return@intercept chain.proceed(arrayOf(binding.output))
                    }
                    if (!SystemUiGlass.isPlate(surface) || SystemUiGlass.isFill(surface) ||
                        (host !== surface && surface.parent !== host)) return@intercept chain.proceed()
                    if (host === surface && SystemUiHeadsUp.publishMiniWindowOutline(surface, source, binding.output, binding.rect)) {
                        if (config.systemUiGlasmioCurve) SystemUiGlass.launchShape(surface)?.let {
                            binding.publishGlasmio(it.topRadius, it.bottomRadius)
                        }
                        return@intercept chain.proceed(arrayOf(binding.output))
                    }
                    if (!source.getRect(binding.rect) || binding.rect.isEmpty) return@intercept chain.proceed()
                    if (host === surface && SystemUiGlass.preservesNativeRadius(surface) &&
                        host.width > 0 && host.height > 0 &&
                        binding.rect.left == 0 && binding.rect.top == 0 &&
                        (binding.rect.right != host.width || binding.rect.bottom != host.height)
                    ) {
                        binding.rect.set(0, 0, host.width, host.height)
                    }
                    // Notify NativePathGlass whenever native outline geometry changes.
                    SystemUiNativePathGlass.markDirty(surface)
                    // This is the size published by the notification-group animator,
                    // before the layer's corner radius is adjusted by the module.
                    if (host === surface && SystemUiGlass.isNotificationBackground(surface)) {
                        SystemUiGlass.publishNotificationOutline(surface, binding.rect.bottom, source.radius)
                    }
                    if (SystemUiGlass.isNativeSdfMorph(surface)) return@intercept chain.proceed()
                    // Never publish a non-rectangular path outline while HWUI's native
                    // rectangular blur/glass pass (BACKGROUND_MODE=1) is still active on
                    // the surface; doing so degrades HyperOS 4 MiGlass to plain blur.
                    val pathSafe = SystemUiNativePathGlass.hasLayer(surface) ||
                        !SystemUiNativePathGlass.isRectangularNativeBlur(surface)
                    val notificationSurface = host === surface && SystemUiGlass.isNotificationBackground(surface)
                    val continuousClip = (host.clipToOutline || notificationSurface) &&
                        config.systemUiShadeContinuousCorners && pathSafe && SystemUiGlass.usesPanelRadius(surface)
                    val wideRadius = SystemUiControlGeometry.nativeCardRadius(surface)
                    val originalRadius = wideRadius ?: source.radius
                    if (originalRadius <= 0f) return@intercept chain.proceed()
                    val scaled = SystemUiGlass.scaledCornerRadius(surface, originalRadius)
                    if (scaled == originalRadius && !continuousClip && wideRadius == null) return@intercept chain.proceed()
                    val r = SystemUiMaterial.fittedRadius(binding.rect.width().toFloat(), binding.rect.height().toFloat(),
                        scaled)
                    // Owned liquid plates already publish their fitted path. The native
                    // progress child keeps its independent partial bounds and leading radius.
                    if (continuousClip) {
                        val slider = SystemUiGlass.usesSliderCurve(surface)
                        val preserveRadiusExtent = SystemUiGlass.preservesNativeRadius(surface)
                        if (binding.curveBounds != binding.rect || binding.curveRadius != r || binding.sliderCurve != slider ||
                            binding.glasmio != config.systemUiGlasmioCurve || binding.preserveRadiusExtent != preserveRadiusExtent) {
                            val path = SystemUiGlassCurve.contour(binding.rect.width().toFloat(),
                                binding.rect.height().toFloat(), r, slider = slider,
                                preserveRadiusExtent = preserveRadiusExtent, glasmio = config.systemUiGlasmioCurve)
                            path.offset(binding.rect.left.toFloat(), binding.rect.top.toFloat())
                            binding.output.setPath(path)
                            binding.curveBounds.set(binding.rect)
                            binding.curveRadius = r
                            binding.glasmio = config.systemUiGlasmioCurve
                            binding.sliderCurve = slider
                            binding.preserveRadiusExtent = preserveRadiusExtent
                        }
                    } else {
                        binding.curveRadius = Float.NaN
                        binding.output.setRoundRect(binding.rect, r)
                    }
                    binding.output.alpha = source.alpha
                    chain.proceed(arrayOf(binding.output))
                }
            getNode = getter
        }.onFailure { SystemUiGlass.diagnostic("shade outline contract: ${it.message}") }
    }

    private class RowCurve {
        val bounds = RectF()
        val previous = RectF()
        val contour = Path()
        var top = Float.NaN
        var bottom = Float.NaN
        var glasmio = false
        var continuous = false
    }

    fun installRows(row: Class<*>, backgroundField: Field) {
        val clip = row.getMethod("getClipPath", Boolean::class.javaPrimitiveType)
        require(clip.returnType == Path::class.java)
        val owner = clip.declaringClass
        val radii = owner.getDeclaredField("mTmpCornerRadii").apply { require(type == FloatArray::class.java); isAccessible = true }
        val fixed = owner.getDeclaredField("mAlwaysRoundBothCorners").apply { require(type == java.lang.Boolean.TYPE); isAccessible = true }
        val curves = WeakHashMap<View, RowCurve>()
        XposedBridge.hookMethod(clip, object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) {
                if (Looper.myLooper() != Looper.getMainLooper()) return
                val config = SystemUiGlass.config ?: return
                val view = p.thisObject as? View ?: return
                if (!config.enabled || !row.isInstance(view)) return
                val surface = backgroundField.get(view) as? View ?: return
                if (!SystemUiGlass.usesPanelRadius(surface)) return
                val output = p.result as? Path ?: return
                if (output.isEmpty) return
                // In the fixed-corner branch the provider bypasses the animated
                // top/bottom getters and directly reads the unscaled maximum.
                val scale = if (fixed.getBoolean(view)) SystemUiGlass.radiusScale(surface) else 1f
                val continuous = config.systemUiShadeContinuousCorners
                if (!continuous && scale == 1f) return
                val native = radii.get(view) as FloatArray
                if (native.size != 8) return
                val cache = curves.getOrPut(view) { RowCurve() }
                val rect = cache.bounds
                output.computeBounds(rect, true)
                if (rect.isEmpty) return
                val top = SystemUiMaterial.fittedRadius(rect.width(), rect.height(), native[0] * scale)
                val bottom = SystemUiMaterial.fittedRadius(rect.width(), rect.height(), native[4] * scale)
                if (cache.previous != rect || cache.top != top || cache.bottom != bottom || cache.continuous != continuous ||
                    cache.glasmio != config.systemUiGlasmioCurve) {
                    if (continuous) {
                        if (config.systemUiGlasmioCurve)
                            SystemUiGlasmioCurve.setContour(cache.contour, rect.width(), rect.height(), top, bottom)
                        else cache.contour.set(SystemUiGlassCurve.contour(rect.width(), rect.height(), top, bottom))
                        cache.contour.offset(rect.left, rect.top)
                    } else {
                        cache.contour.rewind()
                        cache.contour.addRoundRect(rect, floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom), Path.Direction.CW)
                    }
                    cache.previous.set(rect)
                    cache.top = top
                    cache.bottom = bottom
                    cache.glasmio = config.systemUiGlasmioCurve
                    cache.continuous = continuous
                }
                output.set(cache.contour)
            }
        })
    }

    fun bind(view: View, plate: View) {
        val node = getNode?.invoke(view) as? RenderNode ?: return
        bindings[node] = Binding(view, plate)
        view.invalidateOutline()
    }

    fun forget(view: View) {
        val node = getNode?.invoke(view) as? RenderNode ?: return
        if (bindings.remove(node) != null) view.invalidateOutline()
    }
}
