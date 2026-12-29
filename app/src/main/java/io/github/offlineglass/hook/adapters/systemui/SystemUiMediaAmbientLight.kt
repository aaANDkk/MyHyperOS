/*
 * Ported from HowieHChen/XiaomiHelper (GPL-3.0-or-later)
 * https://github.com/HowieHChen/XiaomiHelper
 * Copyright (C) 2026 HowieHChen, howie.dev@outlook.com
 */
package io.github.offlineglass.hook.adapters.systemui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.ref.WeakReference
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Clean, hardware-bitmap-safe ambient-light + optimized color extraction:
 *  1. Notification Center media card (`MiuiMediaViewControllerImpl`):
 *     Installs our high-efficiency `AmbientLightDrawable` clipped strictly to Glasmio G2
 *     continuous-curvature corners (`GlasmioAmbientOutline`), synced live with `mediaBg`.
 *  2. Super Island media card (`MiuiIslandMediaViewBinderImpl`):
 *     Preserves HyperOS 4's native `MusicBgView` (which already matches our Glasmio expanded
 *     island corners AND stretches cleanly in full color during pull-down-to-mini-window!),
 *     and injects our 48x48 HSV 12-hue-bucket dominant color directly into
 *     `MusicBgView.setGradientColor(int, int[])` whenever optimized color extraction is enabled.
 */
internal object SystemUiMediaAmbientLight {
    private const val SYSTEM_UI = "com.android.systemui"
    private const val AMBIENT_SAMPLE_SIZE = 48
    private const val AMBIENT_HUE_BUCKETS = 12
    private const val MIN_AMBIENT_ALPHA = 0x40
    private const val MIN_AMBIENT_SATURATION = 0.12f

    private val main = Handler(Looper.getMainLooper())
    private val players = CopyOnWriteArrayList<Player>()
    private val ncOwners = Collections.newSetFromMap(WeakHashMap<Any, Boolean>())
    private val diOwners = Collections.newSetFromMap(WeakHashMap<Any, Boolean>())
    private val diRequestSeq = WeakHashMap<Any, Long>()
    private val artworkColorCache = WeakHashMap<Icon, Int>()

    private var classLoader: ClassLoader? = null
    private var ncHooked = false
    private var diHooked = false

    @Volatile private var ncEnabled = false
    @Volatile private var colorOpt = true

    // Lazy single daemon thread created ONLY when color extraction actually runs.
    private val worker by lazy {
        Executors.newSingleThreadExecutor { task ->
            Thread(task, "MyHyperOS-AmbientColor").apply { isDaemon = true }
        }
    }

    // Reusable 48x48 color-extraction scratch buffers (zero per-track heap allocations)
    private val extractLock = Any()
    private val sampleBitmap by lazy {
        Bitmap.createBitmap(AMBIENT_SAMPLE_SIZE, AMBIENT_SAMPLE_SIZE, Bitmap.Config.ARGB_8888)
    }
    private val sampleCanvas by lazy { Canvas(sampleBitmap) }
    private val samplePaint by lazy { Paint(Paint.FILTER_BITMAP_FLAG) }
    private val samplePixels by lazy { IntArray(AMBIENT_SAMPLE_SIZE * AMBIENT_SAMPLE_SIZE) }
    private val bucketWeights by lazy { FloatArray(AMBIENT_HUE_BUCKETS) }
    private val bucketRed by lazy { FloatArray(AMBIENT_HUE_BUCKETS) }
    private val bucketGreen by lazy { FloatArray(AMBIENT_HUE_BUCKETS) }
    private val bucketBlue by lazy { FloatArray(AMBIENT_HUE_BUCKETS) }
    private val sampleHsv by lazy { FloatArray(3) }
    private val sampleBounds = Rect(0, 0, AMBIENT_SAMPLE_SIZE, AMBIENT_SAMPLE_SIZE)
    private val savedBounds = Rect()

    fun install(loader: ClassLoader) {
        classLoader = loader
        ensureHooksInstalled(loader)
    }

    fun configure(mediaAmbient: Boolean, islandAmbient: Boolean, optimizedColor: Boolean) {
        val nextNc = mediaAmbient || islandAmbient
        val ncChanged = ncEnabled != nextNc
        val colorChanged = colorOpt != optimizedColor
        ncEnabled = nextNc
        colorOpt = optimizedColor

        onMain { applyConfigure(ncChanged, colorChanged) }
    }

    fun refreshCorners() {
        if (players.isEmpty()) return
        onMain {
            players.forEach { player ->
                player.main?.invalidateClip()
            }
        }
    }

