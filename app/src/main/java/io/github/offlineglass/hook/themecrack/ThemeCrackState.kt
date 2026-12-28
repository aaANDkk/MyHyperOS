package io.github.offlineglass.hook.themecrack

import android.content.SharedPreferences
import io.github.libxposed.api.XposedModule
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Per-process view of the theme-crack master switch.
 *
 * The switch lives in the manager process; target processes receive it through
 * libxposed's remote preferences. Hooks are installed independently of the
 * per-app glass switches and consult this flag at call time, so toggling the
 * feature does not change any app's corner/glass configuration.
 */
internal object ThemeCrackState {
    @Volatile private var enabled = ThemeCrackConfig.DEFAULT_ENABLED
    private val enabledListeners = CopyOnWriteArrayList<() -> Unit>()
    private val changeListener = SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
        if (key == null || key == ThemeCrackConfig.KEY_ENABLED) refresh(p, notify = true)
    }
    private var prefs: SharedPreferences? = null
    private var bound = false

    @Synchronized
    fun bind(module: XposedModule) {
        if (bound) return
        val p = runCatching { module.getRemotePreferences(ThemeCrackConfig.PREFS_NAME) }.getOrNull() ?: return
        bound = true
        prefs = p
        refresh(p, notify = false)
        runCatching { p.registerOnSharedPreferenceChangeListener(changeListener) }
    }

    fun isEnabled(): Boolean = enabled

    /** Invoked immediately if the feature is already enabled, then on every false -> true change. */
    fun onEnabled(listener: () -> Unit) {
        enabledListeners.add(listener)
        if (enabled) runCatching { listener() }
    }

    private fun refresh(p: SharedPreferences, notify: Boolean) {
        val next = runCatching { p.getBoolean(ThemeCrackConfig.KEY_ENABLED, ThemeCrackConfig.DEFAULT_ENABLED) }
            .getOrDefault(ThemeCrackConfig.DEFAULT_ENABLED)
        val was = enabled
        enabled = next
        if (notify && !was && next) {
            enabledListeners.forEach { listener -> runCatching { listener() } }
        }
    }
}
