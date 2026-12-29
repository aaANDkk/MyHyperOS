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
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.os.Bundle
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
import java.util.WeakHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Clean, lazy-installed ambient-light + optimized dominant-color extraction for:
 *  1. Notification Center media card (`MiuiMediaViewControllerImpl`)
 *  2. Super Island media card (`MiuiIslandMediaViewBinderImpl`, main + dummy holders)
 *
 * Adapted directly to MyHyperOS Glasmio G2 continuous-curvature corners so the ambient-light
 * overlay matches the exact corner radius and curve of the card without peeking outside.
 * Installs ZERO hooks and spawns ZERO worker threads while both toggles are disabled.
 */
internal object SystemUiMediaAmbientLight {
    private const val SYSTEM_UI = "com.android.systemui"
    private const val AMBIENT_SAMPLE_SIZE = 48
    private const val AMBIENT_HUE_BUCKETS = 12
    private const val MIN_AMBIENT_ALPHA = 0x40
    private const val MIN_AMBIENT_SATURATION = 0.12f

    private val main = Handler(Looper.getMainLooper())
    private val players = CopyOnWriteArrayList<Player>()
    private val ncOwners = java.util.Collections.newSetFromMap(WeakHashMap<Any, Boolean>())
    private val diOwners = java.util.Collections.newSetFromMap(WeakHashMap<Any, Boolean>())
    private val artworkColorCache = WeakHashMap<Icon, Int>()

    private var classLoader: ClassLoader? = null
    private var ncHooked = false
    private var diHooked = false

    @Volatile private var ncEnabled = false
    @Volatile private var diEnabled = false
    @Volatile private var colorOpt = true

    // Lazy single daemon thread created ONLY when ambient light is actually enabled and extracts color.
    private val worker by lazy {
        Executors.newSingleThreadExecutor { task ->
            Thread(task, "MyHyperOS-AmbientColor").apply { isDaemon = true }
        }
    }

