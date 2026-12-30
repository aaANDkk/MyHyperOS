package io.github.offlineglass.hook.settings

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Ported from AritxOnly/HyperModifier's `ManagerLaunchActivity`.
 * Sends only LSPosed's fixed official secret-code broadcast as the module's own UID.
 * Protected in AndroidManifest with `android.permission.WRITE_SECURE_SETTINGS` so
 * System Settings (UID 1000) can invoke it while ordinary apps cannot.
 */
class ManagerLaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            finish()
            return
        }
        Toast.makeText(
            this,
            "正在打开 LSPosed；如出现 Root 授权，请授权本模块。",
            Toast.LENGTH_SHORT,
        ).show()
        Thread({
            var submitted = false
            var process: Process? = null
            try {
                process = ProcessBuilder("su", "-c", OPEN_MANAGER_COMMAND)
                    .redirectErrorStream(true)
                    .redirectOutput(File("/dev/null"))
                    .start()
                val completed = process.waitFor(45, TimeUnit.SECONDS)
                submitted = completed && process.exitValue() == 0
            } catch (unavailable: Exception) {
                Log.w("MyHyperOS", "LSPosed Root launch request failed", unavailable)
            } finally {
                if (process != null && process.isAlive) process.destroyForcibly()
            }
            val ok = submitted
            Handler(Looper.getMainLooper()).post {
                if (!ok) {
                    Toast.makeText(
                        this,
                        "无法提交启动请求，请在 Root 管理器中授权本模块，并确认 su 可用。",
                        Toast.LENGTH_LONG,
                    ).show()
                }
                finish()
            }
        }, "myhyperos-open-manager").start()
    }

    companion object {
        const val CLASS_NAME = "io.github.offlineglass.hook.settings.ManagerLaunchActivity"
        private const val OPEN_MANAGER_COMMAND =
            "/system/bin/am broadcast --user 0 -a android.telephony.action.SECRET_CODE" +
                " -d android_secret_code://5776733"
    }
}
