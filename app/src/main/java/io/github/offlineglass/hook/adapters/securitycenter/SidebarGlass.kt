package io.github.offlineglass.hook.adapters.securitycenter

import android.app.Application
import android.content.Context
import android.database.ContentObserver
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RecordingCanvas
import android.graphics.Rect
import android.graphics.RenderNode
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RelativeLayout
import io.github.libxposed.api.XposedInterface
import io.github.offlineglass.config.ConfigContract
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.HookConfigReader
import io.github.offlineglass.hook.adapters.systemui.SystemUiEdgeCoverage
import io.github.offlineglass.hook.adapters.systemui.SystemUiGlasmioCurve
import io.github.offlineglass.hook.adapters.systemui.SystemUiMemberContract
import io.github.offlineglass.hook.adapters.systemui.SystemUiNativeCorners
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.WeakHashMap

/**
 * MyHyperOS: Pure Glasmio continuous-corner hook for Xiaomi SecurityCenter
 * floating sidebar (com.miui.securitycenter:ui).
 *
 * Uses Xiaomi's native PATH_MODE (MiDrawGlassPath) RenderNode pass so HyperOS 4
 * liquid glass (mMaterialType == 1) keeps its full native refraction, blur, and
 * specular rim instead of degrading to plain blur when clipped to a Glasmio path.
 */
internal object SidebarGlass {
    private const val TAG = "MyHyperOSSidebar"
    private val main = Handler(Looper.getMainLooper())
    private val panels = WeakHashMap<RelativeLayout, Unit>()
    private val observers = WeakHashMap<View, SurfaceObserver>()
    private lateinit var getter: Method
    private lateinit var appsGetter: Method
    private var boxGetter: Method? = null
    private var previewGetter: Method? = null
    private var io: Handler? = null
    @Volatile
    private var enabled = true
    private var settingsLoaded = false
    private var observer: ContentObserver? = null
    private var refreshSettings: (() -> Unit)? = null
    private var boundLoader: ClassLoader? = null
    private var shadowHookInstalled = false
    private var replayingShadow = false

