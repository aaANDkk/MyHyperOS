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
import android.graphics.Path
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
 * Faithful port of XiaomiHelper's media ambient light (`AmbientLight.kt` +
 * `MediaControlBgFactory.kt`), cleanly adapted to MyHyperOS:
 *  1. Notification Center media card (`MiuiMediaViewControllerImpl`):
 *     Exact XiaomiHelper lifecycle, `LayoutParams(0, 0)` + `ConstraintSet` to `PARENT_ID`,
 *     exact `updateNotificationMode`, exact `getMainColorHCT` (64x64) & `extractArtworkAmbientColor`
 *     (48x48, hardware-bitmap-safe), plus exact corner matching to `mediaBg` (Glasmio G2 when
 *     `SystemUiGlass.usesPanelRadius(original)` is active, stock `RoundRect` otherwise — zero
 *     90-degree square corners on phone or tablet lockscreen).
 *  2. Super Island media card (`MiuiIslandMediaViewBinderImpl`):
 *     Preserves HyperOS 4's native `MusicBgView` (which natively matches our Glasmio expanded
 *     island corners and stretches cleanly in pull-down mini-window) and injects XiaomiHelper's
 *     48x48 optimized dominant color into `MusicBgView.setGradientColor` when optimized color is ON.
 */
internal object SystemUiMediaAmbientLight {
    private const val SYSTEM_UI = "com.android.systemui"
    private const val AMBIENT_SAMPLE_SIZE = 48
    private const val AMBIENT_HUE_BUCKETS = 12
    private const val MIN_AMBIENT_ALPHA = 0x40
    private const val MIN_AMBIENT_SATURATION = 0.12f

    // androidx.constraintlayout.widget.ConstraintSet edge constants
    private const val CS_PARENT_ID = 0
    private const val CS_TOP = 3
    private const val CS_BOTTOM = 4
    private const val CS_START = 6
    private const val CS_END = 7

    private val main = Handler(Looper.getMainLooper())
    private val players = CopyOnWriteArrayList<Player>()
    private val ncOwners = Collections.newSetFromMap(WeakHashMap<Any, Boolean>())
    private val diOwners = Collections.newSetFromMap(WeakHashMap<Any, Boolean>())
    private val diRequestSeq = WeakHashMap<Any, Long>()
    private val artworkAmbientColorMap = WeakHashMap<Icon, Int>()

    private var classLoader: ClassLoader? = null
    private var ncHooked = false
    private var diHooked = false

    @Volatile private var ncEnabled = false
    @Volatile private var colorOpt = true

