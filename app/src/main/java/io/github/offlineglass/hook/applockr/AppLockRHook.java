package io.github.offlineglass.hook.applockr;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.os.Handler;
import android.util.Log;

import androidx.annotation.NonNull;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * Clean, lightweight integration of 1812z/APPLock-R (based on Mufanc/AppLock).
 *
 * Hooks com.android.server.am.ProcessCleanerBase#killOnce inside system_server only.
 * Performance & safety hardening:
 *  - Cached reflection handles resolved once at install time (zero per-call field/method scans).
 *  - Instant O(1) fast-path returning chain.proceed() when disabled or policy is unrelated.
 *  - Fully guarded with try/catch + PROTECTIVE exception mode so system_server can never crash.
 */
public final class AppLockRHook {
    private static final String TAG = "MyHyperOS-APPLockR";
    private static final int ONE_KEY_CLEAN_POLICY = 1;
    private static final int SWIPE_KILL_POLICY = 7;
    private static final String SWIPE_KILL_REASON = "SwipeUpClean";

    private static volatile boolean installed = false;
    private static volatile boolean enabled = AppLockRConfig.DEFAULT_ENABLED;
    private static volatile boolean blockSwipeClean = AppLockRConfig.DEFAULT_BLOCK_SWIPE_CLEAN;
    private static volatile boolean blockOneKeyClean = AppLockRConfig.DEFAULT_BLOCK_ONE_KEY_CLEAN;
    private static volatile int cleanMode = AppLockRConfig.DEFAULT_CLEAN_MODE;
    private static volatile Set<String> protectedPackages = Collections.emptySet();

    // Cached reflection handles on ProcessRecord (resolved once on system_server start).
    private static Field infoField;
    private static Field userIdField;
    private static Field pkgListField;
    private static volatile Method getPackageListMethod;
    private static volatile boolean getPackageListResolved = false;

    private static final SharedPreferences.OnSharedPreferenceChangeListener CONFIG_LISTENER =
            (prefs, key) -> {
                if (key == null
                        || AppLockRConfig.KEY_ENABLED.equals(key)
                        || AppLockRConfig.KEY_PACKAGES.equals(key)
                        || AppLockRConfig.KEY_BLOCK_SWIPE_CLEAN.equals(key)
                        || AppLockRConfig.KEY_BLOCK_ONE_KEY_CLEAN.equals(key)
                        || AppLockRConfig.KEY_CLEAN_MODE.equals(key)) {
                    refreshConfig(prefs);
                }
            };

    private AppLockRHook() {}

    public static void install(
            @NonNull XposedModule module,
            @NonNull XposedModuleInterface.SystemServerStartingParam param
    ) {
        if (installed) return;
        installed = true;
        try {
            SharedPreferences prefs = module.getRemotePreferences(AppLockRConfig.PREFS_NAME);
            refreshConfig(prefs);
            prefs.registerOnSharedPreferenceChangeListener(CONFIG_LISTENER);
        } catch (Throwable t) {
            Log.e(TAG, "remote prefs init failed", t);
        }
        try {
            hookProcessCleanerBase(module, param.getClassLoader());
            Log.i(TAG, "installed on ProcessCleanerBase#killOnce (enabled=" + enabled + ")");
        } catch (Throwable t) {
            Log.e(TAG, "hook install failed; system_server left untouched", t);
        }
    }

    private static void refreshConfig(SharedPreferences prefs) {
        try {
            enabled = prefs.getBoolean(AppLockRConfig.KEY_ENABLED, AppLockRConfig.DEFAULT_ENABLED);
            blockSwipeClean = prefs.getBoolean(AppLockRConfig.KEY_BLOCK_SWIPE_CLEAN, AppLockRConfig.DEFAULT_BLOCK_SWIPE_CLEAN);
            blockOneKeyClean = prefs.getBoolean(AppLockRConfig.KEY_BLOCK_ONE_KEY_CLEAN, AppLockRConfig.DEFAULT_BLOCK_ONE_KEY_CLEAN);
            cleanMode = prefs.getInt(AppLockRConfig.KEY_CLEAN_MODE, AppLockRConfig.DEFAULT_CLEAN_MODE);
            Set<String> raw = prefs.getStringSet(AppLockRConfig.KEY_PACKAGES, Collections.emptySet());
            protectedPackages = (raw == null || raw.isEmpty()) ? Collections.emptySet() : new HashSet<>(raw);
        } catch (Throwable t) {
            Log.e(TAG, "config refresh failed", t);
        }
    }

