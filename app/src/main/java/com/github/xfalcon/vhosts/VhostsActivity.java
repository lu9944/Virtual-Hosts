package com.github.xfalcon.vhosts;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.MenuItem;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.github.xfalcon.vhosts.data.HostRule;
import com.github.xfalcon.vhosts.data.HostRuleValidator;
import com.github.xfalcon.vhosts.data.HostsDatabase;
import com.github.xfalcon.vhosts.util.LogUtils;
import com.github.xfalcon.vhosts.util.UiUtils;
import com.github.xfalcon.vhosts.vservice.VhostsService;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.google.firebase.analytics.FirebaseAnalytics;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class VhostsActivity extends AppCompatActivity {
    public static final String EXTRA_START_VPN = "com.github.xfalcon.vhosts.extra.START_VPN";
    public static final String EXTRA_TOGGLE_VPN = "com.github.xfalcon.vhosts.extra.TOGGLE_VPN";
    private static final String TAG = VhostsActivity.class.getSimpleName();

    private View rootView;
    private MaterialCardView statusCard;
    private FrameLayout statusIconContainer;
    private ImageView statusIcon;
    private TextView vpnStatusText;
    private TextView vpnSummaryText;
    private TextView ruleCountText;
    private TextView emptyTitle;
    private TextView emptySubtitle;
    private MaterialSwitch vpnSwitch;
    private RecyclerView recyclerView;
    private HostRuleAdapter adapter;
    private View emptyState;
    private MaterialButton emptyAddButton;
    private TextInputEditText searchInput;
    private ExtendedFloatingActionButton addFab;

    private HostsDatabase database;
    private final List<HostRule> allRules = new ArrayList<>();
    private boolean updatingUi;
    private boolean receiverRegistered;

    private final ActivityResultLauncher<Intent> vpnPermissionLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == Activity.RESULT_OK) {
                    requestNotificationPermissionAndStart();
                } else {
                    updateVpnUi(false);
                }
            }
    );
    private final ActivityResultLauncher<String> notificationPermissionLauncher = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(), granted -> startVpnService()
    );

    private final BroadcastReceiver vpnStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (VhostsService.BROADCAST_VPN_STATE.equals(intent.getAction())) {
                updateVpnUi(intent.getBooleanExtra(VhostsService.EXTRA_RUNNING, false));
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_vhosts);
        rootView = findViewById(R.id.activity_main);
        UiUtils.applySystemBarInsets(this, rootView);
        LogUtils.context = getApplicationContext();
        FirebaseAnalytics.getInstance(this);
        database = HostsDatabase.getInstance(this);

        bindViews();
        setupToolbar();
        setupRuleList();
        setupActions();
        handleLaunchIntent(getIntent());
    }

    private void bindViews() {
        statusCard = findViewById(R.id.card_status);
        statusIconContainer = findViewById(R.id.status_icon_container);
        statusIcon = findViewById(R.id.status_icon);
        vpnStatusText = findViewById(R.id.text_vpn_status);
        vpnSummaryText = findViewById(R.id.text_vpn_summary);
        ruleCountText = findViewById(R.id.text_rule_count);
        emptyTitle = findViewById(R.id.text_empty_title);
        emptySubtitle = findViewById(R.id.text_empty_subtitle);
        vpnSwitch = findViewById(R.id.switch_vpn);
        recyclerView = findViewById(R.id.recycler_hosts);
        emptyState = findViewById(R.id.layout_empty);
        emptyAddButton = findViewById(R.id.button_empty_add);
        searchInput = findViewById(R.id.input_search);
        addFab = findViewById(R.id.fab_add);
    }

    private void setupToolbar() {
        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setOnMenuItemClickListener(this::handleToolbarMenu);
    }

    private void setupRuleList() {
        adapter = new HostRuleAdapter(new HostRuleAdapter.Listener() {
            @Override
            public void onRuleClick(HostRule rule) {
                showRuleDialog(rule);
            }

            @Override
            public void onRuleEnabledChanged(HostRule rule, boolean enabled) {
                setRuleEnabled(rule, enabled);
            }
        });
        recyclerView.setLayoutManager(new LinearLayoutManager(this));
        recyclerView.setAdapter(adapter);
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                applyFilter();
            }
        });
    }

    private void setupActions() {
        vpnSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (updatingUi) {
                return;
            }
            if (isChecked) {
                if (!hasEnabledRules()) {
                    resetVpnSwitch();
                    showNoRulesDialog();
                } else {
                    startVpn();
                }
            } else {
                shutdownVpn();
            }
        });
        addFab.setOnClickListener(view -> showRuleDialog(null));
        emptyAddButton.setOnClickListener(view -> showRuleDialog(null));
    }

    private boolean handleToolbarMenu(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_settings) {
            startActivity(new Intent(this, SettingsActivity.class));
            return true;
        }
        return false;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleLaunchIntent(intent);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (!receiverRegistered) {
            ContextCompat.registerReceiver(
                    this,
                    vpnStateReceiver,
                    new IntentFilter(VhostsService.BROADCAST_VPN_STATE),
                    ContextCompat.RECEIVER_NOT_EXPORTED
            );
            receiverRegistered = true;
        }
        loadRules();
        updateVpnUi(VhostsService.isRunning());
    }

    @Override
    protected void onStop() {
        if (receiverRegistered) {
            unregisterReceiver(vpnStateReceiver);
            receiverRegistered = false;
        }
        super.onStop();
    }

    private void handleLaunchIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        boolean start = intent.getBooleanExtra(EXTRA_START_VPN, false);
        boolean toggle = intent.getBooleanExtra(EXTRA_TOGGLE_VPN, false);
        intent.removeExtra(EXTRA_START_VPN);
        intent.removeExtra(EXTRA_TOGGLE_VPN);
        Uri uri = intent.getData();
        if (uri != null) {
            start |= "on".equals(uri.toString());
            if ("off".equals(uri.toString())) {
                shutdownVpn();
                return;
            }
        }
        if (toggle && VhostsService.isRunning()) {
            shutdownVpn();
        } else if (start || toggle) {
            if (!hasEnabledRules()) {
                showNoRulesDialog();
            } else {
                startVpn();
            }
        }
    }

    private boolean hasEnabledRules() {
        return database.getEnabledCount() > 0;
    }

    private void loadRules() {
        allRules.clear();
        allRules.addAll(database.getAllHosts());
        applyFilter();
        updateSummary();
    }

    private void applyFilter() {
        String query = searchInput.getText() == null
                ? ""
                : searchInput.getText().toString().trim().toLowerCase(Locale.ROOT);
        List<HostRule> filtered = new ArrayList<>();
        for (HostRule rule : allRules) {
            if (query.isEmpty()
                    || rule.getDomain().toLowerCase(Locale.ROOT).contains(query)
                    || rule.getIp().toLowerCase(Locale.ROOT).contains(query)) {
                filtered.add(rule);
            }
        }
        adapter.submitList(filtered);
        ruleCountText.setText(getString(R.string.rule_count, allRules.size()));

        if (filtered.isEmpty()) {
            recyclerView.setVisibility(View.GONE);
            emptyState.setVisibility(View.VISIBLE);
            if (!allRules.isEmpty() && !query.isEmpty()) {
                emptyTitle.setText(R.string.empty_search_title);
                emptySubtitle.setText(R.string.empty_search_subtitle);
                emptyAddButton.setVisibility(View.GONE);
            } else {
                emptyTitle.setText(R.string.empty_title);
                emptySubtitle.setText(R.string.empty_subtitle);
                emptyAddButton.setVisibility(View.VISIBLE);
            }
        } else {
            recyclerView.setVisibility(View.VISIBLE);
            emptyState.setVisibility(View.GONE);
        }
    }

    private void updateSummary() {
        int total = allRules.size();
        int enabled = 0;
        for (HostRule rule : allRules) {
            if (rule.isEnabled()) {
                enabled++;
            }
        }
        if (total == 0) {
            vpnSummaryText.setText(R.string.vpn_summary_empty);
        } else if (enabled == 0) {
            vpnSummaryText.setText(getString(R.string.vpn_summary_no_enabled, total));
        } else {
            vpnSummaryText.setText(getString(R.string.vpn_summary_enabled, enabled, total));
        }
    }

    private void updateVpnUi(boolean running) {
        if (vpnSwitch == null) {
            return;
        }
        updatingUi = true;
        vpnSwitch.setChecked(running);
        updatingUi = false;

        vpnStatusText.setText(running ? R.string.vpn_status_running : R.string.vpn_status_stopped);
        int primary = ContextCompat.getColor(this, R.color.primary);
        int outline = ContextCompat.getColor(this, R.color.outline);
        int muted = ContextCompat.getColor(this, R.color.on_surface_variant);
        statusCard.setStrokeColor(running ? primary : outline);
        statusIconContainer.setBackgroundResource(
                running ? R.drawable.bg_circle_primary : R.drawable.bg_circle_muted);
        statusIcon.setImageTintList(ColorStateList.valueOf(running ? primary : muted));
        updateSummary();
        QuickStartWidget.updateAll(this);
    }

    private void resetVpnSwitch() {
        updatingUi = true;
        vpnSwitch.setChecked(false);
        updatingUi = false;
    }

    private void startVpn() {
        Intent permissionIntent = VpnService.prepare(this);
        if (permissionIntent != null) {
            vpnPermissionLauncher.launch(permissionIntent);
        } else {
            requestNotificationPermissionAndStart();
        }
    }

    private void requestNotificationPermissionAndStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
        } else {
            startVpnService();
        }
    }

    private void startVpnService() {
        boolean started = VhostsService.startVService(this);
        updateVpnUi(started || VhostsService.isRunning());
    }

    private void shutdownVpn() {
        VhostsService.stopVService(this);
        updateVpnUi(false);
    }

    private void showNoRulesDialog() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.no_rules_dialog_title)
                .setMessage(R.string.no_rules_dialog_message)
                .setPositiveButton(R.string.no_rules_dialog_add, (dialog, which) -> showRuleDialog(null))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void showRuleDialog(@Nullable HostRule existing) {
        View content = getLayoutInflater().inflate(R.layout.dialog_host_rule, null);
        TextInputLayout domainLayout = content.findViewById(R.id.layout_domain);
        TextInputLayout ipLayout = content.findViewById(R.id.layout_ip);
        TextInputEditText domainInput = content.findViewById(R.id.input_domain);
        TextInputEditText ipInput = content.findViewById(R.id.input_ip);
        MaterialSwitch enabledSwitch = content.findViewById(R.id.switch_rule_enabled);

        if (existing != null) {
            domainInput.setText(existing.getDomain());
            ipInput.setText(existing.getIp());
            enabledSwitch.setChecked(existing.isEnabled());
        }

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(existing == null ? R.string.add_rule : R.string.edit_rule)
                .setView(content)
                .setPositiveButton(R.string.save, null)
                .setNegativeButton(R.string.cancel, null);
        if (existing != null) {
            builder.setNeutralButton(R.string.delete, null);
        }
        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                domainLayout.setError(null);
                ipLayout.setError(null);

                String rawDomain = textOf(domainInput);
                if (rawDomain.isEmpty()) {
                    domainLayout.setError(getString(R.string.domain_required));
                    domainInput.requestFocus();
                    return;
                }
                String domain = HostRuleValidator.normalizeDomain(rawDomain);
                if (domain == null) {
                    domainLayout.setError(getString(R.string.domain_invalid));
                    domainInput.requestFocus();
                    return;
                }
                HostRule duplicate = database.findByDomain(domain);
                if (duplicate != null && (existing == null || duplicate.getId() != existing.getId())) {
                    domainLayout.setError(getString(R.string.domain_duplicate));
                    domainInput.requestFocus();
                    return;
                }

                String rawIp = textOf(ipInput);
                if (rawIp.isEmpty()) {
                    ipLayout.setError(getString(R.string.ip_required));
                    ipInput.requestFocus();
                    return;
                }
                String ip = HostRuleValidator.normalizeIp(rawIp);
                if (ip == null) {
                    ipLayout.setError(getString(R.string.ip_invalid));
                    ipInput.requestFocus();
                    return;
                }

                boolean enabled = enabledSwitch.isChecked();
                if (existing == null) {
                    database.insertHost(new HostRule(domain, ip, enabled));
                } else {
                    database.updateHost(new HostRule(
                            existing.getId(), domain, ip, enabled,
                            existing.getCreatedAt(), existing.getUpdatedAt()));
                }
                dialog.dismiss();
                loadRules();
                updateVpnUi(VhostsService.isRunning());
                VhostsService.reloadHostsIfRunning(this);
                Toast.makeText(this, R.string.rule_saved, Toast.LENGTH_SHORT).show();
            });

            if (existing != null) {
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
                        .setTextColor(ContextCompat.getColor(this, R.color.error));
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                    dialog.dismiss();
                    deleteRule(existing);
                });
            }
        });
        dialog.show();
    }

    private String textOf(TextView view) {
        CharSequence text = view.getText();
        return text == null ? "" : text.toString().trim();
    }

    private void setRuleEnabled(HostRule rule, boolean enabled) {
        database.setEnabled(rule.getId(), enabled);
        loadRules();
        updateVpnUi(VhostsService.isRunning());
        VhostsService.reloadHostsIfRunning(this);
    }

    private void deleteRule(HostRule rule) {
        database.deleteHost(rule.getId());
        loadRules();
        updateVpnUi(VhostsService.isRunning());
        VhostsService.reloadHostsIfRunning(this);
        Snackbar.make(rootView, R.string.rule_deleted, Snackbar.LENGTH_LONG)
                .setAnchorView(addFab)
                .setAction(R.string.undo, view -> {
                    database.insertHost(new HostRule(rule.getDomain(), rule.getIp(), rule.isEnabled()));
                    loadRules();
                    updateVpnUi(VhostsService.isRunning());
                    VhostsService.reloadHostsIfRunning(this);
                })
                .show();
    }
}
