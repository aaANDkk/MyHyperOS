package io.github.offlineglass.hook

import android.app.Activity
import android.app.Application
import android.content.Context
import android.view.MotionEvent
import android.view.ViewGroup
import io.github.offlineglass.hook.adapters.TargetAdapterRegistry
import io.github.offlineglass.hook.adapters.systemui.FusionProcessReload
import io.github.offlineglass.hook.adapters.systemui.SystemUiFusionDetailMaterial
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.hook.compat.callbacks.XC_LoadPackage
import io.github.offlineglass.targets.AppCatalog
import io.github.offlineglass.targets.TargetSpec
import io.github.offlineglass.targets.XiaomiSystemTargets

class HookEntry {
    fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (!XiaomiSystemTargets.isAvailable(lpparam.packageName)) return
        if (io.github.offlineglass.BuildConfig.INCLUDE_SYSTEM_UI &&
            XiaomiSystemTargets.isAvailable("com.android.systemui")) {
            val miHome = lpparam.packageName == FusionProcessReload.MI_HOME && lpparam.processName == lpparam.packageName
            val fusionService = lpparam.packageName == FusionProcessReload.MI_LINK && lpparam.processName == FusionProcessReload.MI_LINK_UI
            if (miHome || fusionService) {
                runCatching { FusionProcessReload.install(lpparam.packageName, lpparam.processName) }
                    .onFailure { XposedBridge.log("MyHyperOS fusion reload contract unavailable: $it") }
                runCatching { SystemUiFusionDetailMaterial(lpparam.classLoader, miHome = miHome).install() }
                    .onFailure { XposedBridge.log("MyHyperOS fusion detail corner hook unavailable: $it") }
            }
            if (fusionService) return
        }
        if (lpparam.packageName == "com.miui.securitycenter") {
            if (lpparam.processName == "com.miui.securitycenter:ui") runCatching {
                io.github.offlineglass.hook.adapters.securitycenter.SidebarGlass.install(lpparam.classLoader)
            }.onFailure { XposedBridge.log("MyHyperOS sidebar corner hook unavailable: $it") }
            return
        }
        if (io.github.offlineglass.BuildConfig.INCLUDE_SYSTEM_UI &&
            lpparam.packageName == "com.android.systemui" && lpparam.processName == lpparam.packageName) {
            io.github.offlineglass.hook.adapters.systemui.SystemUiBootstrap.install(lpparam.classLoader)
            return
        }

        // LiquidTab bottom-bar adapters (YouTube, Xianyu, Meituan, Meituan Takeout)
        val spec = AppCatalog.forPackage(lpparam.packageName) ?: return
        if (!spec.hooksAllProcesses && lpparam.processName != lpparam.packageName &&
            spec.uiProcessSuffixes.none { lpparam.processName == "${lpparam.packageName}:$it" }
        ) return

        val gate = StartupConfigGate()
        val syncNativeLocale = lpparam.processName == spec.packageName && spec.installUiHooks
        val supportsEnglish = TargetAdapterRegistry.forSpec(spec)?.supportsNativeEnglishLocale == true
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var foreground: java.lang.ref.WeakReference<Activity>? = null
        var retryScheduled = false
        var startupReceiver: android.content.BroadcastReceiver? = null
        var startupReceiverContext: Context? = null