    private val worker by lazy {
        Executors.newSingleThreadExecutor { task ->
            Thread(task, "MyHyperOS-AmbientColor").apply { isDaemon = true }
        }
    }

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
            synchronized(artworkAmbientColorMap) { artworkAmbientColorMap.clear() }
            players.forEach { player ->
                val owner = player.owner.get() ?: return@forEach
                val ctx = ncContext?.get(owner) as? Context ?: return@forEach
                val media = ncMediaData?.get(owner) ?: return@forEach
                val pkg = fldPackageName?.get(media) as? String ?: return@forEach
                val artwork = fldArtwork?.get(media) as? Icon
                updateColor(player, ctx, media, pkg, artwork, force = true)
            }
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
    // Reflection handles (matching XiaomiHelper)
    // -------------------------------------------------------------------------
    private val clzMediaData by lazy {
        loadClass("com.android.systemui.media.controls.shared.model.MediaData")
    }
    private val fldIsPlaying by lazy { resolveField(clzMediaData, "isPlaying") }
    private val fldArtwork by lazy { resolveField(clzMediaData, "artwork") }
    private val fldPackageName by lazy { resolveField(clzMediaData, "packageName") }
    private val clzMiPalette by lazy { loadClass("miuix.mipalette.MiPalette") }
    private val metGetMainColorHCT by lazy {
        runCatching { clzMiPalette?.getMethod("getMainColorHCT", Bitmap::class.java) }.getOrNull()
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
    private val metAcquireApplicationIcon by lazy {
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
    private var ncFullAodController: Field? = null
    private var ncMediaBgField: Field? = null

    private var diHolder: Field? = null
    private var diDummyHolder: Field? = null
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

    private fun isSystemInDarkMode(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    // -------------------------------------------------------------------------
    // Player & Background state (mirroring XiaomiHelper)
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
        fun accepts(result: Long): Boolean = request == result && owner.get() != null

        fun updatePlayback() {
            main?.drawable?.apply {
                if (animateMain) resume() else pause()
            }
        }
    }

    private class Background(
        holder: Any,
        overlay: ImageView,
        private val onInvalidateClip: () -> Unit,
    ) {
        val holder = WeakReference(holder)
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
            overlay.get()?.let {
                it.setImageDrawable(null)
                (it.parent as? ViewGroup)?.removeView(it)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Notification Center hooks (exact XiaomiHelper hooks)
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
            updateMedia(player, ncContext?.get(controller) as? Context, media, updated)
        }
    }

    private fun updateNotificationMode(controller: Any, player: Player) {
        val context = ncContext?.get(controller) as? Context ?: return
        val fullAod = ncFullAodController?.get(controller)?.let { runCatching { lazyGet?.invoke(it) }.getOrNull() }
        val dark = player.inFullAod || isSystemInDarkMode(context) ||
            (fullAod != null && runCatching { enableFullAod?.get(fullAod) }.getOrNull() == true)
        player.main?.drawable?.apply {
            setLightMode(!dark)
            invalidateSelf()
        }
    }

    // -------------------------------------------------------------------------
    // Super Island native MusicBgView color-optimization hook
    // -------------------------------------------------------------------------
    private fun hookDynamicIslandColorOpt(loader: ClassLoader) {
        val type = Class.forName(
            "com.android.systemui.statusbar.notification.mediaisland.MiuiIslandMediaViewBinderImpl",
            false,
            loader,
        )
        diHolder = resolveField(type, "holder")
        diDummyHolder = resolveField(type, "dummyHolder")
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
                for (holderField in arrayOf(diHolder, diDummyHolder)) {
                    val holder = holderField?.get(liveBinder) ?: continue
                    val bgView = diMediaBgField?.get(holder) ?: continue
                    runCatching { musicBgSetGradientColor?.invoke(bgView, color, palette) }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Background installation (exact XiaomiHelper ConstraintSet + Glasmio corner clip)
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

    private fun addAmbientLightView(parent: ViewGroup, overlay: ImageView, index: Int) {
        parent.addView(overlay, index, ViewGroup.LayoutParams(0, 0))
        if (csLayoutClass?.isInstance(parent) == true && csCtor != null &&
            csClone != null && csConnect != null && csApplyTo != null
        ) {
            val cs = csCtor!!.newInstance()
            csClone!!.invoke(cs, parent)
            csConnect!!.invoke(cs, overlay.id, CS_START, CS_PARENT_ID, CS_START)
            csConnect!!.invoke(cs, overlay.id, CS_END, CS_PARENT_ID, CS_END)
            csConnect!!.invoke(cs, overlay.id, CS_TOP, CS_PARENT_ID, CS_TOP)
            csConnect!!.invoke(cs, overlay.id, CS_BOTTOM, CS_PARENT_ID, CS_BOTTOM)
            csApplyTo!!.invoke(cs, parent)
        } else {
            overlay.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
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

        val probeOutline = Outline()
        var cachedW = -1
        var cachedH = -1
        var cachedR = -1f
        var cachedGlasmio = false
        var cachedConfigGen = -1
        var cachedPath: Path? = null
        var clipDirty = true

        fun readTargetRadius(view: View): Float {
            probeOutline.setEmpty()
            runCatching { original.outlineProvider?.getOutline(view, probeOutline) }
            val rawR = probeOutline.radius
            if (probeOutline.isEmpty || !rawR.isFinite() || rawR <= 0f) return 0f
            val usePanel = SystemUiGlass.usesPanelRadius(original)
            val scaled = if (usePanel) SystemUiGlass.scaledCornerRadius(original, rawR) else rawR
            return SystemUiMaterial.fittedRadius(view.width.toFloat(), view.height.toFloat(), scaled)
        }

        val overlay = object : ImageView(original.context) {
            override fun onDraw(canvas: Canvas) {
                val config = SystemUiGlass.config
                if (width > 0 && height > 0 &&
                    config != null &&
                    config.enabled &&
                    config.systemUiShadeContinuousCorners &&
                    SystemUiGlass.usesPanelRadius(original)
                ) {
                    val glasmio = config.systemUiGlasmioCurve
                    val configGen = SystemUiGlass.currentConfigGeneration
                    if (clipDirty || cachedPath == null || cachedW != width || cachedH != height ||
                        cachedGlasmio != glasmio || cachedConfigGen != configGen
                    ) {
                        val r = readTargetRadius(this)
                        if (r > 0f) {
                            if (cachedPath == null || cachedW != width || cachedH != height ||
                                cachedR != r || cachedGlasmio != glasmio
                            ) {
                                cachedPath = SystemUiGlassCurve.contour(
                                    width.toFloat(),
                                    height.toFloat(),
                                    r,
                                    slider = false,
                                    glasmio = glasmio,
                                )
                            }
                            cachedW = width
                            cachedH = height
                            cachedR = r
                            cachedGlasmio = glasmio
                            cachedConfigGen = configGen
                            clipDirty = false
                        } else {
                            cachedPath = null
                            cachedR = 0f
                            cachedW = width
                            cachedH = height
                            cachedGlasmio = glasmio
                            cachedConfigGen = configGen
                            clipDirty = false
                        }
                    }
                    val path = cachedPath
                    if (path != null) {
                        val save = canvas.save()
                        try {
                            canvas.clipPath(path)
                            super.onDraw(canvas)
                        } finally {
                            canvas.restoreToCount(save)
                        }
                        return
                    }
                }
                super.onDraw(canvas)
            }

            override fun onVisibilityChanged(changedView: View, visibility: Int) {
                super.onVisibilityChanged(changedView, visibility)
                if (visibility == View.VISIBLE && isShown) drawable?.invalidateSelf()
            }

            override fun onWindowVisibilityChanged(visibility: Int) {
                super.onWindowVisibilityChanged(visibility)
                if (visibility == View.VISIBLE && isShown) drawable?.invalidateSelf()
            }

            override fun onAttachedToWindow() {
                super.onAttachedToWindow()
                post { if (isAttachedToWindow) SystemUiNativeCorners.update(this) }
                if (isShown) drawable?.invalidateSelf()
            }
        }.apply {
            id = overlayId
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    clipDirty = true
                    original.outlineProvider?.getOutline(view, outline)
                    val rawR = outline.radius
                    if (!outline.isEmpty && rawR.isFinite() && rawR > 0f && view.width > 0 && view.height > 0) {
                        val usePanel = SystemUiGlass.usesPanelRadius(original)
                        val config = SystemUiGlass.config
                        val glasmioActive = usePanel && config?.enabled == true && config.systemUiShadeContinuousCorners
                        val scaled = if (usePanel) SystemUiGlass.scaledCornerRadius(original, rawR) else rawR
                        val fitted = SystemUiMaterial.fittedRadius(view.width.toFloat(), view.height.toFloat(), scaled)
                        if (fitted > 0f) {
                            // Keep hardware RoundRect outline at 0.88x when Glasmio clipPath is active
                            // so it never clips the 45-degree Glasmio apex; exact RoundRect otherwise.
                            outline.setRoundRect(0, 0, view.width, view.height, if (glasmioActive) fitted * 0.88f else fitted)
                        }
                    }
                }
            }
            setImageDrawable(
                AmbientLightDrawable().apply {
                    start(skipIntro)
                    if (skipIntro) pause()
                },
            )
        }

        val bg = Background(holder, overlay) { clipDirty = true }
        try {
            addAmbientLightView(parent, overlay, index + 1)
            return bg
        } catch (failure: Throwable) {
            bg.restore()
            throw failure
        }
    }

    // -------------------------------------------------------------------------
    // Color extraction (exact XiaomiHelper MediaControlBgFactory + getMainColorHCT)
    // -------------------------------------------------------------------------
    private fun updateMedia(
        player: Player,
        context: Context?,
        media: Any,
        artworkUpdated: Boolean,
    ) {
        player.updatePlayback()
        val pkg = fldPackageName?.get(media) as? String ?: return
        val artwork = fldArtwork?.get(media) as? Icon
        if (context != null && (artworkUpdated || player.packageName != pkg || player.artwork !== artwork)) {
            updateColor(player, context, media, pkg, artwork, force = artworkUpdated)
        }
    }

    private fun updateColor(
        player: Player,
        context: Context,
        media: Any,
        pkg: String,
        artwork: Icon?,
        force: Boolean,
    ) {
        if (!force && player.packageName == pkg && player.artwork === artwork) return
        val request = player.nextRequest()
        val optimized = colorOpt
        player.packageName = pkg
        player.artwork = artwork
        worker.execute {
            val color = runCatching {
                if (optimized) {
                    getCachedArtworkAmbientColor(context, artwork) ?: runCatching {
                        extractArtworkAmbientColor(context.packageManager.getApplicationIcon(pkg))
                    }.getOrNull() ?: Color.TRANSPARENT
                } else {
                    val drawable = artwork?.let { runCatching { it.loadDrawable(context) }.getOrNull() }
                        ?: runCatching { metAcquireApplicationIcon?.invoke(null, context, media) as? Drawable }.getOrNull()
                    drawable?.let(::getMainColorHCT) ?: Color.TRANSPARENT
                }
            }.onFailure {
                XposedBridge.log("MyHyperOS ambient color extraction failed: $it")
            }.getOrDefault(Color.TRANSPARENT)

            main.post {
                if (!player.accepts(request) || player !in players) return@post
                player.main?.let {
                    it.drawable?.setGradientColor(color, it.overlay.get()?.isShown != true)
                }
                player.updatePlayback()
            }
        }
    }

    /** Exact XiaomiHelper getMainColorHCT (64x64) with Android 15/16 HARDWARE bitmap safety. */
    private fun getMainColorHCT(drawable: Drawable): Int? = runCatching {
        val safeDrawable = toSoftwareDrawable(drawable)
        val bmp = metDrawable2Bitmap?.invoke(null, safeDrawable, 64, 64) as? Bitmap ?: return@runCatching null
        try {
            metGetMainColorHCT?.invoke(null, bmp) as? Int
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
            if (safeDrawable !== drawable && safeDrawable is BitmapDrawable) {
                safeDrawable.bitmap?.takeIf { !it.isRecycled }?.recycle()
            }
        }
    }.getOrNull()

    private fun getCachedArtworkAmbientColor(context: Context, icon: Icon?): Int? {
        icon ?: return null
        synchronized(artworkAmbientColorMap) {
            artworkAmbientColorMap[icon]?.let { return it }
        }
        val drawable = runCatching { icon.loadDrawable(context) }.getOrNull() ?: return null
        val color = runCatching { extractArtworkAmbientColor(drawable) }.getOrNull() ?: return null
        synchronized(artworkAmbientColorMap) {
            artworkAmbientColorMap[icon] = color
        }
        return color
    }

    private fun toSoftwareDrawable(drawable: Drawable): Drawable {
        if (drawable is BitmapDrawable) {
            val bmp = drawable.bitmap
            if (bmp != null && !bmp.isRecycled && bmp.config == Bitmap.Config.HARDWARE) {
                val sw = bmp.copy(Bitmap.Config.ARGB_8888, false)
                if (sw != null) return BitmapDrawable(null, sw)
            }
        }
        return drawable
    }

    /** Exact XiaomiHelper MediaControlBgFactory.extractArtworkAmbientColor (48x48, 12 hue buckets). */
    private fun extractArtworkAmbientColor(drawable: Drawable): Int? {
        val safeDrawable = toSoftwareDrawable(drawable)
        val bitmap = Bitmap.createBitmap(AMBIENT_SAMPLE_SIZE, AMBIENT_SAMPLE_SIZE, Bitmap.Config.ARGB_8888)
        val previousBounds = Rect(safeDrawable.bounds)
        return try {
            safeDrawable.bounds = Rect(0, 0, AMBIENT_SAMPLE_SIZE, AMBIENT_SAMPLE_SIZE)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.TRANSPARENT)
            safeDrawable.draw(canvas)

            val pixels = IntArray(AMBIENT_SAMPLE_SIZE * AMBIENT_SAMPLE_SIZE)
            bitmap.getPixels(pixels, 0, AMBIENT_SAMPLE_SIZE, 0, 0, AMBIENT_SAMPLE_SIZE, AMBIENT_SAMPLE_SIZE)

            val weights = FloatArray(AMBIENT_HUE_BUCKETS)
            val red = FloatArray(AMBIENT_HUE_BUCKETS)
            val green = FloatArray(AMBIENT_HUE_BUCKETS)
            val blue = FloatArray(AMBIENT_HUE_BUCKETS)
            for (pixel in pixels) {
                val alpha = (pixel ushr 24) and 0xff
                if (alpha < MIN_AMBIENT_ALPHA) continue
                val r = (pixel ushr 16) and 0xff
                val g = (pixel ushr 8) and 0xff
                val b = pixel and 0xff
                val max = maxOf(r, g, b)
                if (max == 0) continue
                val min = minOf(r, g, b)
                val delta = max - min
                val sat = delta.toFloat() / max.toFloat()
                if (sat < MIN_AMBIENT_SATURATION) continue
                val hue = when {
                    delta == 0 -> 0f
                    max == r -> ((g - b).toFloat() / delta + (if (g < b) 6f else 0f)) * 60f
                    max == g -> ((b - r).toFloat() / delta + 2f) * 60f
                    else -> ((r - g).toFloat() / delta + 4f) * 60f
                }
                val bucket = (hue / 360f * AMBIENT_HUE_BUCKETS)
                    .toInt()
                    .coerceIn(0, AMBIENT_HUE_BUCKETS - 1)
                val weight = alpha / 255f * (0.45f + 0.55f * sat)
                weights[bucket] += weight
                red[bucket] += r * weight
                green[bucket] += g * weight
                blue[bucket] += b * weight
            }
            val dominantBucket = weights.indices.maxByOrNull(weights::get) ?: return null
            val totalWeight = weights[dominantBucket]
            if (totalWeight <= 0f) return null
            Color.rgb(
                (red[dominantBucket] / totalWeight).toInt().coerceIn(0, 255),
                (green[dominantBucket] / totalWeight).toInt().coerceIn(0, 255),
                (blue[dominantBucket] / totalWeight).toInt().coerceIn(0, 255),
            )
        } finally {
            safeDrawable.bounds = previousBounds
            bitmap.recycle()
            if (safeDrawable !== drawable && safeDrawable is BitmapDrawable) {
                safeDrawable.bitmap?.takeIf { !it.isRecycled }?.recycle()
            }
        }
    }
}
