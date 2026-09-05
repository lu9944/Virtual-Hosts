package com.github.xfalcon.vhosts;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.preference.CheckBoxPreference;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroup;
import androidx.preference.PreferenceScreen;

import com.github.xfalcon.vhosts.util.FileUtils;
import com.github.xfalcon.vhosts.util.HttpUtils;
import com.github.xfalcon.vhosts.util.LogUtils;
import com.github.xfalcon.vhosts.vservice.DnsChange;

import org.xbill.DNS.Address;

import java.io.InputStream;

public class SettingsFragment extends PreferenceFragmentCompat implements
        SharedPreferences.OnSharedPreferenceChangeListener {
    private static final String TAG = SettingsFragment.class.getName();

    public static final String IS_NET = "IS_NET";
    public static final String HOSTS_URL = "HOSTS_URL";
    public static final String HOSTS_URI = "HOST_URI";
    public static final String NET_HOST_FILE = "net_hosts";
    public static final String IPV4_DNS = "IPV4_DNS";
    public static final String IS_CUS_DNS = "IS_CUS_DNS";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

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
                    Address.getByAddress(String.valueOf(newValue));
                    return true;
                } catch (Exception e) {
                    LogUtils.e(TAG, "Invalid DNS address", e);
                    Toast.makeText(requireContext(), R.string.dns4_error, Toast.LENGTH_LONG).show();
                    return false;
                }
            });
        }

        Preference urlPreference = findPreference(HOSTS_URL);
        if (urlPreference != null) {
            urlPreference.setOnPreferenceChangeListener((preference, newValue) -> {
                String url = String.valueOf(newValue);
                if (!isUrl(url)) {
                    Toast.makeText(requireContext(), R.string.url_error, Toast.LENGTH_LONG).show();
                    return false;
                }
                downloadHosts(requireContext(), url);
                return true;
            });
        }
    }

    private void downloadHosts(Context context, String url) {
        int padding = 30;
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.HORIZONTAL);
        content.setPadding(padding, padding, padding, padding);
        content.setGravity(Gravity.CENTER);
        ProgressBar progressBar = new ProgressBar(context);
        progressBar.setIndeterminate(true);
        progressBar.setPadding(0, 0, padding, 0);
        content.addView(progressBar);
        TextView message = new TextView(context);
        message.setText(R.string.download_alert);
        message.setTextColor(Color.BLACK);
        message.setTextSize(20);
        content.addView(message);

        AlertDialog dialog = new AlertDialog.Builder(context)
                .setCancelable(true)
                .setView(content)
                .create();
        dialog.show();

        new Thread(() -> {
            try {
                String result = HttpUtils.get(url);
                FileUtils.writeFile(context.openFileOutput(NET_HOST_FILE, Context.MODE_PRIVATE), result);
                int recordCount;
                try (InputStream input = context.openFileInput(NET_HOST_FILE)) {
                    recordCount = DnsChange.handle_hosts(input);
                }
                int finalRecordCount = recordCount;
                mainHandler.post(() -> {
                    dialog.dismiss();
                    Toast.makeText(context,
                            getString(R.string.down_success, finalRecordCount),
                            Toast.LENGTH_LONG).show();
                });
            } catch (Exception e) {
                LogUtils.e(TAG, "Hosts download failed", e);
                mainHandler.post(() -> {
                    dialog.dismiss();
                    Toast.makeText(context, R.string.down_error, Toast.LENGTH_LONG).show();
                });
            }
        }, "hosts-download").start();
    }

    private void updateSummaries(PreferenceGroup group, SharedPreferences preferences) {
        for (int i = 0; i < group.getPreferenceCount(); i++) {
            Preference preference = group.getPreference(i);
            if (preference instanceof PreferenceCategory) {
                updateSummaries((PreferenceCategory) preference, preferences);
            }
            if (!(preference instanceof CheckBoxPreference)) {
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

    private boolean isUrl(String value) {
        Uri uri = Uri.parse(value);
        String scheme = uri.getScheme();
        return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                && uri.getHost() != null && !uri.getHost().isEmpty();
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences preferences, String key) {
        Preference preference = findPreference(key);
        if (preference != null && !(preference instanceof CheckBoxPreference)) {
            setPreferenceSummary(preference, preferences.getString(key, ""));
        }
    }

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        inflater.getContext().setTheme(R.style.AppPreferenceSettingsFragmentTheme);
        return super.onCreateView(inflater, container, savedInstanceState);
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
