package io.github.offlineglass.hook.adapters.systemui

import android.os.Handler
import android.os.Looper
import android.view.View
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.util.WeakHashMap

/** Independent window ownership and native blur radius forwarding. */
internal object SystemUiWindowBlur {
    private val anchors = java.util.Collections.synchronizedMap(WeakHashMap<View, SystemUiScope.Mode>())
    private val main = Handler(Looper.getMainLooper())
    fun anchor(view: View, mode: SystemUiScope.Mode) {
        if (anchors.put(view, mode) != mode) {
            if (Looper.myLooper() == Looper.getMainLooper()) SystemUiScope.invalidateOwnership()
            else main.post { SystemUiScope.invalidateOwnership() }
        }
    }
    fun scope(view: View): SystemUiScope.Mode? {
        var node: View? = view
        repeat(32) {
            val current = node ?: return null
            anchors[current]?.let { return it }
            node = current.parent as? View
        }
        return null
    }
    fun usesPopupCapture(view: View) = scope(view) == SystemUiScope.Mode.POPUP

    // One pair of framework hooks for both window types. Fast-path rejects non-window Views
    // before touching ThreadLocal (Looper.myLooper()).
    fun installRadii() {
        for (name in listOf("setMiBackgroundBlurRadius", "setMiGlassBlurRadius")) {
            val count = if (name == "setMiGlassBlurRadius") 2 else 1
            val method = View::class.java.getMethod(name, *Array(count) { Int::class.javaPrimitiveType!! })
            XposedBridge.hookMethod(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    val view = p.thisObject as View
                    val params = view.layoutParams as? android.view.WindowManager.LayoutParams ?: return
                    if (Looper.myLooper() !== Looper.getMainLooper()) return
                    when (params.title?.toString()) {
                        "NotificationModalWindowManager" -> SystemUiBlur.modalRadius(view, method, p.args)
                        "VolumePanelDialogController" -> SystemUiVolumePopup.windowRadius(view, method, p.args)
                    }
                }
            })
        }
    }
}
