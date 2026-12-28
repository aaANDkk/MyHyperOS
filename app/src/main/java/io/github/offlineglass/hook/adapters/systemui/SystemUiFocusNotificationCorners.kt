package io.github.offlineglass.hook.adapters.systemui

import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.service.notification.StatusBarNotification
import android.view.View
import android.view.ViewOutlineProvider
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge

/**
 * Only the flashlight focus notification is adjusted. The plugin's background
 * module draws a shape drawable with fixed system corners; square that drawable
 * and clip it with the module's continuous curve. No polling and no view-tree
 * traversal: work runs once when that notification's module is bound.
 */
internal object SystemUiFocusNotificationCorners {
    private const val FLASHLIGHT = "miui_flashlight"
    private const val PLUGIN = "miui.systemui.plugin"
    private val main = Handler(Looper.getMainLooper())

    fun install(loader: ClassLoader, handles: MutableList<XC_MethodHook.Unhook>) {
        for (className in listOf(
            "miui.systemui.notification.focus.moduleV3.ModuleBackgroundViewHolder",
            "miui.systemui.notification.focus.moduleV3.ModuleTinyBackgroundViewHolder",
        )) {
            runCatching {
                val holder = Class.forName(className, false, loader)
                val bind = holder.declaredMethods.firstOrNull {
                    it.name == "bind" &&
                        it.parameterCount == 2 &&
                        it.parameterTypes[1] == StatusBarNotification::class.java
                } ?: return@runCatching
                val getView = holder.getMethod("getView")
                handles += XposedBridge.hookMethod(bind, object : XC_MethodHook() {
                    override fun afterHookedMethod(p: MethodHookParam) {
                        if (p.hasThrowable()) return
                        val sbn = p.args[1] as? StatusBarNotification ?: return
                        if (!isFlashlight(sbn)) return
                        val view = runCatching { getView.invoke(p.thisObject) as? View }.getOrNull() ?: return
                        if (Looper.myLooper() == Looper.getMainLooper()) applyWithCard(view) else main.post { applyWithCard(view) }
                    }
                })
            }.onFailure {
                SystemUiGlass.diagnostic("$className focus background unavailable: ${it.message}")
            }
        }
    }

    private fun isFlashlight(sbn: StatusBarNotification): Boolean {
        val param = sbn.notification?.extras?.getString("miui.focus.param") ?: return false
        return param.contains(FLASHLIGHT)
    }

    private fun applyWithCard(view: View) {
        apply(view)
        var parent = view.parent
        var depth = 0
        while (depth++ < 8) {
            val node = parent as? View ?: break
            val name = runCatching { node.resources.getResourceEntryName(node.id) }.getOrNull()
            if (name == "focus_container") {
                apply(node)
                return
            }
            parent = node.parent
        }
    }

    private fun apply(view: View) {
        val config = SystemUiGlass.config ?: return
        if (!config.enabled || !config.systemUiShadeContinuousCorners) return
        val background = view.background ?: return
        val probe = Outline()
        runCatching { background.getOutline(probe) }
        val fallbackId = view.resources.getIdentifier("notification_item_bg_radius", "dimen", PLUGIN)
        val fallback = if (fallbackId == 0) 0f else runCatching { view.resources.getDimension(fallbackId) }.getOrDefault(0f)
        val radius = (if (!probe.isEmpty && probe.radius > 0f) probe.radius else fallback).takeIf { it > 0f } ?: return
        // The shape drawable's own standard corners would otherwise cut inside
        // the Glasmio contour. Keep its color and remove only its corner radius.
        val mutated = background.mutate()
        if (mutated !is GradientDrawable) return
        mutated.setCornerRadius(0f)
        val glasmio = config.systemUiGlasmioCurve
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                val width = v.width.toFloat()
                val height = v.height.toFloat()
                if (width <= 0f || height <= 0f) return
                outline.setPath(
                    SystemUiGlassCurve.contour(
                        width,
                        height,
                        minOf(radius, minOf(width, height) * 0.5f),
                        glasmio = glasmio,
                    ),
                )
            }
        }
        view.clipToOutline = true
        view.invalidateOutline()
        view.invalidate()
    }
}
