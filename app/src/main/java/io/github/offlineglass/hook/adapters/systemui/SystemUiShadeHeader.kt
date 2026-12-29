package io.github.offlineglass.hook.adapters.systemui

import android.os.Handler
import android.os.Looper
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.WeakHashMap

/**
 * Controls HyperOS 4 ShadeHeaderClipController native header gradient blur.
 * The hot-path `drawChild` RuntimeShader clip hook was removed because MyHyperOS
 * never runs in liquid-shade mode (`usesShadeLiquidGlass == false`).
 */
internal object SystemUiShadeHeader {
    private val main = Handler(Looper.getMainLooper())
    private val controllers = WeakHashMap<Any, Boolean>()
    private var invalidateMethod: Method? = null
    private var updateResourcesMethod: Method? = null
    private var gradientSupportedField: Field? = null
    val draws get() = "0/0"

    fun install(loader: ClassLoader) = runCatching {
        val owner = Class.forName("com.miui.systemui.shade.header.ShadeHeaderClipController", false, loader)
        val gradient = SystemUiMemberContract.unique(owner, "getUseGradientBlur", Boolean::class.javaPrimitiveType)
        invalidateMethod = runCatching {
            owner.getDeclaredMethod("invalidateContainers", Boolean::class.javaPrimitiveType).apply { isAccessible = true }
        }.getOrNull()
        updateResourcesMethod = runCatching {
            owner.getDeclaredMethod("updateResources").apply { isAccessible = true }
        }.getOrNull()
        gradientSupportedField = runCatching {
            val compat = Class.forName("com.miui.systemui.util.MiBlurCompat", false, loader)
            compat.getDeclaredField("gradientBlurSupported").apply { isAccessible = true }
        }.getOrNull()

        XposedBridge.hookMethod(gradient, object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) {
                if (p.hasThrowable()) return
                p.thisObject?.let { controllers[it] = true }
                val config = SystemUiGlass.config ?: return
                if (config.enabled && config.systemUiHeaderGradientBlur) {
                    p.result = true
                }
            }
        })

        runCatching {
            val start = SystemUiMemberContract.unique(owner, "start", Void.TYPE)
            XposedBridge.hookMethod(start, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (!p.hasThrowable()) p.thisObject?.let { controllers[it] = true }
                }
            })
        }

        SystemUiGlass.diagnostic("shade header gradient blur installed")
    }.onFailure { SystemUiGlass.diagnostic("shade header gradient blur contract: ${it.message}") }

    fun refresh() {
        if (Looper.myLooper() !== Looper.getMainLooper()) {
            main.post { refresh() }
            return
        }
        val config = SystemUiGlass.config
        if (config?.enabled == true && config.systemUiHeaderGradientBlur) {
            runCatching {
                val f = gradientSupportedField ?: return@runCatching
                if (!f.getBoolean(null)) f.setBoolean(null, true)
            }
        }
        controllers.keys.toList().forEach { controller ->
            runCatching { updateResourcesMethod?.invoke(controller) }
            runCatching { invalidateMethod?.invoke(controller, true) }
        }
    }
}
