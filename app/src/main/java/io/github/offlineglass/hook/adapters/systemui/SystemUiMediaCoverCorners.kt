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
 * Applies Glasmio G2 continuous-curvature corners to the Notification Center media player
 * album cover (`album_art` / `album_art_image`) without altering any layout constraints or buttons.
 */
internal object SystemUiMediaCoverCorners {
    private val main = Handler(Looper.getMainLooper())
    private val bindings = WeakHashMap<View, Binding>()

    private class Binding(view: View) {
        var nativeOutline: ViewOutlineProvider? = view.outlineProvider
        var nativeClip: Boolean = view.clipToOutline
        var active = false
        var glasmio = true
        val probe = Outline()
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
            for (name in listOf("media_player_cover_radius", "notification_media_album_art_corner_radius", "media_album_art_radius")) {
                val id = res.getIdentifier(name, "dimen", pkg)
                if (id != 0) {
                    val value = runCatching { res.getDimension(id) }.getOrDefault(0f)
                    if (value.isFinite() && value > 0f) return value
                }
            }
            return 12f * res.displayMetrics.density
        }
    }

    fun install(loader: ClassLoader) = runCatching {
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
        for (view in targets) {
            val binding = bindings.getOrPut(view) { Binding(view) }
            apply(view, binding)
        }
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
            binding.glasmio = config?.systemUiGlasmioCurve ?: true
            if (view.outlineProvider !== binding.provider) {
                binding.nativeOutline = view.outlineProvider
                view.outlineProvider = binding.provider
            }
            view.clipToOutline = true
            view.invalidateOutline()
        } else if (binding.active) {
            binding.active = false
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