    private fun applyConfigure(ncChanged: Boolean, colorChanged: Boolean) {
        classLoader?.let(::ensureHooksInstalled)
        if (ncChanged) {
            if (ncEnabled) {
                ncOwners.toList().forEach { bindNotificationCenter(it) }
            } else {
                players.toList().forEach(::removePlayer)
            }
        }
        if (colorChanged) {
            synchronized(artworkColorCache) { artworkColorCache.clear() }
            players.forEach { player ->
                val owner = player.owner.get() ?: return@forEach
                val ctx = ncContext?.get(owner) as? Context ?: return@forEach
                val media = ncMediaData?.get(owner) ?: return@forEach
                val pkg = fldPackageName?.get(media) as? String ?: return@forEach
                val artwork = fldArtwork?.get(media) as? Icon
                val fallbackDrawable = ncArtworkDrawable?.get(owner) as? Drawable
                updateColor(player, ctx, media, pkg, artwork, fallbackDrawable, force = true)
            }
            // Refresh native Super Island MusicBgView colors immediately on live toggle.
            diOwners.toList().forEach { binder ->
                val media = diMediaData?.get(binder) ?: return@forEach
                val artDrawable = diArtworkDrawable?.get(binder) as? Drawable
                if (colorOpt) {
                    applyIslandOptimizedColor(binder, media, artDrawable)
                } else {
                    runCatching { diSetMusicBgShader?.invoke(binder, media, artDrawable) }
                }
            }
        }
        refreshCorners()
    }

    private fun ensureHooksInstalled(loader: ClassLoader) {
        if (!ncHooked) {
            ncHooked = true
            runCatching { hookNotificationCenter(loader) }
                .onFailure {
                    ncHooked = false
                    XposedBridge.log("MyHyperOS media ambient light hook unavailable: $it")
                }
        }
        if (!diHooked) {
            diHooked = true
            runCatching { hookDynamicIslandColorOpt(loader) }
                .onFailure {
                    diHooked = false
                    XposedBridge.log("MyHyperOS island color opt hook unavailable: $it")
                }
        }
    }

