package com.github.xfalcon.vhosts;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.widget.Toast;

import androidx.core.content.ContextCompat;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroup;
import androidx.preference.PreferenceScreen;
import androidx.preference.SwitchPreferenceCompat;

import com.github.xfalcon.vhosts.core.AppScopeConfig;
import com.github.xfalcon.vhosts.core.UpstreamConfig;
import com.github.xfalcon.vhosts.core.VpnStatus;
import com.github.xfalcon.vhosts.data.HostRuleValidator;
import com.github.xfalcon.vhosts.data.VhostsSettings;
import com.github.xfalcon.vhosts.network.SubscriptionManager;
import com.github.xfalcon.vhosts.util.AppExecutors;
import com.github.xfalcon.vhosts.vservice.VhostsService;

public class SettingsFragment extends PreferenceFragmentCompat implements
        SharedPreferences.OnSharedPreferenceChangeListener {
    public static final String IPV4_DNS = "IPV4_DNS";
    public static final String IS_CUS_DNS = "IS_CUS_DNS";

    private BroadcastReceiver stateReceiver;
    private boolean receiverRegistered;

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        // Run legacy DNS preference migration before the new ListPreference
        // default value is persisted by the preference framework.
        VhostsSettings.getUpstreamConfig(requireContext());
        setPreferencesFromResource(R.xml.preferences, rootKey);
        PreferenceScreen screen = getPreferenceScreen();
        SharedPreferences preferences = screen.getSharedPreferences();

        final ListPreference modePreference = findPreference(VhostsSettings.KEY_DNS_MODE);
        if (modePreference != null) {
            modePreference.setOnPreferenceChangeListener((preference, newValue) -> {
                String value = String.valueOf(newValue);
                if (VhostsSettings.DNS_MODE_CUSTOM.equals(value)) {
                    UpstreamConfig current = VhostsSettings.getUpstreamConfig(requireContext());
                    if (!current.isValid()
                            && VhostsSettings.prefs(requireContext())
                            .getString(VhostsSettings.KEY_CUSTOM_DNS_V4, "").trim().isEmpty()
                            && VhostsSettings.prefs(requireContext())
                            .getString(VhostsSettings.KEY_CUSTOM_DNS_V6, "").trim().isEmpty()) {
                        Toast.makeText(requireContext(), R.string.dns_custom_empty,
                                Toast.LENGTH_LONG).show();
                        return false;
                    }
                }
                return true;
            });
        }
        Preference v4 = findPreference(VhostsSettings.KEY_CUSTOM_DNS_V4);
        if (v4 instanceof EditTextPreference) {
            v4.setOnPreferenceChangeListener((preference, newValue) -> validateDnsChange(
                    String.valueOf(newValue), false));
        }
        Preference v6 = findPreference(VhostsSettings.KEY_CUSTOM_DNS_V6);
        if (v6 instanceof EditTextPreference) {
            v6.setOnPreferenceChangeListener((preference, newValue) -> validateDnsChange(
                    String.valueOf(newValue), true));
        }
        Preference appScope = findPreference("app_scope");
        if (appScope != null) {
            appScope.setOnPreferenceClickListener(preference -> {
                startActivity(new Intent(requireContext(), AppScopeActivity.class));
                return true;
            });
        }
        Preference networkStatus = findPreference("network_status");
        if (networkStatus != null) {
            networkStatus.setOnPreferenceClickListener(preference -> {
                startActivity(new Intent(requireContext(), DiagnosticsActivity.class));
                return true;
            });
        }
        Preference diagnosticsOpen = findPreference("diagnostics_open");
        if (diagnosticsOpen != null) {
            diagnosticsOpen.setOnPreferenceClickListener(preference -> {
                startActivity(new Intent(requireContext(), DiagnosticsActivity.class));
                return true;
            });
        }
        Preference diagnosticsEnabled = findPreference("DIAGNOSTICS_ENABLED");
        if (diagnosticsEnabled != null) {
            diagnosticsEnabled.setDefaultValue(VhostsSettings.isDiagnosticsEnabled(
                    requireContext()));
            diagnosticsEnabled.setOnPreferenceChangeListener((preference, newValue) -> {
                boolean enabled = Boolean.TRUE.equals(newValue);
                VhostsSettings.setDiagnosticsEnabled(requireContext(), enabled);
                return true;
            });
        }
        Preference periodic = findPreference(VhostsSettings.KEY_SUBSCRIPTIONS_PERIODIC);
        if (periodic != null) {
            periodic.setOnPreferenceChangeListener((preference, newValue) -> {
                boolean enabled = Boolean.TRUE.equals(newValue);
                VhostsSettings.setPeriodicSubscriptionsEnabled(requireContext(), enabled);
                final Context app = requireContext().getApplicationContext();
                AppExecutors.io().execute(() -> SubscriptionManager.updateSchedule(app));
                return true;
            });
        }
        updateSummaries(screen, preferences);
        updateDynamicSummaries();
    }

    private boolean validateDnsChange(String raw, boolean ipv6Field) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            SharedPreferences prefs = VhostsSettings.prefs(requireContext());
            String mode = prefs.getString(VhostsSettings.KEY_DNS_MODE,
                    VhostsSettings.DNS_MODE_FOLLOW);
            String other = prefs.getString(ipv6Field
                    ? VhostsSettings.KEY_CUSTOM_DNS_V4
                    : VhostsSettings.KEY_CUSTOM_DNS_V6, "");
            if (VhostsSettings.DNS_MODE_CUSTOM.equals(mode)
                    && (other == null || other.trim().isEmpty())) {
                Toast.makeText(requireContext(), R.string.dns_custom_empty,
                        Toast.LENGTH_LONG).show();
                return false;
            }
            return true;
        }
        boolean familyOk = ipv6Field
                ? HostRuleValidator.isIpv6(value)
                : HostRuleValidator.isIpv4(value);
        if (!familyOk || UpstreamConfig.validateServer(value) == null) {
            Toast.makeText(requireContext(), R.string.dns_custom_error,
                    Toast.LENGTH_LONG).show();
            return false;
        }
        return true;
    }

    private void updateSummaries(PreferenceGroup group, SharedPreferences preferences) {
        for (int i = 0; i < group.getPreferenceCount(); i++) {
            Preference preference = group.getPreference(i);
            if (preference instanceof PreferenceCategory) {
                updateSummaries((PreferenceCategory) preference, preferences);
            } else if (!(preference instanceof SwitchPreferenceCompat)
                    && !"app_scope".equals(preference.getKey())
                    && !"network_status".equals(preference.getKey())
                    && !"diagnostics_open".equals(preference.getKey())) {
                setPreferenceSummary(preference, preferences);
            }
        }
    }

    private void setPreferenceSummary(Preference preference, SharedPreferences preferences) {
        if (preference instanceof ListPreference) {
            ListPreference list = (ListPreference) preference;
            if (VhostsSettings.KEY_DNS_MODE.equals(preference.getKey())) {
                String value = preferences.getString(preference.getKey(),
                        VhostsSettings.DNS_MODE_FOLLOW);
                int index = list.findIndexOfValue(value);
                list.setSummary(index >= 0 ? list.getEntries()[index]
                        : getString(R.string.pref_dns_mode_summary));
                return;
            }
        } else if (preference instanceof EditTextPreference) {
            String value = preferences.getString(preference.getKey(), "");
            if (value != null && !value.isEmpty()) {
                preference.setSummary(value);
            } else if (VhostsSettings.KEY_CUSTOM_DNS_V4.equals(preference.getKey())) {
                preference.setSummary(R.string.pref_custom_dns_v4_summary);
            } else if (VhostsSettings.KEY_CUSTOM_DNS_V6.equals(preference.getKey())) {
                preference.setSummary(R.string.pref_custom_dns_v6_summary);
            }
        }
    }

    private void updateDynamicSummaries() {
        Preference appScope = findPreference("app_scope");
        if (appScope != null) {
            AppScopeConfig scope = VhostsSettings.getAppScope(requireContext());
            appScope.setSummary(scope.describe() + "\n"
                    + getString(R.string.app_scope_summary));
        }
        Preference networkStatus = findPreference("network_status");
        if (networkStatus != null) {
            VpnStatus status = VhostsService.getStatus();
            StringBuilder builder = new StringBuilder();
            builder.append(status.describeState());
            if (!status.networkDescription.isEmpty()) {
                builder.append('\n').append(status.networkDescription);
            }
            if (!status.upstreamDescription.isEmpty()) {
                builder.append('\n').append(status.upstreamDescription);
            }
            if (!status.message.isEmpty()) {
                builder.append('\n').append(status.message);
            }
            if (!status.retryStatus.isEmpty()) {
                builder.append('\n').append(status.retryStatus);
            }
            networkStatus.setSummary(builder.toString());
        }
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences preferences, String key) {
        if (key == null) {
            return;
        }
        Preference preference = findPreference(key);
        if (preference != null && !(preference instanceof SwitchPreferenceCompat)) {
            setPreferenceSummary(preference, preferences);
        }
        if (VhostsSettings.KEY_DNS_MODE.equals(key)
                || VhostsSettings.KEY_CUSTOM_DNS_V4.equals(key)
                || VhostsSettings.KEY_CUSTOM_DNS_V6.equals(key)) {
            VhostsService.reloadUpstreamIfRunning(requireContext());
        }
    }

    @Override
    public void onStart() {
        super.onStart();
        if (!receiverRegistered) {
            stateReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    updateDynamicSummaries();
                }
            };
            ContextCompat.registerReceiver(requireContext(), stateReceiver,
                    new IntentFilter(VhostsService.BROADCAST_VPN_STATE),
                    ContextCompat.RECEIVER_NOT_EXPORTED);
            receiverRegistered = true;
        }
    }

    @Override
    public void onStop() {
        if (receiverRegistered) {
            requireContext().unregisterReceiver(stateReceiver);
            receiverRegistered = false;
        }
        super.onStop();
    }

    @Override
    public void onResume() {
        super.onResume();
        getPreferenceManager().getSharedPreferences()
                .registerOnSharedPreferenceChangeListener(this);
        updateDynamicSummaries();
    }

    @Override
    public void onPause() {
        getPreferenceManager().getSharedPreferences()
                .unregisterOnSharedPreferenceChangeListener(this);
        super.onPause();
    }
}
