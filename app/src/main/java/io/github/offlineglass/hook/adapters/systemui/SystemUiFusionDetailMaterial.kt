package io.github.offlineglass.hook.adapters.systemui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RenderNode
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.TextView
import io.github.libxposed.api.XposedInterface
import io.github.offlineglass.config.ConfigContract
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.HookConfigReader
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.ref.WeakReference
import java.lang.reflect.Modifier
import java.util.ArrayDeque
import java.util.WeakHashMap

/**
 * Pure native-material Glasmio G2 continuous-corner hook for HyperOS 4 Fusion Device Center:
 *  - Control Center -> tapped Fusion Device Center card (`MLCardViewHostService` in `com.milink.service:ui`)
 *  - Full Fusion Device Center page (`CirculateWorldActivity` & `MainCardView` in `com.milink.service:ui`)
 *  - MiHome hosted Fusion cards (`MiJiaControlViewHostService` in `com.xiaomi.smarthome`)
 *
 * Uses Xiaomi's native PATH_MODE (`MiDrawGlassPath`) for `MiGlass` surfaces + safe `RenderNode.setOutline`
 * Glasmio G2 contours so native liquid glass never degrades to plain blur.
 * 100% event-driven (attach / layout-size / style / config change) with zero per-frame hooks.
 */
internal class SystemUiFusionDetailMaterial(loader: ClassLoader, private val miHome: Boolean) {
    private val world = if (miHome) null else loader.loadClass("com.miui.circulate.world.CirculateWorldActivity")
    private val service = loader.loadClass(
        if (miHome) "com.xiaomi.smarthome.fusion.MiJiaControlViewHostService"
        else "com.miui.circulate.world.MLCardViewHostService",
    )
    private val worldRoot = if (miHome) null else loader.loadClass("com.miui.circulate.world.view.FrozenLayout")
    private val panelHost = if (miHome) null else loader.loadClass("com.miui.circulate.world.sticker.MainCardView")
    private val panelView = panelHost?.getMethod("getCurrentPanel")?.returnType?.let {
        SystemUiMemberContract.unique(it, "getView", View::class.java)
    }

    private val native = View::class.java
    private val int = Int::class.javaPrimitiveType!!
    private val materialType = native.getDeclaredField("mMaterialType").apply {
        require(type == int)
        isAccessible = true
    }
    private val backgroundBlur = SystemUiMemberContract.unique(native, "getMiBackgroundBlurMode", int)
    private val viewBlur = SystemUiMemberContract.unique(native, "getMiViewBlurMode", int)
    private val getRenderNode = runCatching {
        SystemUiMemberContract.unique(native, "getRenderNode", RenderNode::class.java)
    }.getOrNull()
    private val setters = listOf("setMiViewMaterialType", "setMiBackgroundBlurMode", "setMiViewBlurMode")
        .map { SystemUiMemberContract.unique(native, it, Void.TYPE, int) }

    private val bindings = WeakHashMap<View, Binding>()
    private val nodeBindings = WeakHashMap<RenderNode, OutlineState>()
    private val hostedWindows = WeakHashMap<View, Unit>()
    private val outline = Outline()
    private val rect = Rect()
    private var config: GlassConfig? = null
    private var connected = false

    private enum class Surface { PANEL, BUTTON, COMPONENT }

    private class OutlineState(view: View, val binding: Binding) {
        val host = WeakReference(view)
        val rect = Rect()
        val output = Outline()
        val curveBounds = Rect()
        val path = Path()
        var curveRadius = Float.NaN
        var glasmio = false
    }