    private static void hookProcessCleanerBase(XposedModule module, ClassLoader classLoader) throws Throwable {
        Class<?> processRecordClass = Class.forName("com.android.server.am.ProcessRecord", false, classLoader);
        Class<?> pmsClass = Class.forName("com.android.server.am.ProcessManagerService", false, classLoader);
        Class<?> cleanerClass = Class.forName("com.android.server.am.ProcessCleanerBase", false, classLoader);

        infoField = findField(processRecordClass, "info");
        userIdField = findField(processRecordClass, "userId");
        pkgListField = findField(processRecordClass, "mPkgList");

        Method killOnce = cleanerClass.getDeclaredMethod(
                "killOnce",
                processRecordClass,
                int.class,
                String.class,
                boolean.class,
                pmsClass,
                String.class,
                Handler.class,
                Context.class
        );
        killOnce.setAccessible(true);

        module.hook(killOnce)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(chain -> {
                    if (!enabled) return chain.proceed();
                    try {
                        List<Object> args = chain.getArgs();
                        if (args == null || args.size() < 3) return chain.proceed();
                        Object policyObj = args.get(1);
                        if (!(policyObj instanceof Integer)) return chain.proceed();
                        int policy = (Integer) policyObj;
                        if (!isProtectedCleanPolicy(policy)) return chain.proceed();

                        Object app = args.get(0);
                        if (app == null) return chain.proceed();

                        String reason = args.get(2) instanceof String ? (String) args.get(2) : null;
                        if (!isExpectedCleanReason(policy, reason)) return chain.proceed();

                        String pkg = resolvePackageName(app);
                        if (pkg != null) {
                            Set<String> list = protectedPackages;
                            boolean inList = list.contains(pkg);
                            if (!inList && userIdField != null) {
                                int uid = userIdField.getInt(app);
                                inList = list.contains(uid + ":" + pkg);
                            }
                            boolean shouldBlock = (cleanMode == AppLockRConfig.CLEAN_MODE_BLACKLIST)
                                    ? !inList
                                    : inList;
                            if (shouldBlock) {
                                return null;
                            }
                        }
                    } catch (Throwable t) {
                        Log.e(TAG, "killOnce guard caught error; falling back to stock", t);
                    }
                    return chain.proceed();
                });
    }

    private static boolean isProtectedCleanPolicy(int policy) {
        return (policy == ONE_KEY_CLEAN_POLICY && blockOneKeyClean)
                || (policy == SWIPE_KILL_POLICY && blockSwipeClean);
    }

    private static boolean isExpectedCleanReason(int policy, String reason) {
        return policy == ONE_KEY_CLEAN_POLICY || reason == null || SWIPE_KILL_REASON.equals(reason);
    }

    private static String resolvePackageName(Object processRecord) {
        try {
            if (infoField != null) {
                Object info = infoField.get(processRecord);
                if (info instanceof ApplicationInfo) {
                    String pkg = ((ApplicationInfo) info).packageName;
                    if (pkg != null) return pkg;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            if (pkgListField != null) {
                Object pkgList = pkgListField.get(processRecord);
                if (pkgList != null) {
                    Method m = getPackageListMethod;
                    if (!getPackageListResolved) {
                        getPackageListResolved = true;
                        for (Method candidate : pkgList.getClass().getMethods()) {
                            if ("getPackageList".equals(candidate.getName()) && candidate.getParameterCount() == 0) {
                                m = candidate;
                                getPackageListMethod = candidate;
                                break;
                            }
                        }
                    }
                    if (m != null) {
                        Object result = m.invoke(pkgList);
                        if (result instanceof String[]) {
                            String[] arr = (String[]) result;
                            if (arr.length > 0) return arr[0];
                        } else if (result instanceof Collection) {
                            for (Object item : (Collection<?>) result) {
                                if (item instanceof String) return (String) item;
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Field findField(Class<?> type, String name) {
        Class<?> current = type;
        while (current != null) {
            try {
                Field f = current.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        return null;
    }
}
