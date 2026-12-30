package com.github.xfalcon.vhosts;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.github.xfalcon.vhosts.core.AppScopeConfig;
import com.github.xfalcon.vhosts.data.VhostsSettings;
import com.github.xfalcon.vhosts.util.AppExecutors;
import com.github.xfalcon.vhosts.util.UiUtils;
import com.github.xfalcon.vhosts.vservice.VhostsService;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class AppScopeActivity extends AppCompatActivity {
    private RadioGroup modeGroup;
    private ListView listView;
    private ProgressBar progress;
    private TextView loadingText;
    private final List<AppScopeConfig.AppEntry> appEntries = new ArrayList<>();
    private ArrayAdapter<String> adapter;
    private AppScopeConfig previousConfig;
    private boolean loaded;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_app_scope);
        UiUtils.applySystemBarInsets(this, findViewById(R.id.app_scope_root));
        MaterialToolbar toolbar = findViewById(R.id.toolbar_app_scope);
        toolbar.setNavigationOnClickListener(v -> finish());
        modeGroup = findViewById(R.id.group_app_scope);
        listView = findViewById(R.id.list_app_scope);
        progress = findViewById(R.id.progress_app_scope);
        loadingText = findViewById(R.id.text_app_scope_loading);
        previousConfig = VhostsSettings.getAppScope(this);
        adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_list_item_multiple_choice, new ArrayList<>());
        listView.setAdapter(adapter);
        listView.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
        findViewById(R.id.button_app_scope_save).setOnClickListener(v -> saveScope());
        loadApps();
    }

    private void loadApps() {
        progress.setVisibility(View.VISIBLE);
        loadingText.setVisibility(View.VISIBLE);
        final AppScopeConfig config = previousConfig;
        AppExecutors.io().execute(() -> {
            PackageManager pm = getPackageManager();
            Map<String, AppScopeConfig.AppEntry> entries = new LinkedHashMap<>();
            Intent launcher = new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> resolved = pm.queryIntentActivities(launcher, 0);
            for (ResolveInfo info : resolved) {
                if (info.activityInfo == null || info.activityInfo.applicationInfo == null) {
                    continue;
                }
                String pkg = info.activityInfo.applicationInfo.packageName;
                CharSequence label = info.activityInfo.applicationInfo.loadLabel(pm);
                entries.put(pkg, new AppScopeConfig.AppEntry(pkg,
                        label == null ? pkg : label.toString()));
            }
            for (AppScopeConfig.AppEntry entry : config.getEntries()) {
                if (!entries.containsKey(entry.packageName)) {
                    String label = entry.label;
                    try {
                        CharSequence loaded = pm.getApplicationInfo(
                                entry.packageName, 0).loadLabel(pm);
                        if (loaded != null) {
                            label = loaded.toString();
                        }
                    } catch (PackageManager.NameNotFoundException ignored) {
                        // Keep stored package name/label for visibility.
                    }
                    entries.put(entry.packageName,
                            new AppScopeConfig.AppEntry(entry.packageName, label));
                }
            }
            List<AppScopeConfig.AppEntry> list = new ArrayList<>(entries.values());
            Collections.sort(list, new Comparator<AppScopeConfig.AppEntry>() {
                @Override
                public int compare(AppScopeConfig.AppEntry a, AppScopeConfig.AppEntry b) {
                    return a.label.compareToIgnoreCase(b.label);
                }
            });
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                appEntries.clear();
                appEntries.addAll(list);
                adapter.clear();
                for (AppScopeConfig.AppEntry entry : appEntries) {
                    adapter.add(entry.label + "\n" + entry.packageName);
                }
                adapter.notifyDataSetChanged();
                Set<String> selected = new HashSet<>(config.packageNames());
                for (int i = 0; i < appEntries.size(); i++) {
                    if (selected.contains(appEntries.get(i).packageName)) {
                        listView.setItemChecked(i, true);
                    }
                }
                if (config.getMode() == AppScopeConfig.Mode.SELECTED) {
                    modeGroup.check(R.id.radio_scope_selected);
                } else if (config.getMode() == AppScopeConfig.Mode.EXCLUDED) {
                    modeGroup.check(R.id.radio_scope_excluded);
                } else {
                    modeGroup.check(R.id.radio_scope_all);
                }
                progress.setVisibility(View.GONE);
                loadingText.setVisibility(View.GONE);
                loaded = true;
            });
        });
    }

    private void saveScope() {
        if (!loaded) {
            return;
        }
        List<AppScopeConfig.AppEntry> selected = new ArrayList<>();
        android.util.SparseBooleanArray checked = listView.getCheckedItemPositions();
        for (int i = 0; i < checked.size(); i++) {
            if (checked.valueAt(i) && checked.keyAt(i) >= 0
                    && checked.keyAt(i) < appEntries.size()) {
                selected.add(appEntries.get(checked.keyAt(i)));
            }
        }
        AppScopeConfig.Mode mode;
        int checkedMode = modeGroup.getCheckedRadioButtonId();
        if (checkedMode == R.id.radio_scope_selected) {
            mode = AppScopeConfig.Mode.SELECTED;
        } else if (checkedMode == R.id.radio_scope_excluded) {
            mode = AppScopeConfig.Mode.EXCLUDED;
        } else {
            mode = AppScopeConfig.Mode.ALL;
        }
        final AppScopeConfig config = new AppScopeConfig(mode, selected);
        if (mode == AppScopeConfig.Mode.SELECTED && selected.isEmpty()) {
            Toast.makeText(this, R.string.app_scope_selected_empty,
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (mode == AppScopeConfig.Mode.EXCLUDED && selected.isEmpty()
                && !previousConfig.getEntries().isEmpty()) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.app_scope_excluded_empty_title)
                    .setMessage(R.string.app_scope_excluded_empty_message)
                    .setPositiveButton(R.string.app_scope_excluded_empty_confirm,
                            (dialog, which) -> persistAndRebuild(config))
                    .setNegativeButton(R.string.cancel, null)
                    .show();
            return;
        }
        persistAndRebuild(config);
    }

    private void persistAndRebuild(final AppScopeConfig config) {
        VhostsSettings.saveAppScope(this, config);
        boolean running = VhostsService.isRunning()
                || VhostsService.getStatus().state == com.github.xfalcon.vhosts.core.VpnStatus.State.STARTING;
        if (running) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.app_scope_rebuild_title)
                    .setMessage(R.string.app_scope_rebuild_message)
                    .setPositiveButton(R.string.dialog_confirm, (dialog, which) -> {
                        VhostsService.rebuildIfRunning(getApplicationContext());
                        finish();
                    })
                    .setNegativeButton(R.string.cancel, (dialog, which) -> finish())
                    .show();
        } else {
            finish();
        }
    }
}
