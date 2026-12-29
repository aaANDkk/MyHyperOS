package com.aritxonly.myhypermodifier;

import android.content.Context;
import android.util.Log;

/** Lightweight diagnostic logger for merged HyperModifier runtime hooks. */
final class HookDiagnostics {
    private static final String TAG = "MyHyperOS-HM";

    private HookDiagnostics() {}

    static void attach(Context targetContext) {}

    static void failure(String packageName, String feature, Throwable error) {
        Log.w(TAG, "Hook unavailable in " + packageName + ": " + feature, error);
    }

    static void unavailable(String packageName, String feature, String detail) {
        Log.w(TAG, "Hook unavailable in " + packageName + ": " + feature + " (" + detail + ")");
    }

    static void available(String packageName, String feature) {
        Log.i(TAG, "Hook active in " + packageName + ": " + feature);
    }

    static void observed(String packageName, String feature, String detail) {
        Log.d(TAG, "Observed in " + packageName + " [" + feature + "]: " + detail);
    }

    static void ready(String packageName) {
        Log.i(TAG, "Ready in " + packageName);
    }
}