    // Reusable 48x48 color-extraction scratch buffers (allocated lazily only if ambient light runs)
    private val extractLock = Any()
    private val sampleBitmap by lazy {
        Bitmap.createBitmap(AMBIENT_SAMPLE_SIZE, AMBIENT_SAMPLE_SIZE, Bitmap.Config.ARGB_8888)
    }
    private val sampleCanvas by lazy { Canvas(sampleBitmap) }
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
        // Install ultra-light lifecycle hooks on MiuiMediaViewControllerImpl / MiuiIslandMediaViewBinderImpl
        // (invoked only on media card attach/track change — zero idle overhead) so we never miss a
        // controller created before async config sync and can live-toggle without restarting SystemUI.
        ensureHooksInstalled(loader)
    }

    fun configure(mediaAmbient: Boolean, islandAmbient: Boolean, optimizedColor: Boolean) {
        val colorChanged = colorOpt != optimizedColor
        val ncChanged = ncEnabled != mediaAmbient
        val diChanged = diEnabled != islandAmbient
        ncEnabled = mediaAmbient
        diEnabled = islandAmbient
        colorOpt = optimizedColor

        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { applyConfigure(ncChanged, diChanged, colorChanged) }
        } else {
            applyConfigure(ncChanged, diChanged, colorChanged)
        }
    }

    fun refreshCorners() {
        if (players.isEmpty()) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { refreshCorners() }
            return
        }
        players.forEach { player ->
            player.main?.overlay?.get()?.invalidateOutline()
            player.dummy?.overlay?.get()?.invalidateOutline()
        }
    }

    private fun applyConfigure(ncChanged: Boolean, diChanged: Boolean, colorChanged: Boolean) {
        classLoader?.let(::ensureHooksInstalled)
        if (ncChanged) {
            if (ncEnabled) {
                ncOwners.toList().forEach { bindNotificationCenter(it) }
            } else {
                players.filter { !it.island }.forEach(::removePlayer)
            }
        }
        if (diChanged) {
            if (diEnabled) {
                diOwners.toList().forEach { bindDynamicIsland(it) }
            } else {
                players.filter { it.island }.forEach(::removePlayer)
            }
        }
        if (colorChanged) {
            synchronized(artworkColorCache) { artworkColorCache.clear() }
            players.forEach { player ->
                val owner = player.owner.get() ?: return@forEach
                val ctx = if (player.island) diContext?.get(owner) as? Context else ncContext?.get(owner) as? Context
                val media = if (player.island) diMediaData?.get(owner) else ncMediaData?.get(owner)
                if (ctx != null && media != null) {
                    val pkg = fldPackageName?.get(media) as? String ?: return@forEach
                    val artwork = fldArtwork?.get(media) as? Icon
                    updateColor(player, ctx, media, pkg, artwork, force = true)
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
            runCatching { hookDynamicIsland(loader) }
                .onFailure {
                    diHooked = false
                    XposedBridge.log("MyHyperOS island ambient light hook unavailable: $it")
                }
        }
    }

    // -------------------------------------------------------------------------
    // Cached reflection handles
    // -------------------------------------------------------------------------
    private val fldIsPlaying by lazy { resolveField(clzMediaData, "isPlaying") }
    private val fldArtwork by lazy { resolveField(clzMediaData, "artwork") }
    private val fldPackageName by lazy { resolveField(clzMediaData, "packageName") }
    private val clzMediaData by lazy {
        loadClass("com.android.systemui.media.controls.shared.model.MediaData")
    }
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
        resolveField(loadClass("com.android.systemui.statusbar.notification.fullaod.NotifiFullAodController"), "mEnableFullAod")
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
    private var diArtworkUpdated: Field? = null
    private var diOffset: Field? = null
    private var diMediaBgField: Field? = null

    private val csClass by lazy { loadClass("androidx.constraintlayout.widget.ConstraintSet") }
    private val csCtor: Constructor<*>? by lazy {
        runCatching { csClass?.getDeclaredConstructor()?.apply { isAccessible = true } }.getOrNull()
    }
    private val csClone: Method? by lazy {
        runCatching {
            val layout = loadClass("androidx.constraintlayout.widget.ConstraintLayout") ?: return@runCatching null
            csClass?.getMethod("clone", layout)
        }.getOrNull()
    }
    private val csConnect: Method? by lazy {
        runCatching {
            val i = Int::class.javaPrimitiveType
            csClass?.getMethod("connect", i, i, i, i)
        }.getOrNull()
    }
    private val csApplyTo: Method? by lazy {
        runCatching {
            val layout = loadClass("androidx.constraintlayout.widget.ConstraintLayout") ?: return@runCatching null
            csClass?.getMethod("applyTo", layout)
        }.getOrNull()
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
    // Player & Background state
    // -------------------------------------------------------------------------
    private class Player(owner: Any, val island: Boolean) {
        val owner = WeakReference(owner)
        @Volatile var inFullAod = false
        @Volatile var pullingDown = false
        var main: Background? = null
        var dummy: Background? = null
        var playing = false
        var packageName: String? = null
        var artwork: Icon? = null
        @Volatile var request = 0L

        val animateMain get() = playing && !inFullAod && !pullingDown
        val animateDummy get() = island && playing

        fun nextRequest(): Long = ++request
        fun accepts(token: Long) = request == token && owner.get() != null

        fun updatePlayback() {
            main?.drawable?.let { if (animateMain) it.resume() else it.pause() }
            dummy?.drawable?.let { if (animateDummy) it.resume() else it.pause() }
        }
    }

    private class Background(
        holder: Any,
        parent: ViewGroup,
        original: View,
        val index: Int,
        val replaced: Boolean,
        overlay: ImageView,
    ) {
        val holder = WeakReference(holder)
        private val parent = WeakReference(parent)
        private val original = WeakReference(original)
        private val params = WeakReference(original.layoutParams)
        val overlay = WeakReference(overlay)
        val drawable: AmbientLightDrawable? get() = overlay.get()?.drawable as? AmbientLightDrawable

        fun restore() {
            drawable?.stop()
            overlay.get()?.let {
                it.setImageDrawable(null)
                (it.parent as? ViewGroup)?.removeView(it)
            }
            if (!replaced) return
            val host = parent.get() ?: return
            val view = original.get() ?: return
            if (view.parent == null) {
                host.addView(view, index.coerceIn(0, host.childCount), params.get() ?: view.layoutParams)
            }
        }
    }

    /** Exact Glasmio G2 continuous-curvature outline synced with notification / island corner radius (zero-alloc cached). */
    private class GlasmioAmbientOutline(
        private val original: View,
        private val island: Boolean,
    ) : ViewOutlineProvider() {
        private val probe = Outline()
        private var cachedDimenId = -1
        private var cachedW = -1f
        private var cachedH = -1f
        private var cachedR = -1f
        private var cachedGlasmio = false
        private var cachedPath: android.graphics.Path? = null

        override fun getOutline(view: View, outline: Outline) {
            val w = view.width.toFloat()
            val h = view.height.toFloat()
            if (w <= 0f || h <= 0f) {
                outline.setEmpty()
                return
            }
            val config = SystemUiGlass.config
            val continuous = config?.let { it.enabled && it.systemUiShadeContinuousCorners } ?: true
            val glasmio = config?.systemUiGlasmioCurve ?: true
            val rawRadius = readRadius(view)
            if (rawRadius <= 0f) {
                original.outlineProvider?.getOutline(view, outline)
                outline.alpha = 0f
                return
            }
            val scale = if (!island && config?.enabled == true) {
                (config.systemUiNotificationCornerPercent / 100f).coerceIn(0f, 2f)
            } else {
                1f
            }
            val fitted = SystemUiMaterial.fittedRadius(w, h, rawRadius * scale)
            if (continuous && fitted > 0f) {
                val path = if (cachedPath != null && cachedW == w && cachedH == h &&
                    cachedR == fitted && cachedGlasmio == glasmio
                ) {
                    cachedPath!!
                } else {
                    SystemUiGlassCurve.contour(w, h, fitted, slider = false, glasmio = glasmio).also {
                        cachedPath = it
                        cachedW = w
                        cachedH = h
                        cachedR = fitted
                        cachedGlasmio = glasmio
                    }
                }
                outline.setPath(path)
            } else {
                outline.setRoundRect(0, 0, view.width, view.height, fitted)
            }
            outline.alpha = 0f
        }

        private fun readRadius(view: View): Float {
            val res = view.resources
            var id = cachedDimenId
            if (id < 0) {
                val dimenName = if (island) "island_radius" else "notification_item_bg_radius"
                id = res.getIdentifier(dimenName, "dimen", view.context.packageName)
                if (id == 0 && island) {
                    id = res.getIdentifier(dimenName, "dimen", "miui.systemui.plugin")
                }
                cachedDimenId = id
            }
            if (id != 0) {
                val value = runCatching { res.getDimension(id) }.getOrDefault(0f)
                if (value.isFinite() && value > 0f) return value
            }
            probe.setEmpty()
            runCatching { original.outlineProvider?.getOutline(view, probe) }
            return if (!probe.isEmpty && probe.radius.isFinite() && probe.radius > 0f) probe.radius else 0f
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
        SystemUiGlass.diagnostic("media ambient light hooks installed")
    }

    private fun bindNotificationCenter(controller: Any, boundMedia: Any? = null) {
        if (!ncEnabled) return
        val holder = ncHolder?.get(controller) ?: return removeOwner(controller)
        val media = ncMediaData?.get(controller) ?: boundMedia
        val player = find(controller) ?: Player(controller, island = false).also { players.add(it) }
        if (!ensureBackgrounds(player, holder, null, media)) return
        updateNotificationMode(controller, player)
        if (media != null) {
            val updated = boundMedia != null && ncArtworkUpdated?.get(controller) == true
            updateMedia(player, ncContext?.get(controller) as? Context, media, updated)
        }
    }

    private fun updateNotificationMode(controller: Any, player: Player) {
        val ctx = ncContext?.get(controller) as? Context ?: return
        val fullAod = ncFullAodController?.get(controller)?.let { runCatching { lazyGet?.invoke(it) }.getOrNull() }
        val inDark = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val dark = player.inFullAod || inDark || (fullAod != null && runCatching { enableFullAod?.get(fullAod) }.getOrNull() == true)
        player.main?.drawable?.setLightMode(!dark)
    }

    // -------------------------------------------------------------------------
    // Super Island media hooks
    // -------------------------------------------------------------------------
    private fun hookDynamicIsland(loader: ClassLoader) {
        val type = Class.forName(
            "com.android.systemui.statusbar.notification.mediaisland.MiuiIslandMediaViewBinderImpl",
            false,
            loader,
        )
        diHolder = resolveField(type, "holder")
        diDummyHolder = resolveField(type, "dummyHolder")
        diContext = resolveField(type, "context")
        diMediaData = resolveField(type, "mediaData")
        diArtworkUpdated = resolveField(type, "isArtWorkUpdate")
        diOffset = resolveField(type, "mediaBgTransYOffset")
        val holderCls = Class.forName(
            "com.android.systemui.statusbar.notification.mediaisland.MiuiIslandMediaViewHolder",
            false,
            loader,
        )
        diMediaBgField = resolveField(holderCls, "mediaBgView")

        type.declaredMethods.firstOrNull { it.name == "attach" && it.parameterCount == 2 }?.let { m ->
            XposedBridge.hookMethod(m, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.hasThrowable()) return
                    val binder = p.thisObject ?: return
                    onMain {
                        diOwners.add(binder)
                        if (diEnabled) bindDynamicIsland(binder)
                    }
                }
            })
        }
        type.declaredMethods.firstOrNull { it.name == "detach" && it.parameterCount == 0 }?.let { m ->
            XposedBridge.hookMethod(m, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    val binder = p.thisObject ?: return
                    onMain {
                        diOwners.remove(binder)
                        find(binder)?.let(::removePlayer)
                    }
                }
            })
        }
        type.declaredMethods.firstOrNull { it.name == "bindMediaData" && it.parameterCount == 1 }?.let { m ->
            XposedBridge.hookMethod(m, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.hasThrowable()) return
                    val binder = p.thisObject ?: return
                    val media = p.args[0]
                    onMain {
                        diOwners.add(binder)
                        if (diEnabled) bindDynamicIsland(binder, media)
                    }
                }
            })
        }
        runCatching {
            val collector = Class.forName(
                "com.android.systemui.statusbar.notification.mediaisland.MiuiIslandMediaViewBinderImpl\$attach\$4\$1",
                false,
                loader,
            )
            val binderField = resolveField(collector, "this\$0") ?: return@runCatching
            val emit = collector.declaredMethods.firstOrNull { it.name == "emit" && it.parameterCount == 2 }
                ?: return@runCatching
            val firstMethod = Class.forName("kotlin.Pair", false, loader).getMethod("getFirst")
            val secondMethod = Class.forName("kotlin.Pair", false, loader).getMethod("getSecond")
            XposedBridge.hookMethod(emit, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (!diEnabled || p.hasThrowable()) return
                    val owner = binderField.get(p.thisObject) ?: return
                    val pair = p.args[0] ?: return
                    val action = firstMethod.invoke(pair) as? String ?: return
                    val data = secondMethod.invoke(pair) as? Bundle
                    onMain {
                        val player = find(owner) ?: return@onMain
                        when (action) {
                            "pull_down_type_start" -> {
                                player.pullingDown = true
                                player.updatePlayback()
                            }
                            "pull_down_type_update" -> {
                                player.dummy?.overlay?.get()?.translationY = data?.getFloat("pull_down_action_offset_y") ?: 0f
                            }
                            "pull_down_type_finish" -> {
                                player.pullingDown = false
                                player.dummy?.overlay?.get()?.translationY = 0f
                                player.updatePlayback()
                            }
                        }
                    }
                }
            })
        }
        SystemUiGlass.diagnostic("island ambient light hooks installed")
    }

    private fun bindDynamicIsland(binder: Any, boundMedia: Any? = null) {
        if (!diEnabled) return
        val holder = diHolder?.get(binder) ?: return removeOwner(binder)
        val dummy = diDummyHolder?.get(binder)
        val media = diMediaData?.get(binder) ?: boundMedia
        val player = find(binder) ?: Player(binder, island = true).also { players.add(it) }
        if (!ensureBackgrounds(player, holder, dummy, media)) return
        player.dummy?.overlay?.get()?.translationY = (diOffset?.get(binder) as? Float) ?: 0f
        if (media != null) {
            val updated = boundMedia != null && diArtworkUpdated?.get(binder) == true
            updateMedia(player, diContext?.get(binder) as? Context, media, updated)
        }
    }

    // -------------------------------------------------------------------------
    // Background installation & color extraction
    // -------------------------------------------------------------------------
    private fun find(owner: Any): Player? = players.firstOrNull { it.owner.get() === owner }
    private fun removeOwner(owner: Any) { find(owner)?.let(::removePlayer) }

    private fun removePlayer(player: Player) {
        if (players.remove(player)) {
            player.nextRequest()
            listOfNotNull(player.main, player.dummy).forEach { bg ->
                runCatching { bg.restore() }
            }
            player.main = null
            player.dummy = null
            player.packageName = null
            player.artwork = null
        }
    }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action()
        else main.post(action)
    }

    private fun ensureBackgrounds(player: Player, holder: Any, dummy: Any?, media: Any?): Boolean {
        players.filter { it.owner.get() == null }.forEach(::removePlayer)
        // MediaData.isPlaying is boxed java.lang.Boolean in HyperOS 4; MUST use .get(), NOT .getBoolean().
        player.playing = media != null && runCatching { fldIsPlaying?.get(media) }.getOrNull() == true
        if (player.main?.holder?.get() === holder && player.dummy?.holder?.get() === dummy) return true
        listOfNotNull(player.main, player.dummy).forEach { runCatching { it.restore() } }
        player.main = null
        player.dummy = null
        val skipIntro = media != null && !player.playing
        return runCatching {
            player.main = installBackground(holder, player.island, skipIntro) ?: return@runCatching false
            if (dummy != null) {
                player.dummy = installBackground(dummy, true, skipIntro)
                if (player.dummy == null) {
                    player.main?.restore()
                    player.main = null
                    return@runCatching false
                }
            }
            true
        }.onFailure {
            XposedBridge.log("MyHyperOS ambient light install failed (island=${player.island}): $it")
        }.getOrDefault(false)
    }

    private fun installBackground(holder: Any, island: Boolean, skipIntro: Boolean): Background? {
        val original = (if (island) diMediaBgField else ncMediaBgField)?.get(holder) as? View ?: return null
        val parent = original.parent as? ViewGroup ?: return null
        val index = parent.indexOfChild(original)
        if (index < 0) return null
        val overlay = object : ImageView(original.context) {
            private fun syncAmbientVisibility() {
                val d = drawable as? AmbientLightDrawable ?: return
                val active = isAttachedToWindow && isShown && windowVisibility == View.VISIBLE
                if (active) d.invalidateSelf() else d.cancelScheduledFrame()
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
            id = if (island && original.id != View.NO_ID) original.id else View.generateViewId()
            clipToOutline = true
            outlineProvider = GlasmioAmbientOutline(original, island)
            setImageDrawable(
                AmbientLightDrawable().apply {
                    start(skipIntro)
                    if (skipIntro) pause()
                },
            )
        }
        val bg = Background(holder, parent, original, index, island, overlay)
        try {
            if (island) parent.removeView(original)
            parent.addView(overlay, if (island) index else index + 1, ViewGroup.LayoutParams(0, 0))
            val cs = csCtor?.newInstance() ?: throw IllegalStateException("ConstraintSet missing")
            csClone?.invoke(cs, parent)
            for (edge in intArrayOf(3, 4, 6, 7)) { // TOP, BOTTOM, START, END
                csConnect?.invoke(cs, overlay.id, edge, 0, edge)
            }
            csApplyTo?.invoke(cs, parent)
            return bg
        } catch (error: Throwable) {
            bg.restore()
            throw error
        }
    }

    private fun updateMedia(player: Player, context: Context?, media: Any, artworkUpdated: Boolean) {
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
        val token = player.nextRequest()
        val useOptimized = colorOpt
        player.packageName = pkg
        player.artwork = artwork
        worker.execute {
            val color = if (useOptimized) {
                getCachedArtworkAmbientColor(context, artwork)
                    ?: runCatching {
                        extractArtworkAmbientColor(context.packageManager.getApplicationIcon(pkg))
                    }.getOrNull()
                    ?: Color.TRANSPARENT
            } else {
                val drawable = artwork?.let { runCatching { it.loadDrawable(context) }.getOrNull() }
                    ?: runCatching { metAcquireAppIcon?.invoke(null, context, media) as? Drawable }.getOrNull()
                drawable?.let(::getMainColorHCT)
                    ?: drawable?.let(::extractArtworkAmbientColor)
                    ?: Color.TRANSPARENT
            }
            main.post {
                if (!player.accepts(token) || player !in players) return@post
                listOfNotNull(player.main, player.dummy).forEach { bg ->
                    bg.drawable?.setGradientColor(color, bg.overlay.get()?.isShown != true)
                }
                player.updatePlayback()
            }
        }
    }

    private fun getMainColorHCT(drawable: Drawable): Int? = runCatching {
        val bmp = metDrawable2Bitmap?.invoke(null, drawable, 64, 64) as? Bitmap ?: return@runCatching null
        metGetMainColorHCT?.invoke(null, bmp) as? Int
    }.getOrNull()

    private fun getCachedArtworkAmbientColor(context: Context, icon: Icon?): Int? {
        icon ?: return null
        synchronized(artworkColorCache) {
            artworkColorCache[icon]?.let { return it }
        }
        val drawable = runCatching { icon.loadDrawable(context) }.getOrNull() ?: return null
        val color = extractArtworkAmbientColor(drawable) ?: return null
        synchronized(artworkColorCache) {
            artworkColorCache[icon] = color
        }
        return color
    }

    /** Zero-alloc 48x48 HSV 12-hue-bucket dominant color extraction (single JNI getPixels call). */
    private fun extractArtworkAmbientColor(drawable: Drawable): Int? = synchronized(extractLock) {
        savedBounds.set(drawable.bounds)
        try {
            drawable.bounds = sampleBounds
            sampleCanvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            drawable.draw(sampleCanvas)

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
        } finally {
            drawable.bounds = savedBounds
        }
    }
}
