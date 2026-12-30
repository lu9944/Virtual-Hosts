package com.github.xfalcon.vhosts.data;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.preference.PreferenceManager;

import com.github.xfalcon.vhosts.core.AppScopeConfig;
import com.github.xfalcon.vhosts.core.UpstreamConfig;
import com.github.xfalcon.vhosts.util.LogUtils;

/**
 * Typed access to preferences with migration from the legacy DNS keys.
 */
public final class VhostsSettings {
    public static final String KEY_DNS_MODE = "DNS_MODE";
    public static final String KEY_CUSTOM_DNS_V4 = "CUSTOM_DNS_V4";
    public static final String KEY_CUSTOM_DNS_V6 = "CUSTOM_DNS_V6";
    public static final String KEY_APP_SCOPE = "APP_SCOPE_JSON";
    public static final String KEY_DIAGNOSTICS = "DIAGNOSTICS_ENABLED";
    public static final String KEY_SUBSCRIPTIONS_PERIODIC = "SUBSCRIPTIONS_PERIODIC";

    // Legacy keys kept for migration.
    public static final String LEGACY_IS_CUSTOM_DNS = "IS_CUS_DNS";
    public static final String LEGACY_IPV4_DNS = "IPV4_DNS";

    public static final String DNS_MODE_FOLLOW = "FOLLOW_NETWORK";
    public static final String DNS_MODE_CUSTOM = "CUSTOM";

    private VhostsSettings() {
    }

    public static SharedPreferences prefs(Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context.getApplicationContext());
    }

    public static UpstreamConfig getUpstreamConfig(Context context) {
        SharedPreferences preferences = prefs(context);
        String mode = preferences.getString(KEY_DNS_MODE, null);
        if (mode == null) {
            // Upgrade path: preserve a valid legacy custom DNS selection.
            boolean legacyCustom = preferences.getBoolean(LEGACY_IS_CUSTOM_DNS, false);
            String legacyServer = preferences.getString(LEGACY_IPV4_DNS, null);
            if (legacyCustom && UpstreamConfig.validateServer(legacyServer) != null) {
                String normalized = UpstreamConfig.validateServer(legacyServer);
                if (HostRuleValidator.isIpv6(normalized)) {
                    preferences.edit()
                            .putString(KEY_DNS_MODE, DNS_MODE_CUSTOM)
                            .putString(KEY_CUSTOM_DNS_V4, "")
                            .putString(KEY_CUSTOM_DNS_V6, normalized)
                            .commit();
                    return UpstreamConfig.custom("", normalized);
                }
                preferences.edit()
                        .putString(KEY_DNS_MODE, DNS_MODE_CUSTOM)
                        .putString(KEY_CUSTOM_DNS_V4, normalized)
                        .putString(KEY_CUSTOM_DNS_V6, "")
                        .commit();
                return UpstreamConfig.custom(normalized, "");
            }
            String v4 = preferences.getString(KEY_CUSTOM_DNS_V4, "");
            String v6 = preferences.getString(KEY_CUSTOM_DNS_V6, "");
            UpstreamConfig migrated = UpstreamConfig.custom(v4, v6);
            if (migrated.isValid() && !preferences.contains(KEY_CUSTOM_DNS_V4)
                    && !preferences.contains(KEY_CUSTOM_DNS_V6)) {
                migrated = UpstreamConfig.followNetwork();
            }
            preferences.edit().putString(KEY_DNS_MODE, distributedMode(migrated)).commit();
            return migrated;
        }
        if (DNS_MODE_CUSTOM.equals(mode)) {
            return UpstreamConfig.custom(
                    preferences.getString(KEY_CUSTOM_DNS_V4, ""),
                    preferences.getString(KEY_CUSTOM_DNS_V6, ""));
        }
        return UpstreamConfig.followNetwork();
    }

    private static String distributedMode(UpstreamConfig config) {
        return config.getMode() == UpstreamConfig.Mode.CUSTOM
                ? DNS_MODE_CUSTOM : DNS_MODE_FOLLOW;
    }

    public static void saveUpstreamConfig(Context context, UpstreamConfig config) {
        SharedPreferences.Editor editor = prefs(context).edit();
        if (config.getMode() == UpstreamConfig.Mode.CUSTOM) {
            String v4 = null;
            String v6 = null;
            for (String server : config.getCustomServers()) {
                if (HostRuleValidator.isIpv6(server)) {
                    v6 = server;
                } else {
                    v4 = server;
                }
            }
            editor.putString(KEY_DNS_MODE, DNS_MODE_CUSTOM);
            editor.putString(KEY_CUSTOM_DNS_V4, v4 == null ? "" : v4);
            editor.putString(KEY_CUSTOM_DNS_V6, v6 == null ? "" : v6);
            // Keep legacy keys coherent for older helper screens.
            editor.putBoolean(LEGACY_IS_CUSTOM_DNS, true);
            if (v4 != null) {
                editor.putString(LEGACY_IPV4_DNS, v4);
            }
        } else {
            editor.putString(KEY_DNS_MODE, DNS_MODE_FOLLOW);
            editor.putBoolean(LEGACY_IS_CUSTOM_DNS, false);
        }
        editor.commit();
    }

    public static AppScopeConfig getAppScope(Context context) {
        SharedPreferences preferences = prefs(context);
        String json = preferences.getString(KEY_APP_SCOPE, null);
        if (json == null) {
            AppScopeConfig config = AppScopeConfig.legacyCompatibleDefault();
            preferences.edit().putString(KEY_APP_SCOPE, config.toJson()).commit();
            return config;
        }
        return AppScopeConfig.fromJson(json);
    }

    public static void saveAppScope(Context context, AppScopeConfig config) {
        prefs(context).edit().putString(KEY_APP_SCOPE, config.toJson()).commit();
    }

    public static boolean isDiagnosticsEnabled(Context context) {
        return prefs(context).getBoolean(KEY_DIAGNOSTICS, false);
    }

    public static void setDiagnosticsEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_DIAGNOSTICS, enabled).commit();
        LogUtils.setDiagnosticsEnabled(context, enabled);
    }

    public static boolean isPeriodicSubscriptionsEnabled(Context context) {
        return prefs(context).getBoolean(KEY_SUBSCRIPTIONS_PERIODIC, true);
    }

    public static void setPeriodicSubscriptionsEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_SUBSCRIPTIONS_PERIODIC, enabled).commit();
    }
}
