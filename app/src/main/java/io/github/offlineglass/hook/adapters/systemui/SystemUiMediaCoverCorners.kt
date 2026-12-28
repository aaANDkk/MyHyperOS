package io.github.offlineglass.hook.adapters.systemui

import android.graphics.Outline
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.util.WeakHashMap

/**
 * Applies Glasmio G2 continuous-curvature corners to:
 * 1. Notification Center media player album cover (`album_art` / `album_art_image`)
 * 2. Expanded Super Island big music card album cover (`MiuiIslandMediaViewHolder` & `expandedView`)
 * without altering any layout constraints or buttons.
 */
internal object SystemUiMediaCoverCorners {
    private val main = Handler(Looper.getMainLooper())
    private val bindings = WeakHashMap<View, Binding>()

    private class Binding(view: View) {
        var nativeOutline: ViewOutlineProvider? = view.outlineProvider
        var nativeClip: Boolean = view.clipToOutline
        var active = false
        var attached = false
        var glasmio = true
        val probe = Outline()
        val layoutListener = View.OnLayoutChangeListener { v, l, t, r, b, ol, ot, or, ob ->
            if (active && (r - l != or - ol || b - t != ob - ot)) {
                v.invalidateOutline()
            }
        }
        val provider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                val w = v.width.toFloat()
                val h = v.height.toFloat()
                if (w <= 0f || h <= 0f) return
                val r = readRadius(v)
                if (r <= 0f) {
                    nativeOutline?.getOutline(v, outline)
                    return
                }
                outline.setPath(
                    SystemUiGlassCurve.contour(w, h, minOf(r, minOf(w, h) * 0.5f), slider = true, glasmio = glasmio)
                )
            }
        }

        private fun readRadius(v: View): Float {
            probe.setEmpty()
            runCatching { nativeOutline?.getOutline(v, probe) }
            if (!probe.isEmpty && probe.radius.isFinite() && probe.radius > 0f) return probe.radius
            val res = v.resources
            val pkg = v.context.packageName
            for (name in listOf(
                "album_art_bg_radius",
                "qs_media_album_radius",
                "media_player_cover_radius",
                "notification_media_album_art_corner_radius",
                "media_album_art_radius",
            )) {
                val id = res.getIdentifier(name, "dimen", pkg)
                if (id != 0) {
                    val value = runCatching { res.getDimension(id) }.getOrDefault(0f)
                    if (value.isFinite() && value > 0f) return value
                }
            }
            return 12f * res.displayMetrics.density
        }
    }

    fun install(loader: ClassLoader) {
        // 1. Notification Center media player album cover
        runCatching {
            val type = Class.forName(
                "com.android.systemui.statusbar.notification.mediacontrol.MiuiMediaNotificationControllerImpl",
                false, loader
            )
            val holderField = type.getField("mediaViewHolder")
            val playerField = holderField.type.getField("player")
            val albumField = runCatching { holderField.type.getField("albumView") }.getOrNull()
            val load = SystemUiMemberContract.unique(type, "loadLayout", Void.TYPE)
            XposedBridge.hookMethod(load, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.hasThrowable()) return
                    val holder = runCatching { holderField.get(p.thisObject) }.getOrNull() ?: return
                    val player = runCatching { playerField.get(holder) as? ViewGroup }.getOrNull() ?: return
                    val album = albumField?.let { runCatching { it.get(holder) as? ViewGroup }.getOrNull() }
                    main.post { bindMediaViews(player, album) }
                }
            })
            SystemUiGlass.diagnostic("notification media album cover corners installed")
        }.onFailure { SystemUiGlass.diagnostic("notification media cover corners unavailable: ${it.message}") }

        // 2. Super Island media holder (collapsed and expanded music covers)
        runCatching {
            val holderClass = Class.forName(
                "com.android.systemui.statusbar.notification.mediaisland.MiuiIslandMediaViewHolder",
                false, loader
            )
            val albumFields = holderClass.declaredFields.filter { f ->
                View::class.java.isAssignableFrom(f.type) &&
                    (f.name.contains("album", ignoreCase = true) || f.name.contains("cover", ignoreCase = true))
            }.onEach { it.isAccessible = true }
            val rootFields = holderClass.declaredFields.filter { f ->
                f.name.equals("player", ignoreCase = true) ||
                    (ViewGroup::class.java.isAssignableFrom(f.type) &&
                        (f.name.contains("root", ignoreCase = true) || f.name.contains("container", ignoreCase = true)))
            }.onEach { it.isAccessible = true }

            fun bindHolder(holder: Any) {
                albumFields.forEach { f ->
                    (runCatching { f.get(holder) as? View }.getOrNull())?.let(::bindTargetView)
                }
                rootFields.forEach { f ->
                    (runCatching { f.get(holder) as? ViewGroup }.getOrNull())?.let(::bindIslandRoot)
                }
            }

            XposedBridge.hookAllConstructors(holderClass, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.hasThrowable()) return
                    val holder = p.thisObject ?: return
                    main.post { bindHolder(holder) }
                }
            })
            // This holder has no declared constructor in current HyperOS; the factory
            // allocates it and calls Object.<init> directly. Hook the factory as well.
            val companion = Class.forName(
                "com.android.systemui.statusbar.notification.mediaisland.MiuiIslandMediaViewHolder\$Companion",
                false,
                loader,
            )
            val create = companion.declaredMethods.firstOrNull {
                it.name == "create" && holderClass.isAssignableFrom(it.returnType)
            }
            if (create != null) {
                XposedBridge.hookMethod(create, object : XC_MethodHook() {
                    override fun afterHookedMethod(p: MethodHookParam) {
                        if (p.hasThrowable()) return
                        val holder = p.result ?: return
                        main.post { bindHolder(holder) }
                    }
                })
            }
            SystemUiGlass.diagnostic("super island media album cover corners installed (factory=${create != null})")
        }.onFailure { SystemUiGlass.diagnostic("super island media holder unavailable: ${it.message}") }
    }

    /**
     * Plugin-side covers: the dynamic-island album image and the MiPlay detail
     * header opened by tapping the Control Center media player.
     */
    fun installPlugin(loader: ClassLoader, handles: MutableList<XC_MethodHook.Unhook>) {
        runCatching {
            val holder = Class.forName(
                "miui.systemui.dynamicisland.module.IslandIconViewHolder",
                false,
                loader,
            )
            val setFix = holder.declaredMethods.firstOrNull {
                it.name == "setFixIcon" && it.parameterCount == 1
            } ?: return@runCatching
            val fixIcon = holder.getDeclaredField("fixIcon").apply { isAccessible = true }
            handles += XposedBridge.hookMethod(setFix, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.hasThrowable()) return
                    val view = runCatching { fixIcon.get(p.thisObject) as? View }.getOrNull() ?: return
                    main.post { bindTargetView(view) }
                }
            })
            SystemUiGlass.diagnostic("island music/icon corners installed")
        }.onFailure { SystemUiGlass.diagnostic("island icon corners unavailable: ${it.message}") }

        runCatching {
            val header = Class.forName("com.android.systemui.QSControlMiPlayDetailHeader", false, loader)
            val cover = header.getDeclaredField("cover").apply { isAccessible = true }
            val coverParent = header.getDeclaredField("coverParent").apply { isAccessible = true }
            val initUI = SystemUiMemberContract.unique(header, "initUI", Void.TYPE)
            handles += XposedBridge.hookMethod(initUI, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.hasThrowable()) return
                    val views = listOf(
                        runCatching { cover.get(p.thisObject) as? View }.getOrNull(),
                        runCatching { coverParent.get(p.thisObject) as? View }.getOrNull(),
                    )
                    val bind = { views.forEach { it?.let(::bindTargetView) } }
                    if (Looper.myLooper() == Looper.getMainLooper()) bind() else main.post { bind() }
                }
            })
            SystemUiGlass.diagnostic("MiPlay detail header cover corners installed")
        }.onFailure { SystemUiGlass.diagnostic("MiPlay detail header cover corners unavailable: ${it.message}") }
    }

    /** Called when Super Island expanded big card updates its background/layout. */
    fun bindIslandRoot(root: ViewGroup) {
        val pkg = root.context.packageName
        val res = root.resources
        for (idName in listOf("album_art", "album_art_image", "miui_media_album_icon", "album_view")) {
            val id = res.getIdentifier(idName, "id", pkg)
            if (id != 0) {
                root.findViewById<View>(id)?.let(::bindTargetView)
            }
        }
        // Also inspect any child ImageView whose resource name mentions album/cover
        val stack = ArrayDeque<View>()
        stack += root
        var visited = 0
        while (stack.isNotEmpty() && visited++ < 96) {
            val v = stack.removeLast()
            if (v.id != View.NO_ID) {
                val entry = runCatching { res.getResourceEntryName(v.id) }.getOrNull()
                if (entry != null && (entry.contains("album", ignoreCase = true) || entry.contains("cover", ignoreCase = true))) {
                    bindTargetView(v)
                }
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) stack += v.getChildAt(i)
            }
        }
    }

    private fun bindMediaViews(player: ViewGroup, album: ViewGroup?) {
        val pkg = player.context.packageName
        val res = player.resources
        val targets = mutableListOf<View>()
        res.getIdentifier("album_art", "id", pkg).takeIf { it != 0 }?.let { id ->
            player.findViewById<View>(id)?.let { targets += it }
        }
        val imageId = res.getIdentifier("album_art_image", "id", pkg)
        if (imageId != 0) {
            album?.findViewById<View>(imageId)?.let { targets += it }
            player.findViewById<View>(imageId)?.let { if (it !in targets) targets += it }
        }
        targets.forEach(::bindTargetView)
    }

    private fun bindTargetView(view: View) {
        val binding = bindings.getOrPut(view) { Binding(view) }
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
            if (!binding.attached) {
                view.addOnLayoutChangeListener(binding.layoutListener)
                binding.attached = true
            }
            binding.glasmio = config?.systemUiGlasmioCurve ?: true
            if (view.outlineProvider !== binding.provider) {
                binding.nativeOutline = view.outlineProvider
                view.outlineProvider = binding.provider
            }
            view.clipToOutline = true
            view.invalidateOutline()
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
        }
    }

    fun refresh() {
        if (Looper.myLooper() !== Looper.getMainLooper()) {
            main.post { refresh() }
            return
        }
        bindings.forEach { (view, binding) -> apply(view, binding) }
    }
}
