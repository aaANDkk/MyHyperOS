package io.github.offlineglass.hook.adapters.systemui

import android.content.Context
import android.content.res.Configuration
import android.view.View
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * Unifies Focus Notification (焦点通知) and Media Notification (媒体通知) blur/glass tinting
 * with ordinary notifications in HyperOS 4 SystemUI.
 *
 * Strictly event-driven on ViewEffect.apply() — zero per-frame hooks, zero polling, zero overhead
 * when disabled or idle. Custom-background focus cards (FocusNotificationGlassCustomBgEffect)
 * are intentionally left untouched.
 */
internal object SystemUiUnifiedNotifTint {
    private const val VIEW_EFFECT_PKG = "com.android.systemui.statusbar.notification.style.vieweffect"
    private const val NOTIF_UTIL_CLASS = "com.android.systemui.statusbar.notification.utils.NotificationUtil"
    private const val MI_GLASS_COMPAT_CLASS = "com.miui.systemui.util.MiGlassCompat"

    @Volatile
    private var enabled = false
    private var installed = false

    // 0 = passthrough, 1 = media shade blur, 2 = media keyguard blur
    private val mediaBlurMode = ThreadLocal.withInitial { 0 }

    @Volatile private var cachedGlassNight = -1
    @Volatile private var cachedNormalGlassParams: FloatArray? = null

    @Volatile private var cachedShadeNight = -1
    @Volatile private var cachedShadeBlend: IntArray? = null

    @Volatile private var cachedKeyguardNight = -1
    @Volatile private var cachedKeyguardBlend: IntArray? = null

    fun configure(active: Boolean) {
        enabled = active
    }

    @Synchronized
    fun install(loader: ClassLoader) {
        if (installed) return
        installed = true

        // 1. Focus Notification -> delegate directly to ordinary NotificationRow effect.
        val focusPairs = listOf(
            "FocusNotificationGlassEffect" to "NotificationRowGlassEffect",
            "FocusNotificationGlassOnKeyguardEffect" to "NotificationRowGlassOnKeyguardEffect",
            "FocusNotificationGlassOnKeyguardLightWallPaperEffect" to "NotificationRowGlassOnKeyguardLightWallPaperEffect",
            "FocusNotificationGlassFullAodEffect" to "NotificationRowGlassFullAodEffect",
            "FocusNotificationBlurEffect" to "NotificationRowBlurEffect",
            "FocusNotificationBlurOnKeyguardEffect" to "NotificationRowBlurOnKeyguardEffect",
        )
        var focusCount = 0
        for ((focusName, normalName) in focusPairs) {
            if (hookFocusDelegate(loader, "$VIEW_EFFECT_PKG.$focusName", "$VIEW_EFFECT_PKG.$normalName")) {
                focusCount++
            }
        }

        // 2. Media Notification -> unify blend colors + shade liquid glass params with ordinary notifications.
        val mediaBlendOk = hookMediaBlend(loader)
        val mediaGlassOk = hookMediaGlass(loader)
        XposedBridge.log(
            "MyHyperOS SystemUiUnifiedNotifTint installed: focus=$focusCount/${focusPairs.size} " +
                "mediaBlend=$mediaBlendOk mediaGlass=$mediaGlassOk",
        )
    }

    private fun resolveApplyMethod(cls: Class<*>): Method? {
        // Prefer the typed non-bridge apply(Row/Media, Context) if declared so we never fire twice.
        val candidates = cls.declaredMethods.filter { m ->
            m.name == "apply" && m.parameterTypes.size == 2 &&
                Context::class.java.isAssignableFrom(m.parameterTypes[1])
        }
        return (candidates.firstOrNull { it.parameterTypes[0] != Any::class.java }
            ?: candidates.firstOrNull())?.apply { isAccessible = true }
    }

    private fun singletonInstance(cls: Class<*>): Any? =
        runCatching { cls.getField("INSTANCE").get(null) }.getOrNull()