        fun applyVerified(context: Context): Boolean {
            val config = HookConfigReader.startupSnapshot(spec.packageName) ?: return gate.isResolved
            if (syncNativeLocale) {
                runCatching {
                    TargetAppLanguageSync.apply(context, spec.packageName, config, supportsEnglish)
                }
            }
            if (gate.isResolved) return true
            if (!gate.resolve(config.enabled)) return true
            if (!syncNativeLocale) {
                startupReceiver?.let { r -> runCatching { startupReceiverContext?.unregisterReceiver(r) } }
                startupReceiver = null
                startupReceiverContext = null
            }
            runCatching {
                if (!config.enabled) {
                    if (spec.processHooksAlwaysEnabled) spec.processHookInstaller?.invoke(context, lpparam.classLoader)
                } else {
                    val resumed = foreground?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
                    TargetAdapterRegistry.forSpec(spec)?.onConfigurationReady(resumed ?: context, lpparam)
                    installEnabledHooks(context, lpparam, spec)
                    resumed?.let { activity ->
                        if (spec.installUiHooks && !spec.ownsFloatingWindowHooks) {
                            HookCoordinator.onActivityResumed(activity, spec)
                        }
                    }
                }
            }.onFailure { error ->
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
            if (!retryScheduled && foreground?.get() != null) {
                retryScheduled = true
                handler.postDelayed({
                    retryScheduled = false
                    if (!gate.isResolved) foreground?.get()?.let { resolveStartup(it) }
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
                else if (syncNativeLocale) {
                    val appContext = activity.applicationContext
                    HookConfigReader.requestConfigSync(appContext, spec.packageName) { applyVerified(appContext) }
                }
            }
        })
        XposedBridge.hookAllMethods(Activity::class.java, "onStop", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (foreground?.get() === param.thisObject) foreground = null
            }
        })

        TargetAdapterRegistry.forSpec(spec)?.installBootstrapHooks(lpparam)
        var attached = false
        XposedBridge.hookAllMethods(Application::class.java, "attach", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (attached) return
                val context = param.args.firstOrNull() as? Context ?: return
                attached = true
                ModernHookDiagnostics.report(context)
                val receiver = object : android.content.BroadcastReceiver() {
                    override fun onReceive(ctx: Context?, intent: android.content.Intent?) {
                        val extras = intent?.extras ?: return
                        val contract = io.github.offlineglass.config.ConfigContract
                        val sourcePackage = extras.getString(contract.KEY_PACKAGE)
                        if (sourcePackage != spec.packageName && sourcePackage != context.packageName) return
                        if (!extras.containsKey(contract.KEY_REVISION)) return
                        HookConfigReader.acceptPushedConfig(
                            spec.packageName,
                            io.github.offlineglass.config.GlassConfig.fromBundle(extras),
                            revision = extras.getLong(contract.KEY_REVISION, -1L),
                        )
                        applyVerified(context)
                    }
                }
                runCatching {
                    context.registerReceiver(
                        receiver,
                        android.content.IntentFilter(io.github.offlineglass.config.ConfigContract.ACTION_CONFIG_RESPONSE),
                        Context.RECEIVER_EXPORTED,
                    )
                    startupReceiver = receiver
                    startupReceiverContext = context
                }
                resolveStartup(context)
            }
        })
    }

    private fun installEnabledHooks(context: Context, lpparam: XC_LoadPackage.LoadPackageParam, spec: TargetSpec) {
        spec.processHookInstaller?.invoke(context, lpparam.classLoader)
        if (!spec.installUiHooks || spec.ownsFloatingWindowHooks) {
            TargetHooks.install(lpparam, spec)
            return
        }

        val observeTouches = TargetAdapterRegistry.forSpec(spec)?.observeWindowTouches == true
        XposedBridge.hookAllMethods(Activity::class.java, "onPostResume", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val activity = param.thisObject as? Activity ?: return
                if (!spec.covers(activity.packageName)) return
                HookCoordinator.onActivityResumed(activity, spec)
            }
        })
        XposedBridge.hookAllMethods(Activity::class.java, "onWindowFocusChanged", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val activity = param.thisObject as? Activity ?: return
                if (!spec.covers(activity.packageName)) return
                if (param.args.firstOrNull() == true) HookCoordinator.onActivityResumed(activity, spec)
            }
        })
        if (observeTouches) {
            XposedBridge.hookAllMethods(Activity::class.java, "dispatchTouchEvent", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val activity = param.thisObject as? Activity ?: return
                    val event = param.args.firstOrNull() as? MotionEvent ?: return
                    if (!spec.covers(activity.packageName)) return
                    GlassInstaller.notifyWindowTouch(activity, event)
                }
            })
        }
        XposedBridge.hookAllMethods(Activity::class.java, "onDestroy", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val activity = param.thisObject as? Activity ?: return
                if (!spec.covers(activity.packageName)) return
                HookCoordinator.onActivityDestroyed(activity)
            }
        })
        TargetHooks.install(lpparam, spec)
    }
}
