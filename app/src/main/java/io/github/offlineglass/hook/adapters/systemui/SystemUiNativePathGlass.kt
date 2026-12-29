package io.github.offlineglass.hook.adapters.systemui

import android.graphics.Outline
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RecordingCanvas
import android.graphics.Rect
import android.graphics.RenderNode
import android.os.Looper
import android.view.View
import android.view.ViewOutlineProvider
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.WeakHashMap

/** The native path glass pass, isolated from the owning view's content. */
internal object SystemUiNativePathGlass {
    // The native clock uses these modes, clip margin and Paint parameters.
    private const val BIONICS = 1
    private const val BACKGROUND_MODE = 1
    private const val PATH_MODE = 3
    private const val PATH_SURFACE = 16
    private const val EDGE_WIDTH = 19
    private const val EDGE_POWER = 20
    private const val TOKEN_SIZE = 42
    private const val SAMPLE_PADDING = 50f
    private const val ATLAS_LIMIT = 2048
    // MiDrawGlassPath builds a pixel-sampled normal atlas. Keep its zero-alpha
    // threshold outside the final edge, including at diagonal corners.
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
        val getNode = SystemUiMemberContract.unique(view, "getRenderNode", node)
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

    private val tokens = WeakHashMap<View, FloatArray>()
    private val sources = WeakHashMap<View, WeakReference<View>>()
    private val layers = WeakHashMap<View, Layer>()
    private val owners = WeakHashMap<RenderNode, Layer>()
    private val dirtyViews = WeakHashMap<View, Boolean>()
    private val outline = Outline()
    private val rect = Rect()
    private var contract: Contract? = null
    private var installed = false
    private var writingMode = false
    val isWritingMode: Boolean get() = writingMode
    private var recordings = 0
    private var mediaAtlasBuilds = 0
    private val seen = sortedSetOf<String>()

    fun markDirty(view: View) {
        if (layers.containsKey(view) || tokens.containsKey(view)) dirtyViews[view] = true
    }

    fun consumeDirty(view: View): Boolean = dirtyViews.remove(view) == true