    private inner class Binding(private val primaryPanel: Boolean) :
        View.OnAttachStateChangeListener, View.OnLayoutChangeListener {
        val states = IntArray(setters.size)
        var registration: Surface? = null
        var fallbackDrawable = 0
        private var fallbackRadius = 0f
        private var fallback: Drawable? = null
        var scaledRadius = 0f
            private set
        private var pending = false
        private var nativeContour: Path? = null
        private var contourWidth = 0
        private var contourHeight = 0
        private var contourRadius = 0f
        private var contourGlasmio = false

        fun refresh(view: View) {
            if (pending || !view.isAttachedToWindow) return
            pending = true
            view.post {
                pending = false
                if (bindings[view] === this && view.isAttachedToWindow) safe { update(view) }
            }
        }

        fun clipBackground(view: View, canvas: Canvas): Int? {
            val contour = nativeContour ?: return null
            val save = canvas.save()
            canvas.translate(view.scrollX.toFloat(), view.scrollY.toFloat())
            canvas.clipPath(contour)
            canvas.translate(-view.scrollX.toFloat(), -view.scrollY.toFloat())
            return save
        }

        fun register(role: Surface, drawable: Int) {
            registration = role
            if (fallbackDrawable != drawable) {
                fallbackDrawable = drawable
                fallbackRadius = 0f
                fallback = null
            }
        }

        fun update(view: View) {
            val settings = config
            val width = view.width
            val height = view.height
            if (settings?.enabled != true || !settings.systemUiShadeContinuousCorners || width <= 0 || height <= 0) {
                clearCorners(view)
                return
            }
            readStates(view, states)
            val nativeRadius = if (readOutline(view)) outline.radius else 0f
            if (fallback == null && fallbackDrawable != 0) {
                fallback = view.context.getDrawable(fallbackDrawable)
            }
            val stock = fallback
            if (fallbackRadius <= 0f && stock != null) {
                stock.state = view.drawableState
                stock.setBounds(0, 0, width, height)
                outline.setEmpty()
                stock.getOutline(outline)
                if (validOutline(view)) fallbackRadius = outline.radius
            }
            val nativePanelRadius = if (nativeRadius <= 0f && primaryPanel) {
                val id = view.resources.getIdentifier("circulate_panel_card_shape", "dimen", view.context.packageName)
                if (id != 0) view.resources.getDimension(id) else 0f
            } else 0f
            val baseRadius = maxOf(if (nativeRadius > 0f) nativeRadius else fallbackRadius, nativePanelRadius)
                .coerceAtMost(minOf(width, height) * 0.5f)
            if (baseRadius <= 0f) {
                clearCorners(view)
                return
            }
            // True circles already have continuous curvature.
            if (registration == null && !primaryPanel && width == height && baseRadius >= width * 0.5f - 0.5f) {
                clearCorners(view)
                return
            }
            val scale = (settings.systemUiShadeCornerPercent / 100f).coerceIn(0f, 2f)
            val targetRadius = (baseRadius * scale).coerceAtMost(minOf(width, height) * 0.5f)
            val glasmio = settings.systemUiGlasmioCurve
            val radiusChanged = scaledRadius != targetRadius
            scaledRadius = targetRadius

            // 1. Native HyperOS 4 MiGlass -> convert to PATH_MODE (MiDrawGlassPath) with Glasmio G2!
            if (SystemUiNativePathGlass.update(view, radiusOverride = targetRadius, sliderOverride = false)) {
                SystemUiNativeCorners.clear(view)
            } else {
                // Non-MiGlass surface (plain blur or solid card): enable Xiaomi smooth corners as fallback.
                SystemUiNativeCorners.update(view)
            }

            // 2. Bind RenderNode.setOutline so view outline & clipToOutline use true Glasmio G2
            //    whenever pathSafe (either PATH_MODE MiDrawGlassPath active, or not rectangular blur).
            bindOutlineNode(view, this)
            if (radiusChanged || contourGlasmio != glasmio) {
                view.invalidateOutline()
            }

            // 3. Background drawable clip for views with a Drawable background (e.g. solid cards/buttons).
            if (view.background != null) {
                if (nativeContour == null || contourWidth != width || contourHeight != height ||
                    contourRadius != targetRadius || contourGlasmio != glasmio) {
                    nativeContour = SystemUiGlassCurve.contour(
                        width.toFloat(),
                        height.toFloat(),
                        targetRadius,
                        slider = !glasmio,
                        glasmio = glasmio,
                    )
                    contourWidth = width
                    contourHeight = height
                    contourRadius = targetRadius
                    contourGlasmio = glasmio
                    view.invalidate()
                }
            } else if (nativeContour != null) {
                nativeContour = null
                view.invalidate()
            }
        }

        fun clearCorners(view: View) {
            scaledRadius = 0f
            val hadContour = nativeContour != null
            nativeContour = null
            SystemUiNativePathGlass.clear(view)
            SystemUiNativeCorners.clear(view)
            forgetOutlineNode(view)
            if (hadContour) view.invalidate()
        }

        override fun onViewAttachedToWindow(view: View) = refresh(view)
        override fun onViewDetachedFromWindow(view: View) {
            safe { clearCorners(view) }
            if (registration != null) return
            view.removeOnLayoutChangeListener(this)
            view.removeOnAttachStateChangeListener(this)
            bindings.remove(view)
        }
        override fun onLayoutChange(
            view: View, l: Int, t: Int, r: Int, b: Int,
            oldL: Int, oldT: Int, oldR: Int, oldB: Int,
        ) {
            if (r - l != oldR - oldL || b - t != oldB - oldT) safe { update(view) }
        }
    }

