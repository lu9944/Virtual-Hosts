package com.github.xfalcon.vhosts;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.widget.Toast;

import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroup;
import androidx.preference.PreferenceScreen;
import androidx.preference.TwoStatePreference;

import com.github.xfalcon.vhosts.util.LogUtils;

import org.xbill.DNS.Address;

public class SettingsFragment extends PreferenceFragmentCompat implements
        SharedPreferences.OnSharedPreferenceChangeListener {
    private static final String TAG = SettingsFragment.class.getName();

    public static final String IPV4_DNS = "IPV4_DNS";
    public static final String IS_CUS_DNS = "IS_CUS_DNS";

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        setPreferencesFromResource(R.xml.preferences, rootKey);
        PreferenceScreen screen = getPreferenceScreen();
        SharedPreferences preferences = screen.getSharedPreferences();
        updateSummaries(screen, preferences);

        Preference dnsPreference = findPreference(IPV4_DNS);
        if (dnsPreference != null) {
            dnsPreference.setOnPreferenceChangeListener((preference, newValue) -> {
                try {
                    Address.getByAddress(String.valueOf(newValue).trim());
                    return true;
                } catch (Exception e) {
                    LogUtils.e(TAG, "Invalid DNS address", e);
                    Toast.makeText(requireContext(), R.string.dns4_error, Toast.LENGTH_LONG).show();
                    return false;
                }
            });
        }
    }

    private void updateSummaries(PreferenceGroup group, SharedPreferences preferences) {
        for (int i = 0; i < group.getPreferenceCount(); i++) {
            Preference preference = group.getPreference(i);
            if (preference instanceof PreferenceCategory) {
                updateSummaries((PreferenceCategory) preference, preferences);
            }
            if (!(preference instanceof TwoStatePreference)) {
                setPreferenceSummary(preference,
                        preferences.getString(preference.getKey(), ""));
            }
        }
    }

    private void setPreferenceSummary(Preference preference, String value) {
        if (preference instanceof ListPreference) {
            ListPreference listPreference = (ListPreference) preference;
            int index = listPreference.findIndexOfValue(value);
            if (index >= 0) {
                listPreference.setSummary(listPreference.getEntries()[index]);
            }
        } else if (preference instanceof EditTextPreference) {
            preference.setSummary(value);
        }
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences preferences, String key) {
        if (key == null) {
            return;
        }
        Preference preference = findPreference(key);
        if (preference != null && !(preference instanceof TwoStatePreference)) {
            setPreferenceSummary(preference, preferences.getString(key, ""));
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        getPreferenceManager().getSharedPreferences()
                .registerOnSharedPreferenceChangeListener(this);
    }

    @Override
    public void onPause() {
        getPreferenceManager().getSharedPreferences()
                .unregisterOnSharedPreferenceChangeListener(this);
        super.onPause();
    }
}