    fun install() {
        if (installed || android.os.Build.VERSION.SDK_INT < 34) return // PathIterator capability.
        installed = true
        val hooks = mutableListOf<XC_MethodHook.Unhook>()
        runCatching {
            val api = Contract()
            hooks += XposedBridge.hookMethod(api.token, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (!onMain() || p.hasThrowable()) return
                    val view = p.thisObject as View
                    val value = p.args[0] as? FloatArray
                    if (value == null || value.size != TOKEN_SIZE || !value.all { it.isFinite() } ||
                        value[EDGE_WIDTH] <= 0f || value[EDGE_POWER] <= 0f) {
                        tokens.remove(view)
                        clear(view)
                        return
                    }
                    val existing = tokens[view]
                    if (existing == null || !existing.contentEquals(value)) {
                        tokens[view] = value.copyOf()
                        dirtyViews[view] = true
                        SystemUiIslandExpanded.onNativeGlassStateChanged(view)
                    }
                }
            })
            hooks += XposedBridge.hookMethod(api.selectSource, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (!onMain() || p.hasThrowable()) return
                    val view = p.thisObject as View
                    val source = p.args[0] as? View
                    if (source == null) {
                        if (sources.remove(view) != null) dirtyViews[view] = true
                    } else if (sources[view]?.get() !== source) {
                        sources[view] = WeakReference(source)
                        dirtyViews[view] = true
                    }
                }
            })
            hooks += XposedBridge.hookMethod(api.setMode, object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    if (!onMain() || writingMode) return
                    val view = p.thisObject as View
                    if (p.args[0] != BACKGROUND_MODE) {
                        if (layers.containsKey(view)) drop(view)
                    } else {
                        // On expanded Super Island views, song changes or screen lock/unlock re-enable
                        // mode=1 while the view is hidden. Drop any stale PATH_MODE layer immediately
                        // so applyGeometry never stamps a Path outline onto a mode=1 view!
                        if (SystemUiIslandExpanded.isTracked(view) && layers.containsKey(view)) {
                            drop(view)
                        }
                        dirtyViews[view] = true
                        SystemUiIslandExpanded.onBeforeRectangularBlur(view)
                    }
                }

                override fun afterHookedMethod(p: MethodHookParam) {
                    if (!onMain() || writingMode || p.hasThrowable()) return
                    val view = p.thisObject as View
                    if (p.args[0] == BACKGROUND_MODE) {
                        if (SystemUiIslandExpanded.isTracked(view)) {
                            SystemUiIslandExpanded.onNativeGlassStateChanged(view)
                        } else if (layers.containsKey(view) && view.isAttachedToWindow &&
                            view.isShown && view.width > 0 && view.height > 0
                        ) {
                            // Re-suppress native rectangular pass immediately so a view with an
                            // active PATH_MODE layer never flashes double glass for 1 frame.
                            runCatching { update(view) }
                        }
                    }
                }
            })
            hooks += XposedBridge.hookMethod(api.beginRecording, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (owners.isEmpty() || p.hasThrowable() || !onMain()) return
                    val layer = owners[p.thisObject] ?: return
                    val canvas = p.result as? RecordingCanvas ?: return
                    canvas.drawRenderNode(layer.node)
                    if (io.github.offlineglass.BuildConfig.DEBUG) {
                        if (recordings < Int.MAX_VALUE) recordings++
                        seen += layer.role
                    }
                }
            })
            contract = api
        }.onFailure { error ->
            installed = false
            hooks.forEach { it.unhook() }
            SystemUiGlass.diagnostic("native path glass contract: ${error.javaClass.simpleName}: ${error.message}")
        }
    }

    fun debugInput(view: View): String = if (layers.containsKey(view)) "path" else
        (contract?.getMode?.invoke(view) as? Int)?.toString() ?: "unknown"

    fun hasLayer(view: View) = layers.containsKey(view)
    fun hasToken(view: View) = tokens.containsKey(view)
    fun isRectangularNativeBlur(view: View): Boolean {
        val api = contract ?: return false
        return runCatching { (api.getMode.invoke(view) as? Int) == BACKGROUND_MODE }.getOrDefault(false)
    }

    private fun onMain() = Looper.myLooper() == Looper.getMainLooper()

    fun update(
        view: View,
        radiusOverride: Float? = null,
        sliderOverride: Boolean? = null,
        clipBoundsPath: Boolean = false,
    ): Boolean {
        val api = contract ?: return false
        val params = tokens[view]
        if (params == null || !view.isAttachedToWindow || !view.isShown || !view.isHardwareAccelerated ||
            api.material.getInt(view) != BIONICS) {
            clear(view)
            return false
        }
        val existing = layers[view]
        val isDirty = dirtyViews.remove(view) == true
        val providerGen = SystemUiBlur.providerGeneration
        // O(1) lossless steady-state fast-path for active non-notification cards during 120Hz shade scroll:
        // only triggers when a PATH_MODE layer already exists, no token/source/mode/outline/config/provider/size/blur
        // change occurred, and both HWUI display lists remain intact. Cold cards NEVER hit this branch.
        if (existing != null && !isDirty && radiusOverride == null && sliderOverride == null &&
            !SystemUiGlass.isNotificationBackground(view) &&
            existing.isSteady(
                view.width,
                view.height,
                api.smallBlur.getInt(view),
                api.bigBlur.getInt(view),
                SystemUiGlass.currentConfigGeneration,
                providerGen,
                clipBoundsPath,
            )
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
        var nativeRadius = outline.radius
        val launch = if (radiusOverride == null) SystemUiGlass.launchShape(view) else null
        var rectangular = outline.getRect(rect)
        // MediaPanelAnimator resizes media_panel_bg via setLeftTopRightBottom() before
        // GradientDrawable.bounds updates. Override only our local rect (read-only, never
        // mutating Drawable/View state here) so the PATH_MODE normal atlas tracks live bounds.
        if (SystemUiGlass.preservesNativeRadius(view) &&
            view.outlineProvider === ViewOutlineProvider.BACKGROUND &&
            view.width > 0 && view.height > 0 &&
            (!rectangular || (rect.left == 0 && rect.top == 0 && (rect.right != view.width || rect.bottom != view.height)))
        ) {
            rect.set(0, 0, view.width, view.height)
            rectangular = true
        }
        if (launch != null) {
            rect.set(launch.left, 0, launch.left + launch.width, launch.height)
        } else if (radiusOverride != null && (!rectangular || rect.isEmpty) && view.width > 0 && view.height > 0) {
            rect.set(0, 0, view.width, view.height)
            nativeRadius = radiusOverride
            rectangular = true
        } else if ((!rectangular || rect.isEmpty || !nativeRadius.isFinite() || nativeRadius <= 0f) &&
            view.width > 0 && view.height > 0) {
            // Control Center sliders keep their rounded outline on toggle_slider_inner
            // while progress_bg owns the native MiGlass material pass.
            val container = SystemUiGlass.sliderContainer(view)
                ?: SystemUiGlass.sliderCompanion(view)?.let(SystemUiGlass::sliderContainer)
            if (container != null && view.parent === container) {
                outline.setEmpty()
                container.outlineProvider?.getOutline(container, outline)
                val containerRadius = outline.radius
                if (containerRadius.isFinite() && containerRadius > 0f) {
                    rect.set(0, 0, view.width, view.height)
                    nativeRadius = containerRadius
                    rectangular = true
                }
            }
        }
        if ((!rectangular && launch == null) || rect.isEmpty || (!nativeRadius.isFinite() && radiusOverride == null) ||
            (radiusOverride == null && nativeRadius <= 0f && launch == null && existing == null && !SystemUiControlGeometry.hasFusionRadius(view)) ||
            rect.width() > ATLAS_LIMIT || rect.height() > ATLAS_LIMIT) {
            clear(view)
            return false
        }
        // A true circle has continuous curvature already.
        if (radiusOverride == null && SystemUiGlass.circular(view)) {
            clear(view)
            return false
        }
        val width = rect.width().toFloat()
        val height = rect.height().toFloat()
        val radius = SystemUiMaterial.fittedRadius(
            width,
            height,
            radiusOverride ?: launch?.topRadius ?: SystemUiGlass.scaledCornerRadius(
                view,
                SystemUiControlGeometry.nativeCardRadius(view) ?: nativeRadius,
            ),
        )
        if (radius <= 0f) {
            clear(view)
            return false
        }
        val bottomRadius = launch?.let { SystemUiMaterial.fittedRadius(width, height, it.bottomRadius) } ?: radius
        val layer = existing ?: Layer(api, api.getNode.invoke(view) as RenderNode, role(view))
        // Control Center secondary panels (e.g. media_panel_bg) sit after MainPanel and
        // secondaryBlurProvider (which sets MiBackgroundBlurMode=1 with scaleRatio=0 in Bionics).
        // Without an explicit chooseBackgroundBlurContainer, media_panel_bg refracts a different
        // backdrop than media_player (controlCenterBlurProvider, scaleRatio=0.075), snapping at swap.
        // Pin all Control Center PATH_MODE surfaces without an explicit source to the shared provider.
        val source = sources[view]?.get() ?: if (SystemUiScope.inControlCenter(view)) {
            SystemUiBlur.panelSource(view.rootView, null, notification = false)?.takeIf { it !== view }
        } else null
        try {
            val sourceChanged = layer.update(
                rect,
                radius,
                bottomRadius,
                sliderOverride ?: SystemUiGlass.usesSliderCurve(view),
                if (radiusOverride != null) false else SystemUiGlass.preservesNativeRadius(view),
                params,
                source,
                api.smallBlur.getInt(view),
                api.bigBlur.getInt(view),
                clipBoundsPath,
                view.width,
                view.height,
                SystemUiGlass.currentConfigGeneration,
                providerGen,
            )
            if (existing == null) {
                layers[view] = layer
                layer.host.get()?.let { owners[it] = layer }
                view.invalidateOutline()
                SystemUiGlass.sliderContainer(view)?.invalidateOutline()
            }
            if (mode == BACKGROUND_MODE) {
                setMode(api, view, 0)
                check(api.getMode.invoke(view) == 0) { "Native rectangular pass still active" }
                view.invalidate()
            } else if (sourceChanged) {
                view.invalidate()
            }
            return true
        } catch (error: Throwable) {
            clear(view)
            if (existing == null) layer.release()
            throw error
        }
    }

    private fun role(view: View): String = runCatching { view.resources.getResourceEntryName(view.id) }
        .getOrElse { view.javaClass.simpleName }

    private fun drop(view: View): Boolean {
        val layer = layers.remove(view) ?: return false
        layer.host.get()?.let(owners::remove)
        layer.release()
        SystemUiIslandExpanded.onNativeGlassDropped(view)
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

    fun dump() = "nativePathGlass bound=${contract != null} layers=${layers.size} recordings=$recordings roles=${seen.joinToString()} mediaAtlasBuilds=$mediaAtlasBuilds"

    private class Layer(private val api: Contract, hostNode: RenderNode, val role: String) {
        val host = WeakReference(hostNode)
        val node = RenderNode("LiquidTab native glass composite")
        private var glass = createGlassNode()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val edgeCoverage = SystemUiEdgeCoverage(paddedMaterial = true)
        private var last: FloatArray? = null
        private val bounds = Rect()
        private var radius = 0f
        private var bottomRadius = 0f
        private var glasmioCurve = false
        private var sliderCurve = false
        private var preservesRadiusExtent = false
        private var clipBounds = false
        private var source = WeakReference<View>(null)
        private var small = -1
        private var big = -1
        private var lastViewW = -1
        private var lastViewH = -1
        private var lastGlassW = -1
        private var lastGlassH = -1
        private var lastConfigGen = -1
        private var lastProviderGen = -1L

        private fun createGlassNode(): RenderNode = RenderNode("LiquidTab native path glass").also {
            api.setMaterial.invoke(it, BIONICS)
            api.setNodeMode.invoke(it, PATH_MODE)
            api.setSurface.invoke(it, PATH_SURFACE)
        }

        fun isSteady(viewW: Int, viewH: Int, smallBlur: Int, bigBlur: Int, configGen: Int,
            providerGen: Long, clipBoundsPath: Boolean): Boolean =
            viewW == lastViewW && viewH == lastViewH &&
                small == smallBlur && big == bigBlur &&
                lastConfigGen == configGen && lastProviderGen == providerGen &&
                clipBounds == clipBoundsPath &&
                node.hasDisplayList() && glass.hasDisplayList()

        init {
            api.useGlassPaint.invoke(paint, true)
            api.maxAtlas.invoke(paint, ATLAS_LIMIT, ATLAS_LIMIT)
        }

        fun release() {
            node.discardDisplayList()
            glass.discardDisplayList()
        }

        fun update(rect: Rect, r: Float, bottom: Float, slider: Boolean, preserveRadiusExtent: Boolean,
            params: FloatArray, nextSource: View?, smallBlur: Int, bigBlur: Int, clipBoundsPath: Boolean = false,
            viewW: Int = -1, viewH: Int = -1, configGen: Int = -1, providerGen: Long = -1L): Boolean {
            lastViewW = viewW
            lastViewH = viewH
            lastConfigGen = configGen
            lastProviderGen = providerGen
            val glasmio = SystemUiGlass.config?.systemUiGlasmioCurve == true
            val geometryChanged = glasmioCurve != glasmio || bounds != rect || radius != r || bottomRadius != bottom || sliderCurve != slider ||
                preservesRadiusExtent != preserveRadiusExtent || clipBounds != clipBoundsPath
            val width = rect.width()
            val height = rect.height()
            val rounded = r > 0f || bottom > 0f
            val padX = if (rounded) minOf(EDGE_PADDING, (ATLAS_LIMIT - width) / 2) else 0
            val padY = if (rounded) minOf(EDGE_PADDING, (ATLAS_LIMIT - height) / 2) else 0
            val glassWidth = width + 2 * padX
            val glassHeight = height + 2 * padY
            // HyperOS HWUI MiDrawGlassPath (PATH_MODE=3) caches the GPU normal-map atlas texture
            // per RenderNode. Reusing the expanded RenderNode while shrinking (e.g. media_panel_bg)
            // leaves the atlas shifted relative to the compact card until swap. Recreate only when
            // (glassWidth, glassHeight) actually changes (0 cost on steady/static cards) and rebind
            // the shared blur container onto the fresh node immediately.
            val recreated = geometryChanged && lastGlassW > 0 && (glassWidth != lastGlassW || glassHeight != lastGlassH)
            if (recreated) {
                glass.discardDisplayList()
                glass = createGlassNode()
                last = null
                source.clear()
                small = -1
                big = -1
            }
            val compositeChanged = geometryChanged || recreated || !node.hasDisplayList()
            val rerecord = compositeChanged || !glass.hasDisplayList() ||
                params[EDGE_WIDTH] != last?.get(EDGE_WIDTH) || params[EDGE_POWER] != last?.get(EDGE_POWER)
            if (last !== params) {
                api.nodeToken.invoke(glass, params)
                last = params
            }
            val sourceChanged = source.get() !== nextSource
            if (sourceChanged) {
                api.nodeSource.invoke(glass, nextSource?.let { api.getNode.invoke(it) })
                source = WeakReference(nextSource)
            }
            if (small != smallBlur || big != bigBlur) {
                api.nodeBlur.invoke(glass, smallBlur, bigBlur)
                small = smallBlur
                big = bigBlur
            }
            if (rerecord) {
                if (role == "media_panel_bg" && io.github.offlineglass.BuildConfig.DEBUG) mediaAtlasBuilds++
                val path = SystemUiGlassCurve.build(width.toFloat(), height.toFloat(), r, bottom, slider, preserveRadiusExtent, glasmio)
                // Scale the actual curve for the atlas. Both nodes keep the same
                // center in host space, including during asymmetric row expansion.
                val atlasPath = if (padX == 0 && padY == 0) path else android.graphics.Path().also {
                    path.transform(Matrix().apply {
                        setScale(glassWidth.toFloat() / width, glassHeight.toFloat() / height)
                    }, it)
                }
                if (geometryChanged || recreated) {
                    glass.setPosition(-padX, -padY, width + padX, height + padY)
                    api.nodeClip.invoke(glass, -SAMPLE_PADDING, -SAMPLE_PADDING,
                        glassWidth + SAMPLE_PADDING, glassHeight + SAMPLE_PADDING)
                    node.setPosition(rect.left, rect.top, rect.right, rect.bottom)
                }
                paint.strokeWidth = params[EDGE_WIDTH]
                paint.strokeMiter = params[EDGE_POWER]
                val atlas = glass.beginRecording(glassWidth, glassHeight)
                try { atlas.drawPath(atlasPath, paint) } finally { glass.endRecording() }
                if (compositeChanged) {
                    // A clip recorded inside a PATH_MODE node acts on its normal
                    // atlas. Apply fractional coverage to the finished material.
                    val canvas = node.beginRecording(width, height)
                    try {
                        if (rounded) {
                            if (clipBoundsPath) {
                                canvas.clipPath(path)
                                edgeCoverage.clip(canvas, path, width, height)
                            } else if (!edgeCoverage.clip(canvas, path, width, height)) {
                                canvas.clipPath(path)
                            }
                        }
                        canvas.drawRenderNode(glass)
                    } finally { node.endRecording() }
                }
                bounds.set(rect)
                radius = r
                bottomRadius = bottom
                glasmioCurve = glasmio
                sliderCurve = slider
                preservesRadiusExtent = preserveRadiusExtent
                clipBounds = clipBoundsPath
                lastGlassW = glassWidth
                lastGlassH = glassHeight
            }
            return sourceChanged
        }
    }
}
