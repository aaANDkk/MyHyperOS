package io.github.offlineglass.hook.adapters.douyin

import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewStub
import android.widget.SeekBar
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.util.WeakHashMap

/** Only the inflated seek mask background, independent of labels and touch handling. */
internal object DouyinSeekMaskHooks {
    private var installed = false
    private val masks = WeakHashMap<View, Boolean>()
    private var reported = false

    internal fun matchesSeek(view: View, background: Drawable?): Boolean {
        if (masks.containsKey(view)) return true
        if (!DouyinBottomMaskShape.matches(view, background, live = false)) return false
        val parent = view.parent as? ViewGroup ?: return false
        if (parent.childCount > 16) return false
        // 40.8 xz1.xml -> xz2.xml: the 280dp gradient is a lazily inflated
        // direct child of DProSeekBar, not necessarily attached after its siblings.
        if (parent.javaClass.name == "com.ss.android.ugc.aweme.o.seekbar.DProSeekBar") {
            masks[view] = true
            return true
        }
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (child is SeekBar && child.javaClass.name.startsWith("com.ss.android.ugc.aweme.o.seekbar.")) {
                masks[view] = true
                if (!reported) {
                    reported = true
                    XposedBridge.log("LiquidTab Douyin seek bottom gradient matched by structure")
                }
                return true
            }
        }
        return false
    }

    /** View-level hooks are consolidated in DouyinLiveMaskHooks to halve global View hook overhead. */
    fun installViewStubOnly() {
        if (installed) return
        installed = true
        XposedBridge.hookAllMethods(ViewStub::class.java, "inflate", object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) {
                val view = p.result as? View ?: return
                if (view.javaClass != View::class.java) return
                val bg = view.background as? GradientDrawable ?: return
                if (matchesSeek(view, bg)) view.background = null
            }
        })
    }

    fun install() {
        DouyinLiveMaskHooks.install()
        installViewStubOnly()
    }
}