    fun installAtAttach() {
        // MyHyperOS perf: lazy-install RenderNode/View hooks only when a TurboLayout sidebar
        // actually attaches to window — zero global RenderNode overhead when sidebar is unused.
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
        boxGetter = panel.declaredMethods.singleOrNull {
            it.name == "getBoxView" && it.parameterCount == 0 && it.returnType == View::class.java
        }

        XposedBridge.hookAllConstructors(panel, object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) {
                if (p.hasThrowable() || Looper.myLooper() != main.looper) return
                val owner = p.thisObject as RelativeLayout
                if (panels.put(owner, Unit) != null) return
                owner.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncPanel(owner) }
                owner.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) {
                        observe(owner.context.applicationContext)
                        syncPanel(owner)
                    }
                    override fun onViewDetachedFromWindow(v: View) {
                        targetsOf(owner).forEach(::unbindTarget)
                    }
                })
            }
        })
        installMiShadowGuard(panel)
        boundLoader = loader
        Log.i(TAG, "Sidebar native path-glass Glasmio corner hook bound")
    }

    /**
     * MIUI's 5-arg View.setMiShadow (and 6-arg with isClip=true) punches a shadow cutout using the
     * host RenderNode's Outline. When SidebarNativePathGlass publishes a Glasmio MODE_PATH outline
     * (outline.radius == 0), that cutout degrades to a 90-degree white rectangle around the corners.
     * Redirecting to the 6-arg setMiShadow(..., isClip = false) on HyperOS 4 (API 35+) keeps the
     * native soft shadow smoothly behind the Glasmio pill with zero rectangular cutout.
     */
    private fun installMiShadowGuard(panelClass: Class<*>) {
        if (shadowHookInstalled || Build.VERSION.SDK_INT < 35) return
        val f = Float::class.javaPrimitiveType!!
        val i = Int::class.javaPrimitiveType!!
        val b = Boolean::class.javaPrimitiveType!!
        val set5 = runCatching {
            View::class.java.getDeclaredMethod("setMiShadow", i, f, f, f, f).apply { isAccessible = true }
        }.getOrNull()
        val set6 = runCatching {
            View::class.java.getDeclaredMethod("setMiShadow", i, f, f, f, f, b).apply { isAccessible = true }
        }.getOrNull() ?: return

        fun isSidebarView(v: View): Boolean {
            if (observers.containsKey(v) || panelClass.isInstance(v)) return true
            var p = v.parent
            var depth = 0
            while (p != null && depth < 6) {
                if (panelClass.isInstance(p)) return true
                p = p.parent
                depth++
            }
            return false
        }

        shadowHookInstalled = true
        val fw = XposedBridge.framework()
        fw.hook(set6)
            .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
            .intercept { chain ->
                if (replayingShadow || !enabled || chain.getArg(5) != true) return@intercept chain.proceed()
                val v = chain.thisObject as? View ?: return@intercept chain.proceed()
                if (!isSidebarView(v)) return@intercept chain.proceed()
                chain.proceed(arrayOf(chain.getArg(0), chain.getArg(1), chain.getArg(2), chain.getArg(3), chain.getArg(4), false))
            }
        if (set5 != null) {
            fw.hook(set5)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    if (replayingShadow || !enabled) return@intercept chain.proceed()
                    val v = chain.thisObject as? View ?: return@intercept chain.proceed()
                    if (!isSidebarView(v)) return@intercept chain.proceed()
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

    private fun named(view: View, name: String): Boolean = view.id != View.NO_ID &&
        runCatching { view.resources.getResourceEntryName(view.id) == name }.getOrDefault(false)

    private fun videoContent(box: FrameLayout): FrameLayout? {
        val content = (0 until box.childCount).map { box.getChildAt(it) }.filterIsInstance<FrameLayout>()
            .singleOrNull { named(it, "main_content") } ?: return null
        return content.takeIf {
            (0 until it.childCount).count { i ->
                val child = content.getChildAt(i)
                child is ListView && named(child, "lv_main_container")
            } == 1
        }
    }

    private fun targetsOf(panel: RelativeLayout): List<View> = buildList {
        runCatching { (getter.invoke(panel) as? View)?.takeIf { it.parent === panel }?.let(::add) }
        runCatching { (appsGetter.invoke(panel) as? View)?.takeIf { it.parent === panel }?.let(::add) }
        runCatching { (previewGetter?.invoke(panel) as? View)?.takeIf { it.parent === panel }?.let(::add) }
        runCatching {
            val box = boxGetter?.invoke(panel) as? FrameLayout
            if (box != null && box.parent === panel && named(box, "root")) {
                videoContent(box)?.let(::add)
            }
        }
    }

    private fun syncPanel(panel: RelativeLayout) {
        if (!panel.isAttachedToWindow) return
        targetsOf(panel).forEach { view ->
            if (enabled) bindTarget(view) else unbindTarget(view)
        }
    }

    private fun bindTarget(view: View) {
        SidebarNativePathGlass.install()
        val tracker = observers.getOrPut(view) { SurfaceObserver(view) }
        tracker.markDirty()
        tracker.attach(view)
        SidebarNativePathGlass.bindOutline(view)
        tracker.refresh(view)
    }

    private fun unbindTarget(view: View) {
        observers.remove(view)?.detach(view)
        SidebarNativePathGlass.forgetOutline(view)
        SidebarNativePathGlass.clear(view)
        SystemUiNativeCorners.clear(view)
    }

    private class SurfaceObserver(view: View) : ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
        private val target = WeakReference(view)
        private var tree = WeakReference<ViewTreeObserver>(null)
        private var attachedListener = false
        private var dirty = true
        private var lastW = -1
        private var lastH = -1
        private var lastShown = false

        fun markDirty() { dirty = true }

        fun attach(view: View) {
            if (!attachedListener) {
                view.addOnAttachStateChangeListener(this)
                attachedListener = true
            }
            if (view.isAttachedToWindow) observeTree(view)
        }

        private fun observeTree(view: View) {
            val current = view.viewTreeObserver
            if (tree.get() === current || !current.isAlive) return
            tree.get()?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
            current.addOnPreDrawListener(this)
            tree = WeakReference(current)
        }

        fun detach(view: View) {
            tree.get()?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
            tree.clear()
            if (attachedListener) {
                view.removeOnAttachStateChangeListener(this)
                attachedListener = false
            }
        }

        fun refresh(view: View) {
            dirty = false
            lastW = view.width
            lastH = view.height
            lastShown = view.isShown
            if (!enabled || !view.isAttachedToWindow || !lastShown || lastW <= 0 || lastH <= 0) {
                if (!enabled) {
                    SidebarNativePathGlass.clear(view)
                    SystemUiNativeCorners.clear(view)
                }
                return
            }
            if (SidebarNativePathGlass.update(view)) {
                SystemUiNativeCorners.clear(view)
            } else {
                // Non-MiGlass blur surface: keep Xiaomi's native smooth corners without
                // publishing a path outline that would break HWUI rectangular blur.
                SystemUiNativeCorners.update(view)
            }
        }

        override fun onPreDraw(): Boolean {
            val view = target.get() ?: return true
            // O(1) fast-path during steady-state 120fps scrolling inside the sidebar:
            // also verify native blur radii & RenderNode display lists remain intact.
            if (!dirty && !SidebarNativePathGlass.consumeDirty(view) &&
                view.width == lastW && view.height == lastH && view.isShown == lastShown &&
                SidebarNativePathGlass.isStable(view)) {
                return true
            }
            runCatching { refresh(view) }.onFailure { error ->
                SidebarNativePathGlass.clear(view)
                SystemUiNativeCorners.clear(view)
                Log.w(TAG, "Sidebar pre-draw update failed", error)
            }
            return true
        }

        override fun onViewAttachedToWindow(v: View) = observeTree(v)
        override fun onViewDetachedFromWindow(v: View) {
            unbindTarget(v)
        }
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
                    if (changed) panels.keys.toList().forEach(::syncPanel)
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

    /**
     * Native PATH_MODE (MiDrawGlassPath) Glasmio renderer & safe RenderNode.setOutline
     * publisher for SecurityCenter sidebar surfaces. Mirrors SystemUiNativePathGlass.
     */
    private object SidebarNativePathGlass {
        private const val BIONICS = 1
        private const val BACKGROUND_MODE = 1
        private const val PATH_MODE = 3
        private const val PATH_SURFACE = 16
        private const val EDGE_WIDTH = 19
        private const val EDGE_POWER = 20
        private const val TOKEN_SIZE = 42
        private const val SAMPLE_PADDING = 50f
        private const val ATLAS_LIMIT = 2048
        private const val EDGE_PADDING = 2

        private class Contract {
            private val view = View::class.java
            private val node = RenderNode::class.java
            private val int = Integer.TYPE
            private val float = java.lang.Float.TYPE
            private val bool = java.lang.Boolean.TYPE
            private fun field(name: String): Field = view.getDeclaredField(name).apply {
                require(type == int)
                isAccessible = true
            }
            private fun native(name: String, vararg parameters: Class<*>): Method =
                SystemUiMemberContract.unique(node, name, bool, *parameters)
            val material = field("mMaterialType")
            val smallBlur = field("mGlassSmallRadius")
            val bigBlur = field("mGlassBigRadius")
            val token = SystemUiMemberContract.unique(view, "setMiGlass", Void.TYPE, FloatArray::class.java)
            val getMode = SystemUiMemberContract.unique(view, "getMiViewBlurMode", int)
            val setMode = SystemUiMemberContract.unique(view, "setMiViewBlurMode", Void.TYPE, int)
            val selectSource = SystemUiMemberContract.unique(view, "chooseBackgroundBlurContainer", Void.TYPE, view)
            val getSource = runCatching { SystemUiMemberContract.unique(view, "getBackGroundBlurContainer", view) }.getOrNull()
            val getNode = SystemUiMemberContract.unique(view, "getRenderNode", node)
            val setOutline = SystemUiMemberContract.unique(node, "setOutline", bool, Outline::class.java)
            val beginRecording = SystemUiMemberContract.unique(node, "beginRecording", RecordingCanvas::class.java, int, int)
            val setMaterial = native("setMiViewMaterialType", int)
            val setNodeMode = native("setViewBlurMode", int)
            val setSurface = native("setMiCustomSurfaceColorType", int)
            val nodeToken = native("setMiGlass", FloatArray::class.java)
            val nodeBlur = native("setMiGlassBlurRadius", int, int)
            val nodeClip = native("setMiGlassClip", float, float, float, float)
            val nodeSource = native("chooseBackgroundBlurContainer", node)
            val useGlassPaint = SystemUiMemberContract.unique(Paint::class.java, "setGlassEffect", Void.TYPE, bool)
            val maxAtlas = SystemUiMemberContract.unique(Paint::class.java, "setAtlasMaxPathSize", Void.TYPE, int, int)
        }

        private class OutlineBinding(view: View) {
            val host = WeakReference(view)
            val rect = Rect()
            val output = Outline()
            val bounds = Rect()
            var radius = Float.NaN
            val path = Path()
        }

        private val tokens = WeakHashMap<View, FloatArray>()
        private val sources = WeakHashMap<View, WeakReference<View>>()
        private val layers = WeakHashMap<View, Layer>()
        private val owners = WeakHashMap<RenderNode, Layer>()
        private val outlineBindings = WeakHashMap<RenderNode, OutlineBinding>()
        private val dirtyViews = WeakHashMap<View, Boolean>()
        private val outline = Outline()
        private val rect = Rect()
        private var contract: Contract? = null
        private var installed = false
        private var writingMode = false

        fun consumeDirty(view: View): Boolean = dirtyViews.remove(view) == true

        fun isStable(view: View): Boolean {
            val api = contract ?: return true
            val layer = layers[view] ?: return tokens[view] == null
            return layer.isStable(view.width, view.height, api.smallBlur.getInt(view), api.bigBlur.getInt(view))
        }

        fun install() {
            if (installed || Build.VERSION.SDK_INT < 34) return
            installed = true
            val hooks = mutableListOf<XC_MethodHook.Unhook>()
            runCatching {
                val fw = XposedBridge.framework()
                val api = Contract()
                hooks += fw.hook(api.token)
                    .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                    .intercept { chain ->
                        val result = chain.proceed()
                        if (!onMain()) return@intercept result
                        val view = chain.thisObject as View
                        val value = chain.getArg(0) as? FloatArray
                        if (value == null || value.size != TOKEN_SIZE || !value.all { it.isFinite() } ||
                            value[EDGE_WIDTH] <= 0f || value[EDGE_POWER] <= 0f) {
                            tokens.remove(view)
                            clear(view)
                            return@intercept result
                        }
                        val existing = tokens[view]
                        if (existing == null || !existing.contentEquals(value)) {
                            tokens[view] = value.copyOf()
                            dirtyViews[view] = true
                        }
                        result
                    }.let { h -> XC_MethodHook.Unhook { h.unhook() } }
                hooks += fw.hook(api.selectSource)
                    .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                    .intercept { chain ->
                        val result = chain.proceed()
                        if (!onMain()) return@intercept result
                        val view = chain.thisObject as View
                        val source = chain.getArg(0) as? View
                        if (source == null) {
                            if (sources.remove(view) != null) dirtyViews[view] = true
                        } else if (sources[view]?.get() !== source) {
                            sources[view] = WeakReference(source)
                            dirtyViews[view] = true
                        }
                        result
                    }.let { h -> XC_MethodHook.Unhook { h.unhook() } }
                hooks += fw.hook(api.setMode)
                    .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                    .intercept { chain ->
                        if (!writingMode && onMain()) {
                            val view = chain.thisObject as View
                            if (chain.getArg(0) != BACKGROUND_MODE) {
                                if (layers.containsKey(view)) drop(view)
                            } else if (observers.containsKey(view)) {
                                dirtyViews[view] = true
                            }
                        }
                        chain.proceed()
                    }.let { h -> XC_MethodHook.Unhook { h.unhook() } }
                hooks += fw.hook(api.beginRecording)
                    .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                    .intercept { chain ->
                        val result = chain.proceed()
                        if (owners.isEmpty() || !onMain()) return@intercept result
                        val layer = owners[chain.thisObject] ?: return@intercept result
                        val canvas = result as? RecordingCanvas ?: return@intercept result
                        canvas.drawRenderNode(layer.node)
                        result
                    }.let { h -> XC_MethodHook.Unhook { h.unhook() } }
                hooks += fw.hook(api.setOutline)
                    .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                    .intercept { chain ->
                        if (!enabled || outlineBindings.isEmpty() || !onMain()) return@intercept chain.proceed()
                        val binding = outlineBindings[chain.thisObject] ?: return@intercept chain.proceed()
                        val host = binding.host.get() ?: return@intercept chain.proceed()
                        val source = chain.getArg(0) as? Outline ?: return@intercept chain.proceed()
                        if (!host.clipToOutline || !source.getRect(binding.rect) || binding.rect.isEmpty) {
                            return@intercept chain.proceed()
                        }
                        val r = source.radius
                        if (!r.isFinite() || r <= 0f) return@intercept chain.proceed()
                        // Never publish a path outline while rectangular MiGlass/blur is active.
                        val hasPathGlass = layers.containsKey(host)
                        val rectangularActive = !hasPathGlass &&
                            runCatching { (api.getMode.invoke(host) as? Int) == BACKGROUND_MODE }.getOrDefault(false)
                        if (rectangularActive) return@intercept chain.proceed()
                        val width = binding.rect.width().toFloat()
                        val height = binding.rect.height().toFloat()
                        val fitted = minOf(r, minOf(width, height) * .5f)
                        if (binding.bounds != binding.rect || binding.radius != fitted) {
                            SystemUiGlasmioCurve.setContour(binding.path, width, height, fitted)
                            binding.path.offset(binding.rect.left.toFloat(), binding.rect.top.toFloat())
                            binding.output.setPath(binding.path)
                            binding.bounds.set(binding.rect)
                            binding.radius = fitted
                            dirtyViews[host] = true
                        }
                        binding.output.alpha = source.alpha
                        chain.proceed(arrayOf(binding.output))
                    }.let { h -> XC_MethodHook.Unhook { h.unhook() } }
                contract = api
            }.onFailure { error ->
                hooks.forEach { it.unhook() }
                Log.w(TAG, "Sidebar native path-glass contract unavailable", error)
            }
        }

        private fun onMain() = Looper.myLooper() == Looper.getMainLooper()

        fun bindOutline(view: View) {
            val api = contract ?: return
            val node = runCatching { api.getNode.invoke(view) as? RenderNode }.getOrNull() ?: return
            if (outlineBindings[node]?.host?.get() === view) return
            outlineBindings[node] = OutlineBinding(view)
            view.invalidateOutline()
        }

        fun forgetOutline(view: View) {
            val api = contract ?: return
            val node = runCatching { api.getNode.invoke(view) as? RenderNode }.getOrNull() ?: return
            if (outlineBindings.remove(node) != null) view.invalidateOutline()
        }

        fun update(view: View): Boolean {
            val api = contract ?: return false
            val params = tokens[view]
            if (params == null || !view.isAttachedToWindow || !view.isShown || !view.isHardwareAccelerated ||
                api.material.getInt(view) != BIONICS) {
                clear(view)
                return false
            }
            val existing = layers[view]
            val isDirty = dirtyViews.remove(view) == true
            if (existing != null && !isDirty &&
                existing.isStable(view.width, view.height, api.smallBlur.getInt(view), api.bigBlur.getInt(view))
            ) {
                return true
            }
            val mode = api.getMode.invoke(view) as Int
            if (mode != BACKGROUND_MODE && !(mode == 0 && existing != null)) {
                clear(view)
                return false
            }
            outline.setEmpty()
            view.outlineProvider?.getOutline(view, outline)
            val nativeRadius = outline.radius
            val rectangular = outline.getRect(rect)
            if (!rectangular || rect.isEmpty || !nativeRadius.isFinite() || nativeRadius <= 0f ||
                rect.width() > ATLAS_LIMIT || rect.height() > ATLAS_LIMIT) {
                clear(view)
                return false
            }
            val width = rect.width().toFloat()
            val height = rect.height().toFloat()
            val radius = minOf(nativeRadius, minOf(width, height) * .5f)
            val layer = existing ?: Layer(api, api.getNode.invoke(view) as RenderNode)
            val source = sources[view]?.get()
                ?: runCatching { api.getSource?.invoke(view) as? View }.getOrNull()?.takeIf { it !== view }
            try {
                layer.update(rect, radius, params, source, api.smallBlur.getInt(view), api.bigBlur.getInt(view), view.width, view.height)
                if (existing == null) {
                    layers[view] = layer
                    layer.host.get()?.let { owners[it] = layer }
                    view.invalidateOutline()
                }
                if (mode == BACKGROUND_MODE) {
                    setMode(api, view, 0)
                    check(api.getMode.invoke(view) == 0) { "Native rectangular pass still active" }
                    view.invalidate()
                }
                return true
            } catch (error: Throwable) {
                clear(view)
                if (existing == null) layer.release()
                throw error
            }
        }

        private fun drop(view: View): Boolean {
            val layer = layers.remove(view) ?: return false
            layer.host.get()?.let(owners::remove)
            layer.release()
            view.invalidateOutline()
            view.invalidate()
            return true
        }

        fun clear(view: View) {
            val api = contract ?: return
            if (!drop(view)) return
            if (api.getMode.invoke(view) == 0) setMode(api, view, BACKGROUND_MODE)
        }

        private fun setMode(api: Contract, view: View, mode: Int) {
            writingMode = true
            try { api.setMode.invoke(view, mode) } finally { writingMode = false }
        }

        private class Layer(private val api: Contract, hostNode: RenderNode) {
            val host = WeakReference(hostNode)
            val node = RenderNode("MyHyperOS sidebar glass composite")
            private val glass = RenderNode("MyHyperOS sidebar path glass")
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            private val edgeCoverage = SystemUiEdgeCoverage(paddedMaterial = true)
            private var last: FloatArray? = null
            private val bounds = Rect()
            private var radius = 0f
            private var source = WeakReference<View>(null)
            private var small = -1
            private var big = -1
            private var lastViewW = -1
            private var lastViewH = -1

            init {
                api.setMaterial.invoke(glass, BIONICS)
                api.setNodeMode.invoke(glass, PATH_MODE)
                api.setSurface.invoke(glass, PATH_SURFACE)
                api.useGlassPaint.invoke(paint, true)
                api.maxAtlas.invoke(paint, ATLAS_LIMIT, ATLAS_LIMIT)
            }

            fun isStable(viewW: Int, viewH: Int, smallBlur: Int, bigBlur: Int): Boolean =
                viewW == lastViewW && viewH == lastViewH &&
                    small == smallBlur && big == bigBlur &&
                    node.hasDisplayList() && glass.hasDisplayList()

            fun release() {
                node.discardDisplayList()
                glass.discardDisplayList()
            }

            fun update(
                rect: Rect,
                r: Float,
                params: FloatArray,
                nextSource: View?,
                smallBlur: Int,
                bigBlur: Int,
                viewW: Int,
                viewH: Int,
            ) {
                lastViewW = viewW
                lastViewH = viewH
                val geometryChanged = bounds != rect || radius != r
                val compositeChanged = geometryChanged || !node.hasDisplayList()
                val rerecord = compositeChanged || !glass.hasDisplayList() ||
                    params[EDGE_WIDTH] != last?.get(EDGE_WIDTH) || params[EDGE_POWER] != last?.get(EDGE_POWER)
                if (last !== params) {
                    api.nodeToken.invoke(glass, params)
                    last = params
                }
                if (source.get() !== nextSource) {
                    api.nodeSource.invoke(glass, nextSource?.let { api.getNode.invoke(it) })
                    source = WeakReference(nextSource)
                }
                if (small != smallBlur || big != bigBlur) {
                    api.nodeBlur.invoke(glass, smallBlur, bigBlur)
                    small = smallBlur
                    big = bigBlur
                }
                if (rerecord) {
                    val width = rect.width()
                    val height = rect.height()
                    val rounded = r > 0f
                    val padX = if (rounded) minOf(EDGE_PADDING, (ATLAS_LIMIT - width) / 2) else 0
                    val padY = if (rounded) minOf(EDGE_PADDING, (ATLAS_LIMIT - height) / 2) else 0
                    val glassWidth = width + 2 * padX
                    val glassHeight = height + 2 * padY
                    val path = SystemUiGlasmioCurve.contour(width.toFloat(), height.toFloat(), r)
                    val atlasPath = if (padX == 0 && padY == 0) path else Path().also {
                        path.transform(Matrix().apply {
                            setScale(glassWidth.toFloat() / width, glassHeight.toFloat() / height)
                        }, it)
                    }
                    if (geometryChanged) {
                        glass.setPosition(-padX, -padY, width + padX, height + padY)
                        api.nodeClip.invoke(
                            glass,
                            -SAMPLE_PADDING,
                            -SAMPLE_PADDING,
                            glassWidth + SAMPLE_PADDING,
                            glassHeight + SAMPLE_PADDING,
                        )
                        node.setPosition(rect.left, rect.top, rect.right, rect.bottom)
                    }
                    paint.strokeWidth = params[EDGE_WIDTH]
                    paint.strokeMiter = params[EDGE_POWER]
                    val atlas = glass.beginRecording(glassWidth, glassHeight)
                    try { atlas.drawPath(atlasPath, paint) } finally { glass.endRecording() }
                    if (compositeChanged) {
                        val canvas = node.beginRecording(width, height)
                        try {
                            if (rounded && !edgeCoverage.clip(canvas, path, width, height)) canvas.clipPath(path)
                            canvas.drawRenderNode(glass)
                        } finally { node.endRecording() }
                    }
                    bounds.set(rect)
                    radius = r
                }
            }
        }
    }
}