    // -------------------------------------------------------------------------
    // Cached reflection handles
    // -------------------------------------------------------------------------
    private val clzMediaData by lazy {
        loadClass("com.android.systemui.media.controls.shared.model.MediaData")
    }
    private val fldIsPlaying by lazy { resolveField(clzMediaData, "isPlaying") }
    private val fldArtwork by lazy { resolveField(clzMediaData, "artwork") }
    private val fldPackageName by lazy { resolveField(clzMediaData, "packageName") }
    private val clzMiPalette by lazy { loadClass("miuix.mipalette.MiPalette") }
    private val metGetMainColorHCT by lazy {
        runCatching {
            clzMiPalette?.getMethod("getMainColorHCT", Bitmap::class.java)
        }.getOrNull()
    }
    private val metDrawable2Bitmap by lazy {
        runCatching {
            loadClass("com.miui.utils.DrawableUtils")?.getMethod(
                "drawable2Bitmap",
                Drawable::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
        }.getOrNull()
    }
    private val metAcquireAppIcon by lazy {
        runCatching {
            loadClass("com.android.systemui.statusbar.notification.utils.NotificationUtil")
                ?.declaredMethods
                ?.firstOrNull { it.name == "acquireApplicationIcon" && it.parameterCount == 2 }
                ?.apply { isAccessible = true }
        }.getOrNull()
    }
    private val lazyGet by lazy {
        runCatching { loadClass("dagger.Lazy")?.getMethod("get") }.getOrNull()
    }
    private val enableFullAod by lazy {
        resolveField(
            loadClass("com.android.systemui.statusbar.notification.fullaod.NotifiFullAodController"),
            "mEnableFullAod",
        )
    }

    private var ncHolder: Field? = null
    private var ncContext: Field? = null
    private var ncMediaData: Field? = null
    private var ncArtworkUpdated: Field? = null
    private var ncArtworkDrawable: Field? = null
    private var ncFullAodController: Field? = null
    private var ncMediaBgField: Field? = null

    private var diHolder: Field? = null
    private var diContext: Field? = null
    private var diMediaData: Field? = null
    private var diArtworkDrawable: Field? = null
    private var diMediaBgField: Field? = null
    private var diSetMusicBgShader: Method? = null
    private var musicBgSetGradientColor: Method? = null

    private val csLayoutClass by lazy { loadClass("androidx.constraintlayout.widget.ConstraintLayout") }
    private val csClass by lazy { loadClass("androidx.constraintlayout.widget.ConstraintSet") }
    private val csCtor: Constructor<*>? by lazy {
        runCatching { csClass?.getDeclaredConstructor()?.apply { isAccessible = true } }.getOrNull()
    }
    private val csClone: Method? by lazy {
        runCatching { csClass?.getMethod("clone", csLayoutClass ?: return@runCatching null) }.getOrNull()
    }
    private val csConnect: Method? by lazy {
        runCatching {
            val i = Int::class.javaPrimitiveType
            csClass?.getMethod("connect", i, i, i, i)
        }.getOrNull()
    }
    private val csApplyTo: Method? by lazy {
        runCatching { csClass?.getMethod("applyTo", csLayoutClass ?: return@runCatching null) }.getOrNull()
    }

    private fun loadClass(name: String): Class<*>? =
        classLoader?.let { runCatching { Class.forName(name, false, it) }.getOrNull() }

    private fun resolveField(type: Class<*>?, name: String): Field? {
        var cur = type
        while (cur != null) {
            runCatching { return cur.getDeclaredField(name).apply { isAccessible = true } }
            cur = cur.superclass
        }
        return null
    }

    // -------------------------------------------------------------------------
    // Notification Center Player & Background state
    // -------------------------------------------------------------------------
    private class Player(owner: Any) {
        val owner = WeakReference(owner)
        @Volatile var inFullAod = false
        var main: Background? = null
        var playing = false
        var packageName: String? = null
        var artwork: Icon? = null
        @Volatile var request = 0L

        val animateMain get() = playing && !inFullAod

        fun nextRequest(): Long = ++request
        fun accepts(token: Long) = request == token && owner.get() != null

        fun updatePlayback() {
            main?.drawable?.let { if (animateMain) it.resume() else it.pause() }
        }
    }

    private class Background(
        holder: Any,
        original: View,
        overlay: ImageView,
        private val layoutSync: View.OnLayoutChangeListener,
        private val onInvalidateClip: () -> Unit,
    ) {
        val holder = WeakReference(holder)
        val original = WeakReference(original)
        val overlay = WeakReference(overlay)
        val drawable: AmbientLightDrawable? get() = overlay.get()?.drawable as? AmbientLightDrawable

        fun invalidateClip() {
            onInvalidateClip()
            overlay.get()?.let {
                it.invalidateOutline()
                it.invalidate()
            }
        }

        fun restore() {
            drawable?.stop()
            original.get()?.removeOnLayoutChangeListener(layoutSync)
            overlay.get()?.let {
                it.setImageDrawable(null)
                (it.parent as? ViewGroup)?.removeView(it)
            }
        }
    }

    /**
     * Hardware-accelerated Canvas.clipPath() holder for exact Glasmio G2 continuous corners.
     * Android's Outline.canClip() returns false for Outline.setPath() (MODE_PATH), so clipToOutline
     * silently leaves 90-degree square corners! Clipping directly in Canvas.clipPath() matches
     * SystemUiNativePathGlass pixel-for-pixel on both phones and tablets (lockscreen & shade).
     */
    private class GlasmioClipCache(
        private val original: View,
    ) {
        private val probe = Outline()
        private val probeRect = Rect()
        private var cachedDimenId = -1
        private var cachedW = -1f
        private var cachedH = -1f
        private var cachedR = -1f
        private var cachedContinuous = false
        private var cachedGlasmio = false
        private var cachedPath: android.graphics.Path? = null
        private var dirty = true

        fun invalidate() {
            dirty = true
        }

        fun effectiveHeight(view: View, canvasClipBottom: Int): Int {
            var h = view.height
            if (canvasClipBottom in 1 until h) h = canvasClipBottom
            probe.setEmpty()
            runCatching { original.outlineProvider?.getOutline(original, probe) }
            if (!probe.isEmpty && probe.getRect(probeRect) && probeRect.bottom in 1 until h) {
                h = probeRect.bottom
            }
            return h
        }

        fun radiusFor(view: View, effW: Float, effH: Float): Float =
            readFittedRadius(view, effW, effH)

        fun path(view: View, effW: Float, effH: Float): android.graphics.Path? {
            if (effW <= 0f || effH <= 0f) return null
            val config = SystemUiGlass.config
            val continuous = config?.let { it.enabled && it.systemUiShadeContinuousCorners } ?: true
            val glasmio = config?.systemUiGlasmioCurve ?: true
            val radius = readFittedRadius(view, effW, effH)
            if (radius <= 0f) return null
            if (!dirty && cachedPath != null && cachedW == effW && cachedH == effH &&
                cachedR == radius && cachedContinuous == continuous && cachedGlasmio == glasmio
            ) {
                return cachedPath
            }
            val built = if (continuous) {
                SystemUiGlassCurve.contour(effW, effH, radius, slider = false, glasmio = glasmio)
            } else {
                android.graphics.Path().apply {
                    addRoundRect(0f, 0f, effW, effH, radius, radius, android.graphics.Path.Direction.CW)
                }
            }
            cachedPath = built
            cachedW = effW
            cachedH = effH
            cachedR = radius
            cachedContinuous = continuous
            cachedGlasmio = glasmio
            dirty = false
            return built
        }

        private fun readFittedRadius(view: View, w: Float, h: Float): Float {
            val liveGlassRadius = runCatching { SystemUiGlass.radius(original) }.getOrDefault(0f)
            if (liveGlassRadius.isFinite() && liveGlassRadius > 0f) {
                return SystemUiMaterial.fittedRadius(w, h, liveGlassRadius)
            }
            val res = view.resources
            var id = cachedDimenId
            if (id < 0) {
                id = res.getIdentifier("notification_item_bg_radius", "dimen", view.context.packageName)
                cachedDimenId = id
            }
            var raw = if (id != 0) runCatching { res.getDimension(id) }.getOrDefault(0f) else 0f
            if (!raw.isFinite() || raw <= 0f) {
                probe.setEmpty()
                runCatching { original.outlineProvider?.getOutline(original, probe) }
                if (!probe.isEmpty && probe.radius.isFinite() && probe.radius > 0f) {
                    raw = probe.radius
                }
            }
            if (!raw.isFinite() || raw <= 0f) return 0f
            val config = SystemUiGlass.config
            val scale = if (config?.enabled == true) {
                (config.systemUiNotificationCornerPercent / 100f).coerceIn(0f, 2f)
            } else {
                1f
            }
            return SystemUiMaterial.fittedRadius(w, h, raw * scale)
        }
    }

    // -------------------------------------------------------------------------
    // Notification Center media hooks
    // -------------------------------------------------------------------------
    private fun hookNotificationCenter(loader: ClassLoader) {
        val type = Class.forName(
            "com.android.systemui.statusbar.notification.mediacontrol.MiuiMediaViewControllerImpl",
            false,
            loader,
        )
        ncHolder = resolveField(type, "holder")
        ncContext = resolveField(type, "context")
        ncMediaData = resolveField(type, "mediaData")
        ncArtworkUpdated = resolveField(type, "isArtWorkUpdate")
        ncArtworkDrawable = resolveField(type, "artWorkDrawable")
        ncFullAodController = resolveField(type, "fullAodController")
        val holderCls = Class.forName(
            "com.android.systemui.statusbar.notification.mediacontrol.MiuiMediaViewHolder",
            false,
            loader,
        )
        ncMediaBgField = resolveField(holderCls, "mediaBg")

        type.declaredMethods.firstOrNull { it.name == "attach" && it.parameterCount == 1 }?.let { m ->
            XposedBridge.hookMethod(m, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.hasThrowable()) return
                    val controller = p.thisObject ?: return
                    onMain {
                        ncOwners.add(controller)
                        if (ncEnabled) bindNotificationCenter(controller)
                    }
                }
            })
        }
        type.declaredMethods.firstOrNull { it.name == "detach" && it.parameterCount == 0 }?.let { m ->
            XposedBridge.hookMethod(m, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    val controller = p.thisObject ?: return
                    onMain {
                        ncOwners.remove(controller)
                        find(controller)?.let(::removePlayer)
                    }
                }
            })
        }
        type.declaredMethods.firstOrNull { it.name == "bindMediaData" && it.parameterCount == 1 }?.let { m ->
            XposedBridge.hookMethod(m, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.hasThrowable()) return
                    val controller = p.thisObject ?: return
                    val media = p.args[0]
                    onMain {
                        ncOwners.add(controller)
                        if (ncEnabled) bindNotificationCenter(controller, media)
                    }
                }
            })
        }
        type.declaredMethods.firstOrNull { it.name == "onFullAodStateChanged" && it.parameterCount == 1 }?.let { m ->
            XposedBridge.hookMethod(m, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (!ncEnabled || p.hasThrowable()) return
                    val controller = p.thisObject ?: return
                    val aod = p.args[0] == true
                    onMain {
                        val player = find(controller) ?: return@onMain
                        if (aod != player.inFullAod) player.main?.drawable?.animateNextResize()
                        player.inFullAod = aod
                        updateNotificationMode(controller, player)
                        player.updatePlayback()
                    }
                }
            })
        }
        type.declaredMethods.firstOrNull { it.name == "updateForegroundColors" && it.parameterCount == 0 }?.let { m ->
            XposedBridge.hookMethod(m, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (!ncEnabled || p.hasThrowable()) return
                    val controller = p.thisObject ?: return
                    onMain { find(controller)?.let { updateNotificationMode(controller, it) } }
                }
            })
        }
    }

    private fun bindNotificationCenter(controller: Any, boundMedia: Any? = null) {
        if (!ncEnabled) return
        val holder = ncHolder?.get(controller) ?: return removeOwner(controller)
        val media = ncMediaData?.get(controller) ?: boundMedia
        val player = find(controller) ?: Player(controller).also { players.add(it) }
        if (!ensureBackground(player, holder, media)) return
        updateNotificationMode(controller, player)
        if (media != null) {
            val updated = boundMedia != null && ncArtworkUpdated?.get(controller) == true
            val fallbackDrawable = ncArtworkDrawable?.get(controller) as? Drawable
            updateMedia(player, ncContext?.get(controller) as? Context, media, fallbackDrawable, updated)
        }
    }

    private fun updateNotificationMode(controller: Any, player: Player) {
        val ctx = ncContext?.get(controller) as? Context ?: return
        val fullAod = ncFullAodController?.get(controller)?.let { runCatching { lazyGet?.invoke(it) }.getOrNull() }
        val inDark = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        // HyperOS 4 liquid-glass / blur notification cards use white text on dark translucent glass
        // even in daytime light mode, so follow SystemUiGlass.darkSurface(mediaBg) for vibrant glow.
        val glassDark = player.main?.original?.get()?.let { SystemUiGlass.darkSurface(it) } ?: false
        val dark = player.inFullAod || inDark || glassDark ||
            (fullAod != null && runCatching { enableFullAod?.get(fullAod) }.getOrNull() == true)
        player.main?.drawable?.setLightMode(!dark)
    }

    // -------------------------------------------------------------------------
    // Super Island native MusicBgView color-optimization hook (zero view replacement!)
    // -------------------------------------------------------------------------
    private fun hookDynamicIslandColorOpt(loader: ClassLoader) {
        val type = Class.forName(
            "com.android.systemui.statusbar.notification.mediaisland.MiuiIslandMediaViewBinderImpl",
            false,
            loader,
        )
        diHolder = resolveField(type, "holder")
        diContext = resolveField(type, "context")
        diMediaData = resolveField(type, "mediaData")
        diArtworkDrawable = resolveField(type, "artWorkDrawable")
        val holderCls = Class.forName(
            "com.android.systemui.statusbar.notification.mediaisland.MiuiIslandMediaViewHolder",
            false,
            loader,
        )
        diMediaBgField = resolveField(holderCls, "mediaBgView")
        val musicBgCls = Class.forName("com.mi.widget.view.MusicBgView", false, loader)
        musicBgSetGradientColor = runCatching {
            musicBgCls.getMethod("setGradientColor", Int::class.javaPrimitiveType, IntArray::class.java)
        }.getOrNull()

        type.declaredMethods.firstOrNull { it.name == "detach" && it.parameterCount == 0 }?.let { m ->
            XposedBridge.hookMethod(m, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    val binder = p.thisObject ?: return
                    onMain { diOwners.remove(binder) }
                }
            })
        }

        val setShader = type.declaredMethods.firstOrNull { it.name == "setMusicBgShader" && it.parameterCount == 2 }
            ?.apply { isAccessible = true }
        diSetMusicBgShader = setShader
        setShader?.let { m ->
            XposedBridge.hookMethod(m, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.hasThrowable()) return
                    val binder = p.thisObject ?: return
                    val media = p.args[0] ?: return
                    val artDrawable = p.args[1] as? Drawable
                    onMain {
                        diOwners.add(binder)
                        if (colorOpt) applyIslandOptimizedColor(binder, media, artDrawable)
                    }
                }
            })
        }
    }

    private fun applyIslandOptimizedColor(binder: Any, media: Any, artDrawable: Drawable?) {
        val ctx = diContext?.get(binder) as? Context ?: return
        val pkg = fldPackageName?.get(media) as? String ?: return
        val artwork = fldArtwork?.get(media) as? Icon
        val seq = (diRequestSeq[binder] ?: 0L) + 1L
        diRequestSeq[binder] = seq
        val binderRef = WeakReference(binder)
        worker.execute {
            val color = runCatching {
                getCachedArtworkAmbientColor(ctx, artwork)
                    ?: artDrawable?.let(::extractArtworkAmbientColor)
                    ?: runCatching {
                        extractArtworkAmbientColor(ctx.packageManager.getApplicationIcon(pkg))
                    }.getOrNull()
            }.getOrNull() ?: return@execute
            val palette = AmbientLightDrawable.createRelatedColors(color)
            main.post {
                val liveBinder = binderRef.get() ?: return@post
                if (!colorOpt || diRequestSeq[liveBinder] != seq) return@post
                val holder = diHolder?.get(liveBinder) ?: return@post
                val bgView = diMediaBgField?.get(holder) ?: return@post
                runCatching {
                    musicBgSetGradientColor?.invoke(bgView, color, palette)
                }.onFailure {
                    XposedBridge.log("MyHyperOS island color apply failed: $it")
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Notification Center background installation & color extraction
    // -------------------------------------------------------------------------
    private fun find(owner: Any): Player? = players.firstOrNull { it.owner.get() === owner }
    private fun removeOwner(owner: Any) { find(owner)?.let(::removePlayer) }

    private fun removePlayer(player: Player) {
        if (players.remove(player)) {
            player.nextRequest()
            runCatching { player.main?.restore() }
            player.main = null
            player.packageName = null
            player.artwork = null
        }
    }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action()
        else main.post(action)
    }

    private fun ensureBackground(player: Player, holder: Any, media: Any?): Boolean {
        players.filter { it.owner.get() == null }.forEach(::removePlayer)
        // MediaData.isPlaying is boxed java.lang.Boolean in HyperOS 4; MUST use .get(), NOT .getBoolean().
        player.playing = media != null && runCatching { fldIsPlaying?.get(media) }.getOrNull() == true
        if (player.main?.holder?.get() === holder) return true
        runCatching { player.main?.restore() }
        player.main = null
        val skipIntro = media != null && !player.playing
        return runCatching {
            player.main = installBackground(holder, skipIntro) ?: return@runCatching false
            true
        }.onFailure {
            XposedBridge.log("MyHyperOS notification ambient light install failed: $it")
        }.getOrDefault(false)
    }

    private fun installBackground(holder: Any, skipIntro: Boolean): Background? {
        val original = ncMediaBgField?.get(holder) as? View ?: return null
        val parent = original.parent as? ViewGroup ?: return null
        val index = parent.indexOfChild(original)
        if (index < 0) return null

        val overlayId = runCatching {
            original.resources.getIdentifier("media_bg_view", "id", SYSTEM_UI)
        }.getOrDefault(0).takeIf { it != 0 && parent.findViewById<View>(it) == null }
            ?: View.generateViewId()

        val clipCache = GlasmioClipCache(original)
        val canvasClipRect = Rect()
        val overlay = object : ImageView(original.context) {
            private fun syncAmbientVisibility() {
                val d = drawable as? AmbientLightDrawable ?: return
                val active = isAttachedToWindow && isShown && windowVisibility == View.VISIBLE
                if (active) d.invalidateSelf() else d.cancelScheduledFrame()
            }
            override fun onDraw(canvas: Canvas) {
                val hasClip = canvas.getClipBounds(canvasClipRect)
                val effW = if (hasClip && canvasClipRect.right in 1 until width) canvasClipRect.right else width
                val effH = clipCache.effectiveHeight(this, if (hasClip) canvasClipRect.bottom else height)
                val d = drawable as? AmbientLightDrawable
                if (d != null && effW > 0 && effH > 0 && (d.bounds.right != effW || d.bounds.bottom != effH)) {
                    d.setBounds(0, 0, effW, effH)
                }
                val clip = clipCache.path(this, effW.toFloat(), effH.toFloat())
                if (clip != null) {
                    val save = canvas.save()
                    try {
                        canvas.clipPath(clip)
                        super.onDraw(canvas)
                    } finally {
                        canvas.restoreToCount(save)
                    }
                } else {
                    super.onDraw(canvas)
                }
            }
            override fun onWindowVisibilityChanged(visibility: Int) {
                super.onWindowVisibilityChanged(visibility)
                syncAmbientVisibility()
            }
            override fun onVisibilityChanged(changedView: View, visibility: Int) {
                super.onVisibilityChanged(changedView, visibility)
                syncAmbientVisibility()
            }
            override fun onAttachedToWindow() {
                super.onAttachedToWindow()
                syncAmbientVisibility()
            }
            override fun onDetachedFromWindow() {
                super.onDetachedFromWindow()
                (drawable as? AmbientLightDrawable)?.cancelScheduledFrame()
            }
        }.apply {
            id = overlayId
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val effW = view.width
                    val effH = clipCache.effectiveHeight(view, view.height)
                    if (effW <= 0 || effH <= 0) {
                        outline.setEmpty()
                        return
                    }
                    val r = clipCache.radiusFor(view, effW.toFloat(), effH.toFloat())
                    if (r > 0f) {
                        // RoundRect (canClip() == true) acts as a hardware backstop that encloses
                        // Glasmio(r) cleanly while guaranteeing 90-degree corners can never leak.
                        outline.setRoundRect(0, 0, effW, effH, r * 0.92f)
                    } else {
                        original.outlineProvider?.getOutline(view, outline)
                    }
                    outline.alpha = 0f
                }
            }
            setImageDrawable(
                AmbientLightDrawable().apply {
                    start(skipIntro)
                    if (skipIntro) pause()
                },
            )
        }

        // Sync overlay bounds with mediaBg if MiuiMediaNotificationControllerImpl.updateLayout$1()
        // applies normalLayout/tinyLayout ConstraintSet after attach().
        val layoutSync = View.OnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            val w = r - l
            val h = b - t
            if (w <= 0 || h <= 0) return@OnLayoutChangeListener
            if (overlay.width != w || overlay.height != h) {
                val lp = overlay.layoutParams
                if (lp != null && (lp.width != w || lp.height != h)) {
                    lp.width = w
                    lp.height = h
                    overlay.layoutParams = lp
                }
                overlay.layout(l, t, r, b)
            }
            clipCache.invalidate()
            overlay.invalidate()
        }

        val bg = Background(holder, original, overlay, layoutSync, clipCache::invalidate)
        try {
            val initW = if (original.width > 0) original.width else ViewGroup.LayoutParams.MATCH_PARENT
            val initH = if (original.height > 0) original.height else ViewGroup.LayoutParams.MATCH_PARENT
            parent.addView(overlay, index + 1, ViewGroup.LayoutParams(initW, initH))
            if (csLayoutClass?.isInstance(parent) == true && csCtor != null &&
                csClone != null && csConnect != null && csApplyTo != null
            ) {
                val anchorId = if (original.id != View.NO_ID) original.id else 0
                val cs = csCtor!!.newInstance()
                csClone!!.invoke(cs, parent)
                for (edge in intArrayOf(3, 4, 6, 7)) { // TOP, BOTTOM, START, END -> original mediaBg (or parent)
                    csConnect!!.invoke(cs, overlay.id, edge, anchorId, edge)
                }
                csApplyTo!!.invoke(cs, parent)
            }
            original.addOnLayoutChangeListener(layoutSync)
            if (original.width > 0 && original.height > 0) {
                overlay.layout(original.left, original.top, original.right, original.bottom)
            }
            return bg
        } catch (error: Throwable) {
            bg.restore()
            throw error
        }
    }

    private fun updateMedia(
        player: Player,
        context: Context?,
        media: Any,
        fallbackDrawable: Drawable?,
        artworkUpdated: Boolean,
    ) {
        player.updatePlayback()
        val pkg = fldPackageName?.get(media) as? String ?: return
        val artwork = fldArtwork?.get(media) as? Icon
        if (context != null && (artworkUpdated || player.packageName != pkg || player.artwork !== artwork)) {
            updateColor(player, context, media, pkg, artwork, fallbackDrawable, force = artworkUpdated)
        }
    }

    private fun updateColor(
        player: Player,
        context: Context,
        media: Any,
        pkg: String,
        artwork: Icon?,
        fallbackDrawable: Drawable?,
        force: Boolean,
    ) {
        if (!force && player.packageName == pkg && player.artwork === artwork) return
        val token = player.nextRequest()
        val useOptimized = colorOpt
        player.packageName = pkg
        player.artwork = artwork
        worker.execute {
            val color = runCatching {
                if (useOptimized) {
                    getCachedArtworkAmbientColor(context, artwork)
                        ?: fallbackDrawable?.let(::extractArtworkAmbientColor)
                        ?: runCatching {
                            extractArtworkAmbientColor(context.packageManager.getApplicationIcon(pkg))
                        }.getOrNull()
                        ?: Color.TRANSPARENT
                } else {
                    val drawable = artwork?.let { runCatching { it.loadDrawable(context) }.getOrNull() }
                        ?: fallbackDrawable
                        ?: runCatching { metAcquireAppIcon?.invoke(null, context, media) as? Drawable }.getOrNull()
                    drawable?.let(::getMainColorHCT)
                        ?: drawable?.let(::extractArtworkAmbientColor)
                        ?: Color.TRANSPARENT
                }
            }.onFailure {
                XposedBridge.log("MyHyperOS ambient color extraction failed: $it")
            }.getOrDefault(Color.TRANSPARENT)

            main.post {
                if (!player.accepts(token) || player !in players) return@post
                player.main?.let { bg ->
                    bg.drawable?.setGradientColor(color, bg.overlay.get()?.isShown != true)
                }
                player.updatePlayback()
            }
        }
    }

    private fun getMainColorHCT(drawable: Drawable): Int? = runCatching {
        if (drawable is BitmapDrawable) {
            val bmp = drawable.bitmap
            if (bmp != null && !bmp.isRecycled) {
                val sw = if (bmp.config == Bitmap.Config.HARDWARE) {
                    bmp.copy(Bitmap.Config.ARGB_8888, false)
                } else {
                    bmp
                }
                if (sw != null) {
                    return@runCatching try {
                        metGetMainColorHCT?.invoke(null, sw) as? Int
                    } finally {
                        if (sw !== bmp) sw.recycle()
                    }
                }
            }
        }
        val bmp = metDrawable2Bitmap?.invoke(null, drawable, 64, 64) as? Bitmap ?: return@runCatching null
        metGetMainColorHCT?.invoke(null, bmp) as? Int
    }.getOrNull()

    private fun getCachedArtworkAmbientColor(context: Context, icon: Icon?): Int? {
        icon ?: return null
        synchronized(artworkColorCache) {
            artworkColorCache[icon]?.let { return it }
        }
        val drawable = runCatching { icon.loadDrawable(context) }.getOrNull() ?: return null
        val color = runCatching { extractArtworkAmbientColor(drawable) }.getOrNull() ?: return null
        synchronized(artworkColorCache) {
            artworkColorCache[icon] = color
        }
        return color
    }

    private fun drawDrawableToSampleBitmap(drawable: Drawable): Boolean {
        if (drawable is BitmapDrawable) {
            val src = drawable.bitmap
            if (src != null && !src.isRecycled) {
                // Critical on Android 15/16: Icon.loadDrawable() often returns a HARDWARE bitmap
                // which throws IllegalStateException if drawn directly onto a software Canvas.
                val sw = if (src.config == Bitmap.Config.HARDWARE) {
                    src.copy(Bitmap.Config.ARGB_8888, false)
                } else {
                    src
                }
                if (sw != null) {
                    return try {
                        sampleCanvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                        sampleCanvas.drawBitmap(sw, null, sampleBounds, samplePaint)
                        true
                    } finally {
                        if (sw !== src) sw.recycle()
                    }
                }
            }
        }
        savedBounds.set(drawable.bounds)
        return try {
            drawable.bounds = sampleBounds
            sampleCanvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            drawable.draw(sampleCanvas)
            true
        } finally {
            drawable.bounds = savedBounds
        }
    }

    /** Zero-alloc, hardware-bitmap-safe 48x48 HSV 12-hue-bucket dominant color extraction. */
    private fun extractArtworkAmbientColor(drawable: Drawable): Int? = synchronized(extractLock) {
        if (!drawDrawableToSampleBitmap(drawable)) return null
        val pixels = samplePixels
        sampleBitmap.getPixels(pixels, 0, AMBIENT_SAMPLE_SIZE, 0, 0, AMBIENT_SAMPLE_SIZE, AMBIENT_SAMPLE_SIZE)

        val weights = bucketWeights
        val red = bucketRed
        val green = bucketGreen
        val blue = bucketBlue
        val hsv = sampleHsv
        weights.fill(0f)
        red.fill(0f)
        green.fill(0f)
        blue.fill(0f)

        for (pixel in pixels) {
            val alpha = (pixel ushr 24) and 0xff
            if (alpha < MIN_AMBIENT_ALPHA) continue
            val r = (pixel ushr 16) and 0xff
            val g = (pixel ushr 8) and 0xff
            val b = pixel and 0xff
            Color.RGBToHSV(r, g, b, hsv)
            if (hsv[1] < MIN_AMBIENT_SATURATION) continue
            val bucket = (hsv[0] / 360f * AMBIENT_HUE_BUCKETS)
                .toInt()
                .coerceIn(0, AMBIENT_HUE_BUCKETS - 1)
            val weight = (alpha / 255f) * (0.45f + 0.55f * hsv[1])
            weights[bucket] += weight
            red[bucket] += r * weight
            green[bucket] += g * weight
            blue[bucket] += b * weight
        }

        var dominant = -1
        var maxWeight = 0f
        for (i in 0 until AMBIENT_HUE_BUCKETS) {
            val w = weights[i]
            if (w > maxWeight) {
                maxWeight = w
                dominant = i
            }
        }
        if (dominant < 0 || maxWeight <= 0f) return null
        Color.rgb(
            (red[dominant] / maxWeight).toInt().coerceIn(0, 255),
            (green[dominant] / maxWeight).toInt().coerceIn(0, 255),
            (blue[dominant] / maxWeight).toInt().coerceIn(0, 255),
        )
    }
}
