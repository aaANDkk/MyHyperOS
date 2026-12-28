package io.github.offlineglass.hook

import android.app.Activity
import android.app.Application
import android.content.Context
import io.github.offlineglass.hook.adapters.personalassistant.AssistantGlass
import io.github.offlineglass.hook.adapters.personalassistant.AssistantReload
import io.github.offlineglass.hook.adapters.systemui.FusionProcessReload
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.hook.compat.callbacks.XC_LoadPackage
import io.github.offlineglass.targets.AppCatalog
import io.github.offlineglass.targets.XiaomiSystemTargets

class HookEntry {
    fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (!XiaomiSystemTargets.isAvailable(lpparam.packageName)) return
        if (io.github.offlineglass.BuildConfig.INCLUDE_SYSTEM_UI &&
            XiaomiSystemTargets.isAvailable("com.android.systemui")) {
            val miHome = lpparam.packageName == FusionProcessReload.MI_HOME && lpparam.processName == lpparam.packageName
            val fusionService = lpparam.packageName == FusionProcessReload.MI_LINK && lpparam.processName == FusionProcessReload.MI_LINK_UI
            if (miHome || fusionService) runCatching {
                FusionProcessReload.install(lpparam.packageName, lpparam.processName)
            }.onFailure { XposedBridge.log("MyHyperOS fusion reload contract unavailable: $it") }
            if (fusionService) return
        }
        if (lpparam.packageName == "com.miui.securitycenter") {
            if (lpparam.processName == "com.miui.securitycenter:ui") runCatching {
                io.github.offlineglass.hook.adapters.securitycenter.SidebarGlass.install(lpparam.classLoader)
            }.onFailure { XposedBridge.log("MyHyperOS sidebar corner hook unavailable: $it") }
            return
        }
        if (lpparam.packageName == "com.miui.home" && lpparam.processName == "com.miui.home") {
            io.github.offlineglass.hook.adapters.mi_home.HomeLspBootstrap.install(lpparam)
            return
        }
        if (io.github.offlineglass.BuildConfig.INCLUDE_SYSTEM_UI &&
            lpparam.packageName == "com.android.systemui" && lpparam.processName == lpparam.packageName) {
            io.github.offlineglass.hook.adapters.systemui.SystemUiBootstrap.install(lpparam.classLoader)
            return
        }
        val spec = AppCatalog.forPackage(lpparam.packageName) ?: return
        if (!spec.hooksAllProcesses && lpparam.processName != lpparam.packageName &&
            spec.uiProcessSuffixes.none { lpparam.processName == "${lpparam.packageName}:$it" }
        ) return

        val gate = StartupConfigGate()
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var foreground: java.lang.ref.WeakReference<Activity>? = null
        var retryScheduled = false
        val assistantOverlay = spec.packageName == AssistantGlass.PACKAGE
        var overlayRetries = 0
        var startupReceiver: android.content.BroadcastReceiver? = null
        var startupReceiverContext: Context? = null

        fun applyVerified(context: Context): Boolean {
            val config = HookConfigReader.startupSnapshot(spec.packageName) ?: return gate.isResolved
            if (gate.isResolved) return true
            if (!gate.resolve(config.enabled)) return true
            startupReceiver?.let { receiver -> runCatching { startupReceiverContext?.unregisterReceiver(receiver) } }
            startupReceiver = null
            startupReceiverContext = null
            runCatching {
                if (config.enabled || spec.processHooksAlwaysEnabled) {
                    spec.processHookInstaller?.invoke(context, lpparam.classLoader)
                }
            }.onFailure { error ->
                android.util.Log.e("MyHyperOSStartup", "Initialization failed pkg=${spec.packageName}", error)
                XposedBridge.log("[MyHyperOS] initialization failed ${spec.packageName}: $error")
            }
            return true
        }

        lateinit var resolveStartup: (Context) -> Unit
        resolveStartup = resolve@{ context ->
            if (gate.isResolved) return@resolve
            HookConfigReader.readStartupConfig(context, spec.packageName)
            if (applyVerified(context)) return@resolve
            HookConfigReader.requestConfigSync(context, spec.packageName) { applyVerified(context) }
            if (!retryScheduled && (foreground?.get() != null || (assistantOverlay && overlayRetries < 3))) {
                retryScheduled = true
                val app = context.applicationContext ?: context
                handler.postDelayed({
                    retryScheduled = false
                    if (!gate.isResolved) {
                        val resumed = foreground?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
                        if (resumed != null) resolveStartup(resumed)
                        else if (assistantOverlay && overlayRetries < 3) {
                            overlayRetries++
                            resolveStartup(app)
                        }
                    }
                }, 5_000L)
            }
        }

        XposedBridge.hookAllMethods(Activity::class.java, "onPostResume", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val activity = param.thisObject as? Activity ?: return
                if (!spec.covers(activity.packageName)) return
                foreground = java.lang.ref.WeakReference(activity)
                AppMasterSwitchReceiver.ensureRegistered(activity, spec.packageName)
                if (!gate.isResolved) resolveStartup(activity)
            }
        })
        XposedBridge.hookAllMethods(Activity::class.java, "onStop", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (foreground?.get() === param.thisObject) foreground = null
            }
        })

        var attached = false
        XposedBridge.hookAllMethods(Application::class.java, "attach", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (attached) return
                val context = param.args.firstOrNull() as? Context ?: return
                attached = true
                ModernHookDiagnostics.report(context)
                if (spec.packageName == AssistantGlass.PACKAGE) {
                    AppMasterSwitchReceiver.ensureRegistered(context, spec.packageName)
                    AssistantReload.register(context)
                }
                val receiver = object : android.content.BroadcastReceiver() {
                    override fun onReceive(ctx: Context?, intent: android.content.Intent?) {
                        val extras = intent?.extras ?: return
                        val contract = io.github.offlineglass.config.ConfigContract
                        val sourcePackage = extras.getString(contract.KEY_PACKAGE)
                        if (sourcePackage != spec.packageName && sourcePackage != context.packageName) return
                        if (!extras.containsKey(contract.KEY_REVISION)) return
                        HookConfigReader.acceptPushedConfig(spec.packageName,
                            io.github.offlineglass.config.GlassConfig.fromBundle(extras),
                            revision = extras.getLong(contract.KEY_REVISION, -1L))
                        applyVerified(context)
                    }
                }
                runCatching {
                    context.registerReceiver(receiver,
                        android.content.IntentFilter(io.github.offlineglass.config.ConfigContract.ACTION_CONFIG_RESPONSE),
                        io.github.offlineglass.config.ConfigContract.CONFIG_SYNC_PERMISSION,
                        handler, Context.RECEIVER_EXPORTED)
                    startupReceiver = receiver
                    startupReceiverContext = context
                }.onFailure { android.util.Log.w("MyHyperOSStartup", "Startup listener unavailable", it) }
                resolveStartup(context)
            }
        })
    }
}
