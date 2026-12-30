package com.github.xfalcon.vhosts.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.preference.PreferenceManager;

import com.github.xfalcon.vhosts.BuildConfig;
import com.github.xfalcon.vhosts.core.DiagnosticsRingBuffer;

import java.util.List;

/**
 * Privacy-preserving logging. Per-query details are off by default; only
 * aggregated category messages are kept in a bounded, auto-expiring ring
 * buffer when the user explicitly enables diagnostics. Call sites must never
 * pass domains, IP addresses, SSIDs, URLs or raw exception messages.
 */
public final class LogUtils {
    private static final DiagnosticsRingBuffer BUFFER = new DiagnosticsRingBuffer();

    private LogUtils() {
    }

    public static void init(Context context) {
        if (context == null) {
            return;
        }
        SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(
                context.getApplicationContext());
        boolean enabled = preferences.getBoolean("DIAGNOSTICS_ENABLED", false);
        BUFFER.setEnabled(enabled, System.currentTimeMillis());
    }

    public static void setDiagnosticsEnabled(Context context, boolean enabled) {
        BUFFER.setEnabled(enabled, System.currentTimeMillis());
        if (context != null) {
            PreferenceManager.getDefaultSharedPreferences(context.getApplicationContext())
                    .edit().putBoolean("DIAGNOSTICS_ENABLED", enabled).commit();
        }
    }

    public static boolean isDiagnosticsEnabled() {
        return BUFFER.isEnabled(System.currentTimeMillis());
    }

    public static DiagnosticsRingBuffer diagnostics() {
        return BUFFER;
    }

    public static List<DiagnosticsRingBuffer.Entry> diagnosticEntries() {
        return BUFFER.snapshot();
    }

    public static void clearDiagnostics() {
        BUFFER.clear();
    }

    private static void emit(String level, String tag, String message, Throwable tr) {
        String safeTag = tag == null ? "vhosts" : tag;
        String safeMessage = DiagnosticsRingBuffer.redact(message == null ? "" : message);
        if (BuildConfig.DEBUG) {
            String throwableName = tr == null ? "" : " (" + tr.getClass().getSimpleName() + ")";
            String line = safeMessage + throwableName;
            if ("E".equals(level)) {
                Log.e(safeTag, line);
            } else if ("W".equals(level)) {
                Log.w(safeTag, line);
            } else if ("I".equals(level)) {
                Log.i(safeTag, line);
            } else if ("D".equals(level)) {
                Log.d(safeTag, line);
            } else {
                Log.v(safeTag, line);
            }
        }
        BUFFER.add(System.currentTimeMillis(), safeTag, safeMessage);
    }

    public static void v(String tag, String msg) {
        emit("V", tag, msg, null);
    }

    public static void v(String tag, String msg, Throwable tr) {
        emit("V", tag, msg, tr);
    }

    public static void d(String tag, String msg) {
        emit("D", tag, msg, null);
    }

    public static void d(String tag, String msg, Throwable tr) {
        emit("D", tag, msg, tr);
    }

    public static void i(String tag, String msg) {
        emit("I", tag, msg, null);
    }

    public static void i(String tag, String msg, Throwable tr) {
        emit("I", tag, msg, tr);
    }

    public static void w(String tag, String msg) {
        emit("W", tag, msg, null);
    }

    public static void w(String tag, String msg, Throwable tr) {
        emit("W", tag, msg, tr);
    }

    public static void e(String tag, String msg) {
        emit("E", tag, msg, null);
    }

    public static void e(String tag, String msg, Throwable tr) {
        emit("E", tag, msg, tr);
    }
}