    private fun hookFocusDelegate(loader: ClassLoader, focusClassName: String, normalClassName: String): Boolean {
        return runCatching {
            val focusCls = Class.forName(focusClassName, false, loader)
            val normalCls = Class.forName(normalClassName, false, loader)
            val focusApply = resolveApplyMethod(focusCls) ?: return false
            val normalApply = resolveApplyMethod(normalCls) ?: return false
            val normalInstance = singletonInstance(normalCls) ?: return false

            XposedBridge.hookMethod(focusApply, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!enabled) return
                    val row = param.args.getOrNull(0) ?: return
                    val ctx = param.args.getOrNull(1) as? Context ?: return
                    runCatching {
                        normalApply.invoke(normalInstance, row, ctx)
                        param.result = null
                    }
                }
            })
            true
        }.getOrDefault(false)
    }

    private fun hookMediaBlend(loader: ClassLoader): Boolean {
        return runCatching {
            val notifUtilCls = Class.forName(NOTIF_UTIL_CLASS, false, loader)
            val applyBlend = notifUtilCls.declaredMethods.firstOrNull { m ->
                m.name == "applyElementViewBlend" &&
                    m.parameterTypes.size == 5 &&
                    m.parameterTypes[0] == Context::class.java &&
                    m.parameterTypes[1] == View::class.java &&
                    m.parameterTypes[2] == Boolean::class.javaPrimitiveType &&
                    m.parameterTypes[3] == IntArray::class.java &&
                    m.parameterTypes[4] == Boolean::class.javaPrimitiveType
            }?.apply { isAccessible = true } ?: return false

            var scopedHooks = 0
            for ((clsName, mode) in listOf(
                "$VIEW_EFFECT_PKG.MediaViewBlurEffect" to 1,
                "$VIEW_EFFECT_PKG.MediaViewBlurOnKeyguardEffect" to 2,
            )) {
                val cls = runCatching { Class.forName(clsName, false, loader) }.getOrNull() ?: continue
                val apply = resolveApplyMethod(cls) ?: continue
                XposedBridge.hookMethod(apply, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (enabled) mediaBlurMode.set(mode)
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        if ((mediaBlurMode.get() ?: 0) != 0) mediaBlurMode.set(0)
                    }
                })
                scopedHooks++
            }
            if (scopedHooks == 0) return false

            XposedBridge.hookMethod(applyBlend, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val mode = mediaBlurMode.get() ?: 0
                    if (mode == 0 || !enabled) return
                    val ctx = param.args[0] as? Context ?: return
                    val unified = normalBlendArray(ctx, keyguard = mode == 2) ?: return
                    param.args[3] = unified
                }
            })
            true
        }.getOrDefault(false)
    }

    private fun hookMediaGlass(loader: ClassLoader): Boolean {
        return runCatching {
            val mediaGlassCls = Class.forName("$VIEW_EFFECT_PKG.MediaViewGlassEffect", false, loader)
            val apply = resolveApplyMethod(mediaGlassCls) ?: return false
            val glassCompatCls = Class.forName(MI_GLASS_COMPAT_CLASS, false, loader)
            val setMiGlass = glassCompatCls.declaredMethods.firstOrNull { m ->
                m.name == "setMiGlassCompat" &&
                    m.parameterTypes.size == 2 &&
                    m.parameterTypes[0] == View::class.java &&
                    m.parameterTypes[1] == FloatArray::class.java
            }?.apply { isAccessible = true } ?: return false
            val glassCompatInstance = singletonInstance(glassCompatCls)

            var cachedGetHolder: Method? = null
            var cachedMediaBgField: Field? = null

            XposedBridge.hookMethod(apply, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!enabled || param.hasThrowable()) return
                    val header = param.args.getOrNull(0) ?: return
                    val ctx = param.args.getOrNull(1) as? Context ?: return
                    val params = normalGlassParams(ctx) ?: return
                    runCatching {
                        val getHolder = cachedGetHolder ?: header.javaClass.getMethod("getMediaViewHolder")
                            .also { it.isAccessible = true; cachedGetHolder = it }
                        val holder = getHolder.invoke(header) ?: return
                        val bgField = cachedMediaBgField ?: holder.javaClass.getDeclaredField("mediaBg")
                            .also { it.isAccessible = true; cachedMediaBgField = it }
                        val bgView = bgField.get(holder) as? View ?: return
                        setMiGlass.invoke(glassCompatInstance, bgView, params)
                    }
                }
            })
            true
        }.getOrDefault(false)
    }

    private fun nightMask(ctx: Context): Int =
        ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK

    private fun normalGlassParams(ctx: Context): FloatArray? {
        val night = nightMask(ctx)
        cachedNormalGlassParams?.let { if (cachedGlassNight == night) return it }
        val res = ctx.resources
        val id = res.getIdentifier("notification_glass_params_normal", "array", ctx.packageName)
        if (id == 0) return null
        val parsed = runCatching {
            res.getStringArray(id).mapNotNull { it?.toFloatOrNull() }.toFloatArray()
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        cachedNormalGlassParams = parsed
        cachedGlassNight = night
        return parsed
    }

    private fun normalBlendArray(ctx: Context, keyguard: Boolean): IntArray? {
        val night = nightMask(ctx)
        if (keyguard) {
            cachedKeyguardBlend?.let { if (cachedKeyguardNight == night) return it }
        } else {
            cachedShadeBlend?.let { if (cachedShadeNight == night) return it }
        }
        val res = ctx.resources
        val pkg = ctx.packageName
        val scope = if (keyguard) "keyguard" else "shade"
        val c1Id = res.getIdentifier("notification_element_blend_${scope}_color_1", "color", pkg)
        val m1Id = res.getIdentifier("notification_element_blend_${scope}_mode_1", "integer", pkg)
        val c2Id = res.getIdentifier("notification_element_blend_${scope}_color_2", "color", pkg)
        val m2Id = res.getIdentifier("notification_element_blend_${scope}_mode_2", "integer", pkg)
        if (c1Id == 0 || m1Id == 0 || c2Id == 0 || m2Id == 0) return null
        val arr = runCatching {
            intArrayOf(
                res.getColor(c1Id, ctx.theme),
                res.getInteger(m1Id),
                res.getColor(c2Id, ctx.theme),
                res.getInteger(m2Id),
            )
        }.getOrNull() ?: return null
        if (keyguard) {
            cachedKeyguardBlend = arr
            cachedKeyguardNight = night
        } else {
            cachedShadeBlend = arr
            cachedShadeNight = night
        }
        return arr
    }
}
