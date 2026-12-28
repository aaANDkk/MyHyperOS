package io.github.offlineglass.hook.themecrack

import android.app.Application
import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.io.File
import java.lang.reflect.Field
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hooks for "HyperOS 主题破解" (theme/paid-content checks).
 *
 * The feature spans FOUR applications and each process gets its own install:
 *  - system (system_server): DRM validation is released only during
 *    ThemeReceiver.validateTheme, mirroring the original before/after hooks.
 *  - com.android.thememanager: purchase flags, discount labels, large-icon
 *    rights files, and the two obfuscated hooks found by DEX string search.
 *  - com.miui.personalassistant: paid MAML/widget checks.
 *  - com.miui.home: the legacy Java launcher's paid-widget checks (kept for
 *    old launchers; absent classes on the new Flutter launcher are skipped).
 *
 * The master switch is independent from every app's corner/glass switch.
 */
internal object ThemeCrackHook {
    private const val TAG = "MyHyperOS-ThemeCrack"
    private const val PACKAGE_THEME = "com.android.thememanager"
    private const val PACKAGE_ASSISTANT = "com.miui.personalassistant"
    private const val PACKAGE_HOME = "com.miui.home"

    private val DRM_STRINGS = setOf("theme", "ThemeManagerTag", "/system", "check rights isLegal:")
    private val LARGE_ICON_STRINGS = setOf(
        "apply failed",
        "/data/system/theme/large_icons/",
        "default_large_icon_product_id",
        "largeicons",
        "relativePackageList is empty",
    )
    private const val LARGE_ICON_RIGHTS_DIR =
        "/storage/emulated/0/Android/data/com.android.thememanager/files/MIUI/theme/.data/rights/theme"

    private val systemInstalled = AtomicBoolean()
    private val installedPackages = ConcurrentHashMap.newKeySet<String>()
    private val dexScanStarted = AtomicBoolean()

    fun installSystemServer(module: XposedModule, classLoader: ClassLoader) {
        if (!systemInstalled.compareAndSet(false, true)) return
        ThemeCrackState.bind(module)
        runCatching { installFramework(classLoader) }
            .onFailure { log("system framework hooks unavailable: $it") }
    }

    fun installForPackage(module: XposedModule, packageName: String, classLoader: ClassLoader) {
        if (packageName != PACKAGE_THEME && packageName != PACKAGE_ASSISTANT && packageName != PACKAGE_HOME) return
        if (!installedPackages.add(packageName)) return
        ThemeCrackState.bind(module)
        runCatching {
            when (packageName) {
                PACKAGE_THEME -> installThemeManager(classLoader)
                PACKAGE_ASSISTANT -> installAssistant(classLoader)
                PACKAGE_HOME -> installHome(classLoader)
            }
        }.onFailure { log("$packageName hooks unavailable: $it") }
    }

