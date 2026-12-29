package io.github.offlineglass.hook.adapters.douyin

import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.util.WeakHashMap

/** Keep an adapter-owned controls margin intact before native remeasurement. */
internal object DouyinControlMarginGuard {
    private val owned = WeakHashMap<View, Int>()
    private val ownedHashes = java.util.concurrent.ConcurrentHashMap<Int, Int>()
    @Volatile private var hasOwned = false
    private var installed = false
    fun own(view: View, margin: Int) {
        if (!installed) {
            XposedBridge.hookAllMethods(View::class.java, "requestLayout", object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    if (!hasOwned) return
                    val view = p.thisObject as? View ?: return
                    if (!ownedHashes.containsKey(System.identityHashCode(view))) return
                    val margin = synchronized(owned) { owned[view] } ?: return
                    val params = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return
                    // No recursive requestLayout and no additional traversal.
                    if (params.bottomMargin != margin) {
                        params.bottomMargin = margin
                    }
                }
            })
            installed = true
        }
        synchronized(owned) {
            val hash = System.identityHashCode(view)
            val had = owned.containsKey(view)
            if (margin > 0) {
                owned[view] = margin
                if (!had) ownedHashes[hash] = (ownedHashes[hash] ?: 0) + 1
            } else if (had) {
                owned.remove(view)
                val next = (ownedHashes[hash] ?: 1) - 1
                if (next <= 0) ownedHashes.remove(hash) else ownedHashes[hash] = next
            }
            hasOwned = owned.isNotEmpty()
        }
    }
    fun release(view: View) {
        synchronized(owned) {
            if (owned.remove(view) != null) {
                val hash = System.identityHashCode(view)
                val next = (ownedHashes[hash] ?: 1) - 1
                if (next <= 0) ownedHashes.remove(hash) else ownedHashes[hash] = next
                hasOwned = owned.isNotEmpty()
            }
        }
    }
}