    fun install() {
        SystemUiNativePathGlass.install()
        installOutlineHook()
        installMiShadowGuard()

        val connect = object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) {
                safe { connect(p.thisObject as Context) }
            }
        }
        XposedBridge.hookMethod(service.getDeclaredMethod("onCreate"), connect)
        world?.let {
            XposedBridge.hookMethod(it.getDeclaredMethod("onCreate", Bundle::class.java), connect)
        }
        // Control Center -> tapped Fusion Device Center hosted card (`MLCardViewHostService`).
        if (!miHome) safe { installHostedCards() }

        if (miHome) {
            val role = service.declaredClasses.single { it.simpleName == "BlurApplyType" && it.isEnum }
            val register = SystemUiMemberContract.unique(service, "registerBlurView", Void.TYPE, View::class.java, role, int)
            XposedBridge.hookMethod(register, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.hasThrowable() || !onMain()) return
                    val kind = when ((p.args[1] as? Enum<*>)?.name) {
                        "MAIN_CARD" -> Surface.PANEL
                        "BUTTON" -> Surface.BUTTON
                        "COMPONENT" -> Surface.COMPONENT
                        else -> return
                    }
                    val view = p.args[0] as View
                    safe {
                        val binding = bindings[view] ?: bind(view)
                        binding.register(kind, p.args[2] as Int)
                        binding.refresh(view)
                    }
                }
            })
        }

        val fw = XposedBridge.framework()
        val stateChanged = XposedInterface.Hooker { chain ->
            val result = chain.proceed()
            if (!connected || (miHome && bindings.isEmpty()) || SystemUiNativePathGlass.isWritingMode || !onMain()) {
                return@Hooker result
            }
            val view = chain.thisObject as View
            safe { bindings[view]?.refresh(view) ?: considerMiLink(view) }
            result
        }
        for (setter in setters) {
            fw.hook(setter).setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH).intercept(stateChanged)
        }
        runCatching {
            val glass = SystemUiMemberContract.unique(native, "setMiGlass", Void.TYPE, FloatArray::class.java)
            fw.hook(glass).setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH).intercept(stateChanged)
        }.onFailure { SystemUiGlass.diagnostic("fusion native glass hook: ${it.message}") }

        if (!miHome) {
            for (method in native.declaredMethods) {
                if (method.name != "dispatchAttachedToWindow") continue
                fw.hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                    .intercept { chain ->
                        val result = chain.proceed()
                        if (connected && onMain()) safe { considerMiLink(chain.thisObject as View) }
                        result
                    }
            }
        }
        fw.hook(native.getMethod("setBackgroundDrawable", Drawable::class.java))
            .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
            .intercept(stateChanged)
        fw.hook(native.getMethod("setOutlineProvider", ViewOutlineProvider::class.java))
            .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
            .intercept(stateChanged)

        // Lightweight View.drawBackground hook with instant O(1) fast-path when untracked.
        val draw = SystemUiMemberContract.unique(native, "drawBackground", Void.TYPE, Canvas::class.java)
        XposedBridge.framework().hook(draw)
            .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
            .intercept { chain ->
                if (bindings.isEmpty()) return@intercept chain.proceed()
                val view = chain.thisObject as View
                val binding = bindings[view] ?: return@intercept chain.proceed()
                val canvas = chain.args[0] as Canvas
                val save = binding.clipBackground(view, canvas)
                try { chain.proceed() } finally { if (save != null) canvas.restoreToCount(save) }
            }
    }

    private fun installOutlineHook() {
        runCatching {
            val publish = SystemUiMemberContract.unique(
                RenderNode::class.java,
                "setOutline",
                Boolean::class.javaPrimitiveType,
                Outline::class.java,
            )
            XposedBridge.framework().hook(publish)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    if (nodeBindings.isEmpty() || !onMain()) return@intercept chain.proceed()
                    val state = nodeBindings[chain.thisObject] ?: return@intercept chain.proceed()
                    val settings = config?.takeIf { it.enabled && it.systemUiShadeContinuousCorners }
                        ?: return@intercept chain.proceed()
                    val host = state.host.get() ?: return@intercept chain.proceed()
                    val source = chain.getArg(0) as? Outline ?: return@intercept chain.proceed()
                    if (!source.getRect(state.rect) || state.rect.isEmpty) return@intercept chain.proceed()
                    val radius = state.binding.scaledRadius.takeIf { it > 0f }
                        ?: (source.radius * (settings.systemUiShadeCornerPercent / 100f))
                    if (!radius.isFinite() || radius <= 0f) return@intercept chain.proceed()
                    val width = state.rect.width().toFloat()
                    val height = state.rect.height().toFloat()
                    val fitted = minOf(radius, minOf(width, height) * 0.5f)
                    // Never publish a path outline while HWUI's rectangular MiGlass/blur pass is active.
                    val pathSafe = SystemUiNativePathGlass.hasLayer(host) ||
                        !SystemUiNativePathGlass.isRectangularNativeBlur(host)
                    if (pathSafe) {
                        val glasmio = settings.systemUiGlasmioCurve
                        if (state.curveBounds != state.rect || state.curveRadius != fitted || state.glasmio != glasmio) {
                            if (glasmio) {
                                SystemUiGlasmioCurve.setContour(state.path, width, height, fitted)
                            } else {
                                state.path.set(SystemUiGlassCurve.contour(width, height, fitted, slider = true))
                            }
                            state.path.offset(state.rect.left.toFloat(), state.rect.top.toFloat())
                            state.output.setPath(state.path)
                            state.curveBounds.set(state.rect)
                            state.curveRadius = fitted
                            state.glasmio = glasmio
                        }
                    } else {
                        state.curveRadius = Float.NaN
                        state.output.setRoundRect(state.rect, fitted)
                    }
                    state.output.alpha = source.alpha
                    chain.proceed(arrayOf(state.output))
                }
        }.onFailure { SystemUiGlass.diagnostic("fusion outline hook: ${it.message}") }
    }

    private var replayingShadow = false

    private fun installMiShadowGuard() {
        if (Build.VERSION.SDK_INT < 35) return
        val f = Float::class.javaPrimitiveType!!
        val b = Boolean::class.javaPrimitiveType!!
        val set5 = runCatching {
            View::class.java.getDeclaredMethod("setMiShadow", int, f, f, f, f).apply { isAccessible = true }
        }.getOrNull()
        val set6 = runCatching {
            View::class.java.getDeclaredMethod("setMiShadow", int, f, f, f, f, b).apply { isAccessible = true }
        }.getOrNull() ?: return

        fun isTracked(v: View): Boolean = bindings.containsKey(v) || hostedWindows.containsKey(v)

        val fw = XposedBridge.framework()
        fw.hook(set6)
            .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
            .intercept { chain ->
                if (replayingShadow || chain.getArg(5) != true) return@intercept chain.proceed()
                val cfg = config ?: return@intercept chain.proceed()
                if (!cfg.enabled || !cfg.systemUiShadeContinuousCorners) return@intercept chain.proceed()
                val v = chain.thisObject as? View ?: return@intercept chain.proceed()
                if (!isTracked(v)) return@intercept chain.proceed()
                chain.proceed(arrayOf(chain.getArg(0), chain.getArg(1), chain.getArg(2), chain.getArg(3), chain.getArg(4), false))
            }
        if (set5 != null) {
            fw.hook(set5)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    if (replayingShadow) return@intercept chain.proceed()
                    val cfg = config ?: return@intercept chain.proceed()
                    if (!cfg.enabled || !cfg.systemUiShadeContinuousCorners) return@intercept chain.proceed()
                    val v = chain.thisObject as? View ?: return@intercept chain.proceed()
                    if (!isTracked(v)) return@intercept chain.proceed()
                    replayingShadow = true
                    try {
                        set6.invoke(v, chain.getArg(0), chain.getArg(1), chain.getArg(2), chain.getArg(3), chain.getArg(4), false)
                        null
                    } finally {
                        replayingShadow = false
                    }
                }
        }
    }

    private fun bindOutlineNode(view: View, binding: Binding) {
        val node = getRenderNode?.let { runCatching { it.invoke(view) as? RenderNode }.getOrNull() } ?: return
        if (nodeBindings[node]?.host?.get() === view) return
        nodeBindings[node] = OutlineState(view, binding)
        view.invalidateOutline()
    }

    private fun forgetOutlineNode(view: View) {
        val node = getRenderNode?.let { runCatching { it.invoke(view) as? RenderNode }.getOrNull() } ?: return
        if (nodeBindings.remove(node) != null) view.invalidateOutline()
    }

    private fun considerMiLink(view: View) {
        if (miHome || !view.isAttachedToWindow || bindings.containsKey(view) ||
            (view !is ViewGroup && (view !is TextView || !view.isClickable))) return
        if (!inDeviceCenter(view)) return
        val panel = panelView?.let { it.declaringClass.isInstance(view) && it.invoke(view) === view } == true
        val states = IntArray(setters.size)
        readStates(view, states)
        if (panel || isCardSurface(view, states)) bind(view, panel).refresh(view)
    }

    private fun installHostedCards() {
        val host = Class.forName("com.milink.cardframelibrary.host.AbsMLCardViewHostService", false, service.classLoader)
        require(host.isAssignableFrom(service))
        // The sole overridable void(View) callback hands the shared window to this service.
        val callback = host.declaredMethods.filter { method ->
            method.returnType == Void.TYPE && method.parameterTypes.contentEquals(arrayOf(View::class.java)) &&
                !Modifier.isStatic(method.modifiers) && !Modifier.isFinal(method.modifiers) &&
                (Modifier.isPublic(method.modifiers) || Modifier.isProtected(method.modifiers))
        }.single()
        val handoff = service.getDeclaredMethod(callback.name, View::class.java)
        XposedBridge.hookMethod(handoff, object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) {
                if (p.hasThrowable() || !onMain()) return
                val root = p.args[0] as? ViewGroup ?: return
                val window = root.layoutParams as? WindowManager.LayoutParams ?: return
                if (resource(root) != "ml_key_event_layout" ||
                    window.title.toString() != "com.milink.card.frame.library.host.MLCard") return
                hostedWindows[root] = Unit
                val pendingViews = ArrayDeque<View>()
                fun appendChildren(view: ViewGroup) {
                    for (i in 0 until minOf(view.childCount, 256 - pendingViews.size)) pendingViews.add(view.getChildAt(i))
                }
                appendChildren(root)
                repeat(256) {
                    val view = pendingViews.pollFirst() ?: return
                    safe { considerMiLink(view) }
                    if (view is ViewGroup) appendChildren(view)
                }
            }
        })
    }

    private fun bind(view: View, primaryPanel: Boolean = false): Binding = Binding(primaryPanel).also {
        bindings[view] = it
        view.addOnLayoutChangeListener(it)
        view.addOnAttachStateChangeListener(it)
    }

    private fun readStates(view: View, states: IntArray) {
        states[0] = materialType.getInt(view)
        states[1] = backgroundBlur.invoke(view) as Int
        states[2] = viewBlur.invoke(view) as Int
    }

    private fun isCardSurface(view: View, states: IntArray): Boolean {
        if (states[0] != 0 || states[1] == 1 || states[2] == 1) return true
        val fill = view.background as? GradientDrawable ?: return false
        val color = fill.color ?: return false
        return fill.shape == GradientDrawable.RECTANGLE && fill.alpha > 0 &&
            Color.alpha(color.getColorForState(view.drawableState, color.defaultColor)) > 0
    }

    private fun readOutline(view: View): Boolean {
        outline.setEmpty()
        view.outlineProvider?.getOutline(view, outline)
        if (validOutline(view)) return true
        val fill = view.background as? GradientDrawable ?: return false
        if (fill.shape != GradientDrawable.RECTANGLE || fill.cornerRadius <= 0f) return false
        outline.setRoundRect(0, 0, view.width, view.height, fill.cornerRadius)
        return validOutline(view)
    }

    private fun validOutline(view: View): Boolean =
        outline.radius.isFinite() && outline.radius > 0f && outline.getRect(rect) && !rect.isEmpty &&
            rect.left >= 0 && rect.top >= 0 && rect.right <= view.width && rect.bottom <= view.height

    private fun inDeviceCenter(view: View): Boolean {
        if (panelHost?.isInstance(view) == true) return false
        if (hostedWindows.containsKey(view)) return false
        if (hostedWindows.containsKey(view.rootView)) return true
        var context = view.context
        var inWorld = false
        for (depth in 0..8) {
            if (world?.isInstance(context) == true) inWorld = true
            val base = (context as? ContextWrapper)?.baseContext ?: break
            if (base === context) break
            context = base
        }
        var parent = view.parent
        repeat(24) {
            val ancestor = parent as? ViewGroup ?: return false
            if (hostedWindows.containsKey(ancestor)) return true
            if (panelHost?.isInstance(ancestor) == true) return true
            if (inWorld && worldRoot?.isInstance(ancestor) == true && resource(ancestor) == "fragment_content") return true
            parent = ancestor.parent
        }
        return false
    }

    private fun resource(view: View) = runCatching { view.resources.getResourceEntryName(view.id) }.getOrNull()

    private fun connect(context: Context) {
        if (connected) return
        val app = context.applicationContext ?: context
        app.registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    val extras = intent.extras ?: return
                    if (extras.getString(ConfigContract.KEY_PACKAGE) != SYSTEM_UI ||
                        !extras.containsKey(ConfigContract.KEY_REVISION)) return
                    HookConfigReader.acceptPushedConfig(
                        SYSTEM_UI,
                        GlassConfig.fromBundle(extras),
                        revision = extras.getLong(ConfigContract.KEY_REVISION),
                    )
                    apply(HookConfigReader.startupSnapshot(SYSTEM_UI))
                }
            },
            IntentFilter(ConfigContract.ACTION_CONFIG_RESPONSE),
            ConfigContract.CONFIG_SYNC_PERMISSION,
            null,
            Context.RECEIVER_EXPORTED,
        )
        connected = true
        HookConfigReader.readFreshAsync(app, SYSTEM_UI, ::apply)
    }

    private fun apply(value: GlassConfig?) {
        if (config == value) return
        config = value
        SystemUiGlass.syncExternalConfig(value)
        bindings.entries.toList().forEach { (view, binding) -> safe { binding.update(view) } }
    }

    private fun onMain() = Looper.myLooper() == Looper.getMainLooper()

    private fun safe(block: () -> Unit) {
        runCatching(block).onFailure { SystemUiGlass.diagnostic("fusion detail material: ${it.javaClass.simpleName}") }
    }

    companion object {
        private const val SYSTEM_UI = "com.android.systemui"

        private fun drawableFill(drawable: Drawable?, state: IntArray): Int? {
            val current = drawable?.current ?: return null
            val color = when (current) {
                is ColorDrawable -> current.color
                is GradientDrawable -> {
                    val colors = current.color ?: return null
                    val argb = colors.getColorForState(state, colors.defaultColor)
                    Color.argb(Color.alpha(argb) * current.alpha / 255, Color.red(argb), Color.green(argb), Color.blue(argb))
                }
                else -> return null
            }
            return color.takeIf { Color.alpha(it) > 0 }
        }

        fun verifyNativeFill(): Int {
            val dark = 0x66000000
            check(drawableFill(ColorDrawable(dark), intArrayOf()) == dark)
            val button = GradientDrawable().apply { setColor(0x14ffffff); alpha = 128 }
            check(drawableFill(button, intArrayOf()) == 0x0affffff)
            button.alpha = 0
            check(drawableFill(button, intArrayOf()) == null)
            return 3
        }
    }
}