    // ------------------------------------------------------------ system_server
    private fun installFramework(loader: ClassLoader) {
        val receiver = Class.forName("miui.drm.ThemeReceiver", false, loader)
        val manager = Class.forName("miui.drm.DrmManager", false, loader)
        val success = Class.forName("miui.drm.DrmManager\$DrmResult", false, loader)
            .getField("DRM_SUCCESS").get(null)
            ?: error("DrmResult.DRM_SUCCESS unavailable")

        // validateTheme recurses through theme files. Count nesting so an inner
        // call cannot clear the guard for the outer one; clear after every call
        // even if the feature was disabled while validateTheme was running.
        val validating = ThreadLocal.withInitial { 0 }

        val validateHooks = XposedBridge.hookAllMethods(receiver, "validateTheme", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (ThemeCrackState.isEnabled()) validating.set(validating.get() + 1)
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                val depth = validating.get()
                if (depth > 0) validating.set(depth - 1)
            }
        })
        if (validateHooks.isEmpty()) {
            log("system framework: ThemeReceiver.validateTheme not found; no hook installed")
            return
        }

        // Only hook overloads that actually return DrmResult. A future ROM adding
        // an isLegal overload with another return type must stay untouched.
        var legalHooks = 0
        manager.declaredMethods
            .filter { it.name == "isLegal" && it.returnType.isAssignableFrom(success.javaClass) }
            .forEach { method ->
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!ThemeCrackState.isEnabled() || validating.get() <= 0) return
                        param.setResult(success)
                    }
                })
                legalHooks++
            }
        log(
            "system framework hooks installed: validateTheme=${validateHooks.size}" +
                " isLegal=$legalHooks",
        )
    }

    // ------------------------------------------------------------ theme manager
    private fun installThemeManager(loader: ClassLoader) {
        runCatching { installOnlineResourceDetail(loader) }
            .onFailure { log("ThemeManager OnlineResourceDetail unavailable: $it") }
        runCatching { installDiscountPrice(loader) }
            .onFailure { log("ThemeManager DiscountPriceView unavailable: $it") }
        runCatching {
            installReturnConstantByType(
                "com.miui.maml.widget.edit.MamlutilKt",
                "themeManagerSupportPaidWidget",
                false,
                loader,
            )
        }.onFailure { log("ThemeManager MamlutilKt unavailable: $it") }

        ThemeCrackState.onEnabled { triggerDexScan(loader) }
    }

    private fun installOnlineResourceDetail(loader: ClassLoader) {
        val type = Class.forName(
            "com.android.thememanager.detail.theme.model.OnlineResourceDetail",
            false,
            loader,
        )
        val methods = type.declaredMethods.filter { it.name == "toResource" }
        if (methods.isEmpty()) {
            log("ThemeManager OnlineResourceDetail.toResource not found")
            return
        }
        methods.forEach { method ->
            XposedBridge.hookMethod(method, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!ThemeCrackState.isEnabled()) return
                    val target = param.thisObject ?: return
                    val category = fieldValue(target, "category") as? String
                    if (category?.contains("rear", ignoreCase = true) == true) {
                        // Rear-screen themes use a different apply path; forcing
                        // bought there breaks apply. Let the real DRM check run.
                        ThemeCrackRearScreen.mark()
                    } else {
                        setFieldValue(target, "bought", true)
                    }
                }
            })
        }
        log("ThemeManager OnlineResourceDetail.toResource hooked (${methods.size} overloads)")
    }

    private fun installDiscountPrice(loader: ClassLoader) {
        val type = Class.forName(
            "com.android.thememanager.basemodule.views.DiscountPriceView",
            false,
            loader,
        )
        val methods = type.declaredMethods.filter {
            it.parameterCount == 2 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                it.parameterTypes[1] == Int::class.javaPrimitiveType &&
                it.returnType == Void.TYPE
        }
        if (methods.isEmpty()) {
            log("ThemeManager DiscountPriceView method not found")
            return
        }
        methods.forEach { method ->
            XposedBridge.hookMethod(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!ThemeCrackState.isEnabled()) return
                    if (param.args != null && param.args.size > 1) param.args[1] = 0
                }
            })
        }
        log("ThemeManager DiscountPriceView hooked (${methods.size} overloads)")
    }

    private fun triggerDexScan(loader: ClassLoader) {
        if (!dexScanStarted.compareAndSet(false, true)) return
        Thread({ installDexHooks(loader) }, "MyHyperOS-ThemeCrack-Dex").apply {
            isDaemon = true
            start()
        }
    }

    private fun installDexHooks(loader: ClassLoader) {
        val apk = awaitTargetSourceDir(PACKAGE_THEME)
        if (apk == null) {
            log("ThemeManager sourceDir unavailable; obfuscated hooks skipped")
            return
        }
        val drmSuccess = runCatching {
            Class.forName("miui.drm.DrmManager\$DrmResult", false, loader)
                .getField("DRM_SUCCESS").get(null)
        }.getOrNull()
        val drmSuccessClass = drmSuccess?.javaClass
        val queries = linkedMapOf(
            "DrmResult" to ThemeCrackDex.Query(DRM_STRINGS) { method ->
                drmSuccessClass?.let { method.returnType.isAssignableFrom(it) } == true
            },
            "LargeIcon" to ThemeCrackDex.Query(LARGE_ICON_STRINGS),
        )
        val found = runCatching { ThemeCrackDex.find(apk, queries, loader) }
            .onFailure { log("ThemeManager DEX search failed: $it") }
            .getOrNull()
            ?: return

        val drmMethod = found["DrmResult"]
        if (drmMethod != null && drmSuccess != null) {
            val result = drmSuccess
            XposedBridge.hookMethod(drmMethod, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!ThemeCrackState.isEnabled()) return
                    if (ThemeCrackRearScreen.isActive()) return
                    param.setResult(result)
                }
            })
            log("ThemeManager obfuscated DrmResult hook installed: ${drmMethod.declaringClass.name}#${drmMethod.name}")
        } else {
            log("ThemeManager obfuscated DrmResult method not found")
        }

        val largeIconMethod = found["LargeIcon"]
        if (largeIconMethod != null) {
            XposedBridge.hookMethod(largeIconMethod, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!ThemeCrackState.isEnabled()) return
                    runCatching { prepareLargeIconRights(loader, param.thisObject) }
                        .onFailure { log("ThemeManager large-icon rights failed: $it") }
                }
            })
            log("ThemeManager obfuscated LargeIcon hook installed: ${largeIconMethod.declaringClass.name}#${largeIconMethod.name}")
        } else {
            log("ThemeManager obfuscated LargeIcon method not found")
        }
    }

    private fun prepareLargeIconRights(loader: ClassLoader, target: Any) {
        val resourceType = Class.forName(
            "com.android.thememanager.basemodule.resource.model.Resource",
            false,
            loader,
        )
        val field = findFieldOfType(target.javaClass, resourceType) ?: return
        val resource = fieldValue(target, field.name) ?: return
        val productId = callNoArg(resource, "getProductId")?.toString() ?: return
        val directory = File(LARGE_ICON_RIGHTS_DIR)
        if (!directory.exists() && !directory.mkdirs()) return
        val rights = File(directory, "$productId-largeicons.mra")
        if (!rights.exists()) rights.createNewFile()
    }

    // --------------------------------------------------------- personal assistant
    private fun installAssistant(loader: ClassLoader) {
        installReturnConstantByType(
            "com.miui.maml.widget.edit.MamlutilKt",
            "themeManagerSupportPaidWidget",
            false,
            loader,
        )
        installReturnConstantByType(
            "com.miui.personalassistant.picker.business.detail.PickerDetailViewModel",
            "isCanDirectAddMaMl",
            true,
            loader,
        )
        installReturnConstantByType(
            "com.miui.personalassistant.picker.business.detail.utils.PickerDetailDownloadManager\$Companion",
            "isCanDownload",
            true,
            loader,
        )
        installReturnConstantByType(
            "com.miui.personalassistant.picker.business.detail.utils.PickerDetailUtil",
            "isCanAutoDownloadMaMl",
            true,
            loader,
        )
        installReturnConstantByType(
            "com.miui.personalassistant.picker.business.detail.bean.PickerDetailResponse",
            "isPay",
            false,
            loader,
        )
        installReturnConstantByType(
            "com.miui.personalassistant.picker.business.detail.bean.PickerDetailResponse",
            "isBought",
            true,
            loader,
        )
        installReturnConstantByType(
            "com.miui.personalassistant.picker.business.detail.bean.PickerDetailResponseWrapper",
            "isPay",
            false,
            loader,
        )
        installReturnConstantByType(
            "com.miui.personalassistant.picker.business.detail.bean.PickerDetailResponseWrapper",
            "isBought",
            true,
            loader,
        )
        installAssistantRearSkip(
            "com.miui.personalassistant.picker.business.detail.PickerDetailViewModel",
            "shouldCheckMamlBoughtState",
            loader,
        )
        installAssistantRearSkip(
            "com.miui.personalassistant.picker.business.detail.PickerDetailViewModel",
            "isTargetPositionMamlPayAndDownloading",
            loader,
        )
        installReturnConstantByType(
            "com.miui.personalassistant.picker.business.detail.PickerDetailViewModel",
            "checkIsIndependentProcessWidgetForPosition",
            true,
            loader,
        )
    }

    private fun installAssistantRearSkip(className: String, methodName: String, loader: ClassLoader) {
        val type = runCatching { Class.forName(className, false, loader) }.getOrNull()
        if (type == null) {
            log("$className unavailable; skip $methodName")
            return
        }
        val method = runCatching { type.declaredMethods.firstOrNull { it.name == methodName } }.getOrNull()
        if (method == null) {
            log("$className#$methodName not found")
            return
        }
        XposedBridge.hookMethod(method, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!ThemeCrackState.isEnabled()) return
                if (ThemeCrackRearScreen.fromRearStack()) return
                param.setResult(false)
            }
        })
        log("hook $className#$methodName (rear-screen aware)")
    }

    // ----------------------------------------------------------------- launcher
    private fun installHome(loader: ClassLoader) {
        installReturnConstantByType(
            "com.miui.maml.widget.edit.MamlutilKt",
            "themeManagerSupportPaidWidget",
            false,
            loader,
        )
        installReturnConstantByType(
            "com.miui.home.launcher.gadget.MaMlPendingHostView",
            "isCanAutoStartDownload",
            true,
            loader,
        )
    }

    // ------------------------------------------------------------------ helpers
    private fun installReturnConstantByType(
        className: String,
        methodName: String,
        value: Any,
        loader: ClassLoader,
    ) {
        val type = runCatching { Class.forName(className, false, loader) }.getOrNull()
        if (type == null) {
            log("$className not present; skip $methodName")
            return
        }
        val method = runCatching { type.declaredMethods.firstOrNull { it.name == methodName } }.getOrNull()
        if (method == null) {
            log("$className#$methodName not found")
            return
        }
        XposedBridge.hookMethod(method, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (ThemeCrackState.isEnabled()) param.setResult(value)
            }
        })
        log("hook $className#$methodName -> $value")
    }

    private fun awaitTargetSourceDir(packageName: String): String? {
        var source = currentApplication()
            ?.takeIf { it.packageName == packageName }
            ?.applicationInfo?.sourceDir
        var attempts = 0
        while (source == null && attempts++ < 100) {
            runCatching { Thread.sleep(50L) }
            source = currentApplication()
                ?.takeIf { it.packageName == packageName }
                ?.applicationInfo?.sourceDir
        }
        return source
    }

    private fun currentApplication(): Application? = runCatching {
        Class.forName("android.app.ActivityThread")
            .getMethod("currentApplication")
            .invoke(null) as? Application
    }.getOrNull()

    private fun fieldValue(target: Any, name: String): Any? {
        var type: Class<*>? = target.javaClass
        while (type != null) {
            val field = runCatching { type.getDeclaredField(name) }.getOrNull()
            if (field != null) {
                field.isAccessible = true
                return runCatching { field.get(target) }.getOrNull()
            }
            type = type.superclass
        }
        return null
    }

    private fun setFieldValue(target: Any, name: String, value: Any) {
        var type: Class<*>? = target.javaClass
        while (type != null) {
            val field = runCatching { type.getDeclaredField(name) }.getOrNull()
            if (field != null) {
                field.isAccessible = true
                runCatching { field.set(target, value) }
                return
            }
            type = type.superclass
        }
    }

    private fun findFieldOfType(type: Class<*>, wanted: Class<*>): Field? {
        var current: Class<*>? = type
        while (current != null) {
            val field = current.declaredFields.firstOrNull { it.type == wanted }
            if (field != null) {
                field.isAccessible = true
                return field
            }
            current = current.superclass
        }
        return null
    }

    private fun callNoArg(target: Any, name: String): Any? {
        var type: Class<*>? = target.javaClass
        while (type != null) {
            val method = runCatching { type.getDeclaredMethod(name) }.getOrNull()
            if (method != null) {
                method.isAccessible = true
                return runCatching { method.invoke(target) }.getOrNull()
            }
            type = type.superclass
        }
        return null
    }

    private fun log(message: String) {
        Log.i(TAG, message)
        runCatching { XposedBridge.log("$TAG: $message") }
    }
}
