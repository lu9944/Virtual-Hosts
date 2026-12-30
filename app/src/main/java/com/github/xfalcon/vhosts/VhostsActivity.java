package com.github.xfalcon.vhosts;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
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
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.github.xfalcon.vhosts.core.BackupCodec;
import com.github.xfalcon.vhosts.core.HostsTextCodec;
import com.github.xfalcon.vhosts.core.RuleResolver;
import com.github.xfalcon.vhosts.core.RuleSnapshot;
import com.github.xfalcon.vhosts.core.VpnStatus;
import com.github.xfalcon.vhosts.data.HostRule;
import com.github.xfalcon.vhosts.data.HostRuleValidator;
import com.github.xfalcon.vhosts.data.MissingPolicy;
import com.github.xfalcon.vhosts.data.RuleAddress;
import com.github.xfalcon.vhosts.data.RuleKind;
import com.github.xfalcon.vhosts.data.RuleRepository;
import com.github.xfalcon.vhosts.util.AppExecutors;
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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class VhostsActivity extends AppCompatActivity {
    private static final int PAGE_SIZE = 100;
    private static final int MAX_IMPORT_BYTES = 5 * 1024 * 1024;

    private View rootView;
    private MaterialCardView statusCard;
    private FrameLayout statusIconContainer;
    private ImageView statusIcon;
    private TextView vpnStatusText;
    private TextView vpnSummaryText;
    private TextView vpnDetailText;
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
    private View batchBar;
    private TextView batchCountText;

    private RuleRepository repository;
    private final List<HostRule> currentRules = new ArrayList<>();
    private final Map<Long, HostRule> loadedRuleMap = new HashMap<>();
    private final Set<Long> selectedIds = new HashSet<>();
    private boolean updatingUi;
    private boolean receiverRegistered;
    private boolean selectionMode;
    private boolean destroyed;
    private int totalCount;
    private int enabledCount;
    private int filteredCount;
    private long savedRevision = -1L;
    private String filterQuery = "";
    private int loadGeneration;
    private boolean loadingMore;
    private boolean preparingPermission;

    private String pendingExportContent;
    private String pendingExportName;
    private boolean pendingExportJson;
    private String pendingHostsExport;

    private final android.os.Handler uiHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable searchRunnable = () -> {
        String query = searchInput.getText() == null ? "" : searchInput.getText().toString().trim();
        if (!query.equals(filterQuery)) {
            filterQuery = query;
            exitSelectionMode();
            reloadFromStart();
        }
    };

    private final ActivityResultLauncher<Intent> vpnPermissionLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                preparingPermission = false;
                if (result.getResultCode() == Activity.RESULT_OK) {
                    requestNotificationPermissionAndStart();
                } else {
                    updateVpnUi();
                }
            }
    );
    private final ActivityResultLauncher<String> notificationPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(),
                    granted -> {
                        if (!granted) {
                            Toast.makeText(this, R.string.notification_permission_denied,
                                    Toast.LENGTH_LONG).show();
                        }
                        startVpnService();
                    });
    private final ActivityResultLauncher<String> exportBackupLauncher =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("application/json"),
                    uri -> {
                        if (uri != null && pendingExportContent != null) {
                            writePendingExport(uri);
                        }
                    });
    private final ActivityResultLauncher<String> exportHostsLauncher =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("text/plain"),
                    uri -> {
                        if (uri != null && pendingHostsExport != null) {
                            writePendingHostsExport(uri);
                        }
                    });
    private final ActivityResultLauncher<String[]> openBackupLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) {
                    readBackupUri(uri);
                }
            });
    private final ActivityResultLauncher<String[]> openHostsLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) {
                    readHostsUri(uri);
                }
            });

    private final BroadcastReceiver vpnStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (VhostsService.BROADCAST_VPN_STATE.equals(intent.getAction())) {
                updateVpnUi();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_vhosts);
        rootView = findViewById(R.id.activity_main);
        UiUtils.applySystemBarInsets(this, rootView);
        LogUtils.init(getApplicationContext());
        repository = RuleRepository.getInstance(this);

        bindViews();
        setupToolbar();
        setupRuleList();
        setupActions();
        // Exported launcher activity intentionally ignores external extras and
        // URI control parameters; VPN control lives in non-exported components.
    }

    private void bindViews() {
        statusCard = findViewById(R.id.card_status);
        statusIconContainer = findViewById(R.id.status_icon_container);
        statusIcon = findViewById(R.id.status_icon);
        vpnStatusText = findViewById(R.id.text_vpn_status);
        vpnSummaryText = findViewById(R.id.text_vpn_summary);
        vpnDetailText = findViewById(R.id.text_vpn_detail);
        ruleCountText = findViewById(R.id.text_rule_count);
        emptyTitle = findViewById(R.id.text_empty_title);
        emptySubtitle = findViewById(R.id.text_empty_subtitle);
        vpnSwitch = findViewById(R.id.switch_vpn);
        recyclerView = findViewById(R.id.recycler_hosts);
        emptyState = findViewById(R.id.layout_empty);
        emptyAddButton = findViewById(R.id.button_empty_add);
        searchInput = findViewById(R.id.input_search);
        addFab = findViewById(R.id.fab_add);
        batchBar = findViewById(R.id.batch_bar);
        batchCountText = findViewById(R.id.text_batch_count);
    }

    private void setupToolbar() {
        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setOnMenuItemClickListener(this::handleToolbarMenu);
    }

    private void setupRuleList() {
        adapter = new HostRuleAdapter(new HostRuleAdapter.Listener() {
            @Override
            public void onRuleClick(HostRule rule) {
                if (selectionMode) {
                    toggleSelection(rule);
                } else {
                    showRuleDialog(rule);
                }
            }

            @Override
            public void onRuleLongClick(HostRule rule) {
                if (!selectionMode) {
                    enterSelectionMode(rule);
                } else {
                    toggleSelection(rule);
                }
            }

            @Override
            public void onRuleEnabledChanged(HostRule rule, boolean enabled) {
                changeRuleEnabled(rule, enabled);
            }
        });
        recyclerView.setLayoutManager(new LinearLayoutManager(this));
        recyclerView.setAdapter(adapter);
        recyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                if (dy <= 0 || loadingMore) {
                    return;
                }
                LinearLayoutManager manager = (LinearLayoutManager) recyclerView.getLayoutManager();
                if (manager != null
                        && manager.findLastVisibleItemPosition() >= currentRules.size() - 10
                        && currentRules.size() < filteredCount) {
                    loadMore();
                }
            }
        });
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                uiHandler.removeCallbacks(searchRunnable);
                uiHandler.postDelayed(searchRunnable, 200);
            }
        });
    }

    private void setupActions() {
        vpnSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (updatingUi) {
                return;
            }
            if (isChecked) {
                ensureEnabledRulesThen(() -> {
                    if (preparingPermission) {
                        updateVpnUi();
                        return;
                    }
                    startVpn();
                });
            } else {
                shutdownVpn();
            }
        });
        addFab.setOnClickListener(view -> showRuleDialog(null));
        emptyAddButton.setOnClickListener(view -> showRuleDialog(null));
        vpnDetailText.setOnClickListener(v -> {
            VpnStatus status = VhostsService.getStatus();
            if (status.state == VpnStatus.State.ERROR) {
                startVpn();
            } else {
                startActivity(new Intent(this, DiagnosticsActivity.class));
            }
        });
        findViewById(R.id.button_batch_enable).setOnClickListener(v -> batchSetEnabled(true));
        findViewById(R.id.button_batch_disable).setOnClickListener(v -> batchSetEnabled(false));
        findViewById(R.id.button_batch_delete).setOnClickListener(v -> batchDelete());
        findViewById(R.id.button_batch_done).setOnClickListener(v -> exitSelectionMode());
    }

    private boolean handleToolbarMenu(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_settings) {
            startActivity(new Intent(this, SettingsActivity.class));
            return true;
        }
        if (id == R.id.action_test_rules) {
            showRuleTestDialog(false);
            return true;
        }
        if (id == R.id.action_test_actual) {
            showRuleTestDialog(true);
            return true;
        }
        if (id == R.id.action_diagnostics) {
            startActivity(new Intent(this, DiagnosticsActivity.class));
            return true;
        }
        if (id == R.id.action_export_backup) {
            exportBackup();
            return true;
        }
        if (id == R.id.action_import_backup) {
            openBackupLauncher.launch(new String[]{"application/json", "text/plain"});
            return true;
        }
        if (id == R.id.action_import_hosts) {
            openHostsLauncher.launch(new String[]{"text/*", "application/octet-stream"});
            return true;
        }
        if (id == R.id.action_import_clipboard) {
            importClipboard();
            return true;
        }
        if (id == R.id.action_export_hosts) {
            exportHosts();
            return true;
        }
        if (id == R.id.action_subscriptions) {
            startActivity(new Intent(this, SubscriptionActivity.class));
            return true;
        }
        if (id == R.id.action_batch) {
            if (selectionMode) {
                exitSelectionMode();
            } else if (!currentRules.isEmpty()) {
                enterSelectionMode(currentRules.get(0));
            }
            return true;
        }
        return false;
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (!receiverRegistered) {
            ContextCompat.registerReceiver(this, vpnStateReceiver,
                    new IntentFilter(VhostsService.BROADCAST_VPN_STATE),
                    ContextCompat.RECEIVER_NOT_EXPORTED);
            receiverRegistered = true;
        }
        reloadFromStart();
        updateVpnUi();
    }

    @Override
    protected void onStop() {
        if (receiverRegistered) {
            unregisterReceiver(vpnStateReceiver);
            receiverRegistered = false;
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        uiHandler.removeCallbacks(searchRunnable);
        super.onDestroy();
    }

    // ---------------------------------------------------------------------
    // Async list loading
    // ---------------------------------------------------------------------

    private void reloadFromStart() {
        final int generation = ++loadGeneration;
        final RuleRepository.RuleFilter filter = new RuleRepository.RuleFilter(
                HostRule.DEFAULT_PROFILE_ID, filterQuery, null, null);
        AppExecutors.io().execute(() -> {
            try {
                RuleRepository.RulePage page = repository.queryRulesPage(filter, PAGE_SIZE, 0);
                long revision = repository.getRevision();
                runOnUi(() -> {
                    if (destroyed || generation != loadGeneration) {
                        return;
                    }
                    currentRules.clear();
                    loadedRuleMap.clear();
                    currentRules.addAll(page.rules);
                    for (HostRule rule : page.rules) {
                        loadedRuleMap.put(rule.getId(), rule);
                    }
                    totalCount = page.totalCount;
                    enabledCount = page.enabledCount;
                    filteredCount = page.filteredCount;
                    savedRevision = revision;
                    adapter.submitList(new ArrayList<>(currentRules));
                    updateListLabels();
                    updateEmptyState();
                    updateVpnUi();
                });
            } catch (RuntimeException e) {
                LogUtils.e(TAG(), "Failed to load rules");
                runOnUi(() -> {
                    if (!destroyed && generation == loadGeneration) {
                        Toast.makeText(this, R.string.backup_import_failed,
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void loadMore() {
        if (loadingMore) {
            return;
        }
        final int generation = loadGeneration;
        final int offset = currentRules.size();
        loadingMore = true;
        final RuleRepository.RuleFilter filter = new RuleRepository.RuleFilter(
                HostRule.DEFAULT_PROFILE_ID, filterQuery, null, null);
        AppExecutors.io().execute(() -> {
            try {
                RuleRepository.RulePage page = repository.queryRulesPage(filter, PAGE_SIZE, offset);
                runOnUi(() -> {
                    loadingMore = false;
                    if (destroyed || generation != loadGeneration) {
                        return;
                    }
                    List<HostRule> merged = new ArrayList<>(currentRules);
                    for (HostRule rule : page.rules) {
                        if (!loadedRuleMap.containsKey(rule.getId())) {
                            loadedRuleMap.put(rule.getId(), rule);
                            merged.add(rule);
                        }
                    }
                    currentRules.clear();
                    currentRules.addAll(merged);
                    totalCount = page.totalCount;
                    enabledCount = page.enabledCount;
                    filteredCount = page.filteredCount;
                    adapter.submitList(new ArrayList<>(currentRules));
                    updateListLabels();
                    if (selectionMode) {
                        adapter.setSelectedIds(selectedIds);
                    }
                });
            } catch (RuntimeException e) {
                loadingMore = false;
                LogUtils.e(TAG(), "Failed to load more rules");
            }
        });
    }

    private void updateListLabels() {
        ruleCountText.setText(getString(R.string.rule_count_summary,
                totalCount, enabledCount, filteredCount));
    }

    private void updateEmptyState() {
        if (filteredCount == 0) {
            recyclerView.setVisibility(View.GONE);
            emptyState.setVisibility(View.VISIBLE);
            if (totalCount > 0 && !filterQuery.isEmpty()) {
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

    private void runOnUi(Runnable action) {
        if (destroyed) {
            return;
        }
        runOnUiThread(() -> {
            if (!destroyed) {
                action.run();
            }
        });
    }

    private static String TAG() {
        return "VhostsActivity";
    }

    // ---------------------------------------------------------------------
    // VPN status and control
    // ---------------------------------------------------------------------

    private void updateVpnUi() {
        if (vpnSwitch == null) {
            return;
        }
        VpnStatus status = VhostsService.getStatus();
        boolean checked = status.state == VpnStatus.State.RUNNING
                || status.state == VpnStatus.State.STARTING
                || status.state == VpnStatus.State.PREPARING
                || preparingPermission;
        updatingUi = true;
        vpnSwitch.setChecked(checked);
        updatingUi = false;

        int primary = ContextCompat.getColor(this, R.color.primary);
        int outline = ContextCompat.getColor(this, R.color.outline);
        int muted = ContextCompat.getColor(this, R.color.on_surface_variant);
        int errorColor = ContextCompat.getColor(this, R.color.error);
        int accent;
        String stateText;
        switch (status.state) {
            case PREPARING:
                stateText = getString(R.string.vpn_status_preparing);
                accent = primary;
                break;
            case STARTING:
                stateText = getString(R.string.vpn_status_starting);
                accent = primary;
                break;
            case RUNNING:
                stateText = getString(R.string.vpn_status_running);
                accent = primary;
                break;
            case STOPPING:
                stateText = getString(R.string.vpn_status_stopping);
                accent = outline;
                break;
            case ERROR:
                stateText = getString(R.string.vpn_status_error);
                accent = errorColor;
                break;
            default:
                stateText = getString(R.string.vpn_status_stopped);
                accent = outline;
                break;
        }
        if (preparingPermission) {
            stateText = getString(R.string.vpn_status_preparing);
            accent = primary;
        }
        vpnStatusText.setText(stateText);
        if (status.state == VpnStatus.State.RUNNING) {
            vpnSummaryText.setText(getString(R.string.vpn_running_summary,
                    status.enabledRuleCount, status.appliedRevision,
                    Math.max(status.savedRevision, savedRevision)));
            StringBuilder detail = new StringBuilder();
            if (!status.networkDescription.isEmpty()) {
                detail.append(status.networkDescription);
            }
            if (!status.upstreamDescription.isEmpty()) {
                if (detail.length() > 0) {
                    detail.append(" · ");
                }
                detail.append(status.upstreamDescription);
            }
            if (!status.retryStatus.isEmpty()) {
                if (detail.length() > 0) {
                    detail.append(" · ");
                }
                detail.append(status.retryStatus);
            }
            if (status.canRetry) {
                if (detail.length() > 0) {
                    detail.append(" · ");
                }
                detail.append(getString(R.string.reload_retry_available));
            }
            vpnDetailText.setText(detail.length() == 0
                    ? status.appScopeDescription : detail.toString());
        } else if (status.state == VpnStatus.State.ERROR) {
            vpnSummaryText.setText(status.message);
            vpnDetailText.setText(getString(R.string.vpn_detail_error_tap));
        } else if (status.state == VpnStatus.State.STARTING
                || status.state == VpnStatus.State.PREPARING
                || status.state == VpnStatus.State.STOPPING) {
            vpnSummaryText.setText(status.message);
            vpnDetailText.setText(getString(R.string.vpn_detail_stopped));
        } else {
            long saved = Math.max(savedRevision, status.savedRevision);
            vpnSummaryText.setText(saved >= 0
                    ? getString(R.string.vpn_stopped_saved, saved)
                    : getString(R.string.vpn_summary_empty));
            if (!status.message.isEmpty()) {
                vpnDetailText.setText(status.message);
            } else {
                vpnDetailText.setText(R.string.vpn_detail_stopped);
            }
        }
        statusCard.setStrokeColor(accent);
        statusIconContainer.setBackgroundResource(
                status.state == VpnStatus.State.RUNNING
                        ? R.drawable.bg_circle_primary : R.drawable.bg_circle_muted);
        statusIcon.setImageTintList(ColorStateList.valueOf(
                status.state == VpnStatus.State.RUNNING ? primary
                        : status.state == VpnStatus.State.ERROR ? errorColor : muted));
        QuickStartWidget.updateAll(this);
    }

    private void ensureEnabledRulesThen(Runnable action) {
        if (enabledCount > 0) {
            action.run();
            return;
        }
        AppExecutors.io().execute(() -> {
            int count;
            try {
                count = repository.queryRulesPage(new RuleRepository.RuleFilter(
                        HostRule.DEFAULT_PROFILE_ID, "", true, null), 1, 0).filteredCount;
            } catch (RuntimeException e) {
                count = 0;
            }
            final int result = count;
            runOnUi(() -> {
                if (result > 0) {
                    enabledCount = result;
                    action.run();
                } else {
                    updateVpnUi();
                    showNoRulesDialog();
                }
            });
        });
    }

    private void startVpn() {
        preparingPermission = true;
        updateVpnUi();
        Intent permissionIntent = VpnService.prepare(this);
        if (permissionIntent != null) {
            vpnPermissionLauncher.launch(permissionIntent);
        } else {
            preparingPermission = false;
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
        if (!started) {
            Toast.makeText(this, R.string.permission_error, Toast.LENGTH_SHORT).show();
        }
        updateVpnUi();
        uiHandler.postDelayed(this::updateVpnUi, 250);
    }

    private void shutdownVpn() {
        VhostsService.stopVService(this);
        updateVpnUi();
        uiHandler.postDelayed(this::updateVpnUi, 250);
    }

    private void showNoRulesDialog() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.no_rules_dialog_title)
                .setMessage(R.string.no_rules_dialog_message)
                .setPositiveButton(R.string.no_rules_dialog_add,
                        (dialog, which) -> showRuleDialog(null))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    // ---------------------------------------------------------------------
    // Rule editing, toggle, delete, undo
    // ---------------------------------------------------------------------

    private void showRuleDialog(@Nullable HostRule existing) {
        View content = getLayoutInflater().inflate(R.layout.dialog_host_rule, null);
        TextInputLayout domainLayout = content.findViewById(R.id.layout_domain);
        TextInputLayout ipLayout = content.findViewById(R.id.layout_addresses);
        TextInputLayout ttlLayout = content.findViewById(R.id.layout_ttl);
        TextInputEditText domainInput = content.findViewById(R.id.input_domain);
        TextInputEditText addressesInput = content.findViewById(R.id.input_addresses);
        TextInputEditText ttlInput = content.findViewById(R.id.input_ttl);
        RadioGroup kindGroup = content.findViewById(R.id.group_kind);
        RadioGroup missingGroup = content.findViewById(R.id.group_missing);
        MaterialSwitch enabledSwitch = content.findViewById(R.id.switch_rule_enabled);

        if (existing != null) {
            domainInput.setText(existing.getDomain());
            StringBuilder addresses = new StringBuilder();
            for (RuleAddress address : existing.getAddresses()) {
                if (addresses.length() > 0) {
                    addresses.append('\n');
                }
                addresses.append(address.getAddress());
            }
            addressesInput.setText(addresses.toString());
            ttlInput.setText(String.valueOf(existing.getTtlSec()));
            enabledSwitch.setChecked(existing.isEnabled());
            if (existing.getKind() == RuleKind.SUBDOMAINS) {
                kindGroup.check(R.id.radio_subdomains);
            } else if (existing.getKind() == RuleKind.SUFFIX) {
                kindGroup.check(R.id.radio_suffix);
            } else {
                kindGroup.check(R.id.radio_exact);
            }
            if (existing.getMissingPolicy() == MissingPolicy.LOCAL_ONLY) {
                missingGroup.check(R.id.radio_local_only);
            } else {
                missingGroup.check(R.id.radio_forward);
            }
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
                ttlLayout.setError(null);
                String rawDomain = textOf(domainInput);
                if (rawDomain.isEmpty()) {
                    domainLayout.setError(getString(R.string.domain_required));
                    domainInput.requestFocus();
                    return;
                }
                RuleKind selectedKind = selectedKind(kindGroup);
                HostRuleValidator.DomainResult normalized =
                        HostRuleValidator.normalizeDomain(rawDomain, selectedKind);
                if (normalized == null) {
                    boolean prefix = (rawDomain.startsWith("*.") || rawDomain.startsWith("."))
                            && ((rawDomain.startsWith("*.")
                            && selectedKind != RuleKind.SUBDOMAINS)
                            || (rawDomain.startsWith(".")
                            && selectedKind != RuleKind.SUFFIX));
                    domainLayout.setError(getString(prefix
                            ? R.string.domain_prefix_conflict : R.string.domain_invalid));
                    domainInput.requestFocus();
                    return;
                }
                String rawAddresses = textOf(addressesInput);
                List<RuleAddress> addresses = new ArrayList<>();
                if (rawAddresses.isEmpty()) {
                    ipLayout.setError(getString(R.string.addresses_required));
                    addressesInput.requestFocus();
                    return;
                }
                String[] tokens = rawAddresses.split("[\\s,;]+");
                for (String token : tokens) {
                    if (token.trim().isEmpty()) {
                        continue;
                    }
                    String normalizedIp = HostRuleValidator.normalizeIp(token);
                    if (normalizedIp == null) {
                        ipLayout.setError(getString(R.string.ip_invalid));
                        addressesInput.requestFocus();
                        return;
                    }
                    addresses.add(new RuleAddress(
                            HostRuleValidator.rrtypeForIp(normalizedIp), normalizedIp));
                }
                if (addresses.isEmpty()) {
                    ipLayout.setError(getString(R.string.addresses_required));
                    addressesInput.requestFocus();
                    return;
                }
                int ttl = HostRuleValidator.parseTtl(textOf(ttlInput));
                if (ttl < 0) {
                    ttlLayout.setError(getString(R.string.ttl_invalid));
                    ttlInput.requestFocus();
                    return;
                }
                MissingPolicy policy = missingGroup.getCheckedRadioButtonId()
                        == R.id.radio_local_only
                        ? MissingPolicy.LOCAL_ONLY : MissingPolicy.FORWARD;
                boolean enabled = enabledSwitch.isChecked();
                long now = System.currentTimeMillis();
                HostRule ruleToSave;
                if (existing == null) {
                    ruleToSave = new HostRule(0L, HostRule.DEFAULT_PROFILE_ID,
                            normalized.nameAscii, normalized.kind, enabled, ttl, policy,
                            now, now, addresses, "MANUAL", null);
                } else {
                    ruleToSave = new HostRule(existing.getId(), existing.getProfileId(),
                            normalized.nameAscii, normalized.kind, enabled, ttl, policy,
                            existing.getCreatedAt(), now, addresses,
                            existing.getSource(), existing.getSubscriptionId());
                }
                saveRuleAsync(ruleToSave, existing == null, dialog, domainLayout, domainInput);
            });
            if (existing != null) {
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
                        .setTextColor(ContextCompat.getColor(this, R.color.error));
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                    dialog.dismiss();
                    deleteRuleWithUndo(existing);
                });
            }
        });
        dialog.show();
    }

    private RuleKind selectedKind(RadioGroup group) {
        int id = group.getCheckedRadioButtonId();
        if (id == R.id.radio_subdomains) {
            return RuleKind.SUBDOMAINS;
        }
        if (id == R.id.radio_suffix) {
            return RuleKind.SUFFIX;
        }
        return RuleKind.EXACT;
    }

    private String textOf(TextView view) {
        CharSequence text = view.getText();
        return text == null ? "" : text.toString().trim();
    }

    private void saveRuleAsync(HostRule rule, boolean inserting, AlertDialog dialog,
                               TextInputLayout domainLayout, TextInputEditText domainInput) {
        AppExecutors.io().execute(() -> {
            try {
                RuleRepository.WriteResult result = inserting
                        ? repository.insertRule(rule) : repository.updateRule(rule);
                runOnUi(() -> {
                    dialog.dismiss();
                    savedRevision = result.revision;
                    Toast.makeText(this, R.string.rule_saved, Toast.LENGTH_SHORT).show();
                    reloadFromStart();
                    VhostsService.reloadHostsIfRunning(this, result.revision);
                    updateVpnUi();
                });
            } catch (RuleRepository.RuleException e) {
                runOnUi(() -> {
                    if (e.code == RuleRepository.ErrorCode.DUPLICATE) {
                        domainLayout.setError(getString(R.string.domain_duplicate));
                        domainInput.requestFocus();
                    } else {
                        int message = e.code == RuleRepository.ErrorCode.NOT_FOUND
                                ? R.string.rule_not_found : R.string.rule_save_failed;
                        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
                    }
                });
            } catch (RuntimeException e) {
                runOnUi(() -> Toast.makeText(this, R.string.rule_save_failed,
                        Toast.LENGTH_LONG).show());
            }
        });
    }

    private void changeRuleEnabled(HostRule rule, boolean enabled) {
        if (!enabled && rule.isEnabled() && enabledCount <= 1) {
            showLastRuleConfirm(R.string.last_rule_confirm, () -> applyRuleEnabled(rule, false, true));
            return;
        }
        applyRuleEnabled(rule, enabled, false);
    }

    private void applyRuleEnabled(final HostRule rule, final boolean enabled,
                                  final boolean stopAfter) {
        final boolean previousEnabled = rule.isEnabled();
        final boolean wasRunning = VhostsService.isRunning();
        AppExecutors.io().execute(() -> {
            try {
                RuleRepository.BulkResult result = repository.setEnabled(rule.getId(), enabled);
                runOnUi(() -> {
                    savedRevision = result.revision;
                    if (stopAfter && enabledCount <= 1) {
                        VhostsService.stopVService(this);
                    }
                    reloadFromStart();
                    VhostsService.reloadHostsIfRunning(this, result.revision);
                    updateVpnUi();
                    if (stopAfter && !enabled) {
                        Snackbar.make(rootView, R.string.vpn_stopped_no_rules,
                                Snackbar.LENGTH_LONG)
                                .setAnchorView(addFab)
                                .setAction(R.string.undo,
                                        view -> undoSetEnabled(rule, previousEnabled, wasRunning))
                                .show();
                    } else {
                        Snackbar.make(rootView, R.string.rule_saved, Snackbar.LENGTH_SHORT)
                                .setAnchorView(addFab)
                                .setAction(R.string.undo,
                                        view -> undoSetEnabled(rule, previousEnabled, wasRunning))
                                .show();
                    }
                });
            } catch (RuleRepository.RuleException e) {
                runOnUi(() -> {
                    reloadFromStart();
                    Toast.makeText(this, R.string.rule_save_failed, Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private void undoSetEnabled(final HostRule rule, final boolean targetEnabled,
                                final boolean wasRunning) {
        AppExecutors.io().execute(() -> {
            try {
                RuleRepository.BulkResult result = repository.bulkSetEnabled(
                        Collections.singletonList(rule.getId()), targetEnabled);
                runOnUi(() -> {
                    savedRevision = result.revision;
                    reloadFromStart();
                    VhostsService.reloadHostsIfRunning(this, result.revision);
                    updateVpnUi();
                    if (wasRunning && !VhostsService.isRunning()) {
                        Snackbar.make(rootView, R.string.rule_restored_can_restart,
                                Snackbar.LENGTH_LONG)
                                .setAnchorView(addFab)
                                .setAction(R.string.start_vpn, view -> startVpn())
                                .show();
                    }
                });
            } catch (RuleRepository.RuleException e) {
                runOnUi(() -> Toast.makeText(this, R.string.undo_restore_failed,
                        Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void deleteRuleWithUndo(HostRule rule) {
        boolean deletingLastEnabled = rule.isEnabled() && enabledCount <= 1;
        if (deletingLastEnabled) {
            showLastRuleConfirm(R.string.last_rule_delete_confirm,
                    () -> applyDeleteRules(Collections.singletonList(rule), true));
            return;
        }
        applyDeleteRules(Collections.singletonList(rule), false);
    }

    private void showLastRuleConfirm(int positiveText, Runnable onConfirm) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.last_rule_title)
                .setMessage(R.string.last_rule_message)
                .setPositiveButton(positiveText, (dialog, which) -> onConfirm.run())
                .setNegativeButton(R.string.cancel, (dialog, which) -> reloadFromStart())
                .show();
    }

    private void applyDeleteRules(List<HostRule> rules, boolean stopAfter) {
        List<Long> ids = new ArrayList<>();
        for (HostRule rule : rules) {
            ids.add(rule.getId());
        }
        boolean wasRunning = VhostsService.isRunning();
        AppExecutors.io().execute(() -> {
            try {
                RuleRepository.BulkResult result = repository.deleteRules(ids);
                runOnUi(() -> {
                    savedRevision = result.revision;
                    if (stopAfter) {
                        VhostsService.stopVService(this);
                    }
                    reloadFromStart();
                    VhostsService.reloadHostsIfRunning(this, result.revision);
                    updateVpnUi();
                    showRestoreSnackbar(rules, wasRunning);
                });
            } catch (RuleRepository.RuleException e) {
                runOnUi(() -> Toast.makeText(this, R.string.rule_save_failed,
                        Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void showRestoreSnackbar(List<HostRule> rules, boolean wasRunning) {
        Snackbar.make(rootView, getString(R.string.undo_batch_done, rules.size()),
                Snackbar.LENGTH_LONG)
                .setAnchorView(addFab)
                .setAction(R.string.undo, view -> restoreWithConflictPolicy(rules, wasRunning))
                .show();
    }

    private void restoreWithConflictPolicy(List<HostRule> rules, boolean wasRunning) {
        AppExecutors.io().execute(() -> {
            try {
                RuleRepository.RestoreResult result = repository.restoreRules(
                        rules, RuleRepository.RestorePolicy.CANCEL_IF_CONFLICT);
                if (!result.conflicts.isEmpty()) {
                    runOnUi(() -> showRestoreConflictDialog(rules, wasRunning));
                    return;
                }
                finishRestore(result, wasRunning);
            } catch (RuleRepository.RuleException e) {
                runOnUi(() -> Toast.makeText(this, R.string.undo_restore_failed,
                        Toast.LENGTH_LONG).show());
            }
        });
    }

    private void showRestoreConflictDialog(List<HostRule> rules, boolean wasRunning) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.undo_restore_conflict_title)
                .setMessage(R.string.undo_restore_conflict_message)
                .setPositiveButton(R.string.undo_merge_addresses, (dialog, which) ->
                        applyRestorePolicy(rules, wasRunning,
                                RuleRepository.RestorePolicy.MERGE_ADDRESSES))
                .setNeutralButton(R.string.undo_keep_existing, (dialog, which) ->
                        applyRestorePolicy(rules, wasRunning,
                                RuleRepository.RestorePolicy.KEEP_EXISTING))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void applyRestorePolicy(List<HostRule> rules, boolean wasRunning,
                                    RuleRepository.RestorePolicy policy) {
        AppExecutors.io().execute(() -> {
            try {
                RuleRepository.RestoreResult result = repository.restoreRules(rules, policy);
                finishRestore(result, wasRunning);
            } catch (RuleRepository.RuleException e) {
                runOnUi(() -> Toast.makeText(this, R.string.undo_restore_failed,
                        Toast.LENGTH_LONG).show());
            }
        });
    }

    private void finishRestore(RuleRepository.RestoreResult result, boolean wasRunning) {
        runOnUi(() -> {
            savedRevision = result.revision;
            reloadFromStart();
            VhostsService.reloadHostsIfRunning(this, result.revision);
            updateVpnUi();
            int total = result.restored + result.merged;
            if (total <= 0) {
                Toast.makeText(this, R.string.undo_restore_failed, Toast.LENGTH_SHORT).show();
                return;
            }
            if (wasRunning && !VhostsService.isRunning()) {
                Snackbar.make(rootView, getString(R.string.undo_done, total) + " · "
                                + getString(R.string.rule_restored_can_restart),
                        Snackbar.LENGTH_LONG)
                        .setAnchorView(addFab)
                        .setAction(R.string.start_vpn, view -> startVpn())
                        .show();
            } else {
                Toast.makeText(this, getString(R.string.undo_done, total),
                        Toast.LENGTH_SHORT).show();
            }
        });
    }

    // ---------------------------------------------------------------------
    // Batch selection
    // ---------------------------------------------------------------------

    private void enterSelectionMode(HostRule initial) {
        selectionMode = true;
        selectedIds.clear();
        if (initial != null) {
            selectedIds.add(initial.getId());
        }
        adapter.setSelectionMode(true);
        adapter.setSelectedIds(selectedIds);
        updateBatchBar();
    }

    private void exitSelectionMode() {
        selectionMode = false;
        selectedIds.clear();
        adapter.setSelectionMode(false);
        adapter.setSelectedIds(selectedIds);
        updateBatchBar();
    }

    private void toggleSelection(HostRule rule) {
        if (!selectedIds.remove(rule.getId())) {
            selectedIds.add(rule.getId());
        }
        adapter.setSelectedIds(selectedIds);
        updateBatchBar();
    }

    private void updateBatchBar() {
        batchBar.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
        if (selectionMode) {
            batchCountText.setText(getString(R.string.batch_selected_count,
                    selectedIds.size()));
        }
    }

    private List<HostRule> selectedRules() {
        List<HostRule> result = new ArrayList<>();
        for (Long id : selectedIds) {
            HostRule rule = loadedRuleMap.get(id);
            if (rule != null) {
                result.add(rule);
            }
        }
        return result;
    }

    private void batchSetEnabled(final boolean enabled) {
        final List<HostRule> rules = selectedRules();
        if (rules.isEmpty()) {
            return;
        }
        int selectedEnabled = 0;
        for (HostRule rule : rules) {
            if (rule.isEnabled()) {
                selectedEnabled++;
            }
        }
        final int enabledToDisable = selectedEnabled;
        Runnable perform = () -> {
            List<Long> ids = new ArrayList<>();
            for (HostRule rule : rules) {
                ids.add(rule.getId());
            }
            final boolean stopAfter = !enabled && enabledCount > 0
                    && enabledToDisable >= enabledCount;
            AppExecutors.io().execute(() -> {
                try {
                    RuleRepository.BulkResult result = repository.bulkSetEnabled(ids, enabled);
                    runOnUi(() -> {
                        savedRevision = result.revision;
                        if (stopAfter) {
                            VhostsService.stopVService(this);
                        }
                        selectedIds.clear();
                        reloadFromStart();
                        VhostsService.reloadHostsIfRunning(this, result.revision);
                        updateVpnUi();
                        Toast.makeText(this, R.string.batch_updated, Toast.LENGTH_SHORT).show();
                        adapter.setSelectedIds(selectedIds);
                        updateBatchBar();
                    });
                } catch (RuleRepository.RuleException e) {
                    runOnUi(() -> Toast.makeText(this, R.string.rule_save_failed,
                            Toast.LENGTH_SHORT).show());
                }
            });
        };
        if (!enabled && !rules.isEmpty() && enabledToDisable >= enabledCount && enabledCount > 0) {
            showLastRuleConfirm(R.string.batch_disable, perform);
        } else {
            perform.run();
        }
    }

    private void batchDelete() {
        final List<HostRule> rules = selectedRules();
        if (rules.isEmpty()) {
            return;
        }
        int enabledSelected = 0;
        for (HostRule rule : rules) {
            if (rule.isEnabled()) {
                enabledSelected++;
            }
        }
        final boolean deletesLastEnabled = enabledSelected > 0 && enabledSelected >= enabledCount;
        StringBuilder message = new StringBuilder(getString(R.string.batch_delete_preview,
                rules.size(), enabledSelected));
        if (deletesLastEnabled) {
            message.append("\n\n").append(getString(R.string.last_rule_message));
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.batch_delete)
                .setMessage(message.toString())
                .setPositiveButton(R.string.batch_delete_confirm, (dialog, which) -> {
                    final boolean wasRunning = VhostsService.isRunning();
                    List<Long> ids = new ArrayList<>();
                    for (HostRule rule : rules) {
                        ids.add(rule.getId());
                    }
                    AppExecutors.io().execute(() -> {
                        try {
                            RuleRepository.BulkResult result = repository.deleteRules(ids);
                            runOnUi(() -> {
                                savedRevision = result.revision;
                                if (deletesLastEnabled) {
                                    VhostsService.stopVService(this);
                                }
                                exitSelectionMode();
                                reloadFromStart();
                                VhostsService.reloadHostsIfRunning(this, result.revision);
                                updateVpnUi();
                                showRestoreSnackbar(rules, wasRunning);
                            });
                        } catch (RuleRepository.RuleException e) {
                            runOnUi(() -> Toast.makeText(this, R.string.rule_save_failed,
                                    Toast.LENGTH_SHORT).show());
                        }
                    });
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    // ---------------------------------------------------------------------
    // Rule snapshot / actual resolution test
    // ---------------------------------------------------------------------

    private void showRuleTestDialog(final boolean actual) {
        View content = getLayoutInflater().inflate(R.layout.dialog_rule_test, null);
        final TextInputLayout queryLayout = content.findViewById(R.id.layout_test_query);
        final TextInputLayout typeLayout = content.findViewById(R.id.layout_test_type);
        final TextInputEditText queryInput = content.findViewById(R.id.input_test_query);
        final TextInputEditText typeInput = content.findViewById(R.id.input_test_type);
        final TextView note = content.findViewById(R.id.text_test_note);
        final TextView result = content.findViewById(R.id.text_test_result);
        if (!actual) {
            typeLayout.setVisibility(View.VISIBLE);
            note.setVisibility(View.GONE);
        } else {
            typeLayout.setVisibility(View.GONE);
            note.setVisibility(View.VISIBLE);
        }
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(actual ? R.string.test_actual_title : R.string.test_rule_title)
                .setView(content)
                .setPositiveButton(R.string.test_run, null)
                .setNegativeButton(R.string.test_close, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    queryLayout.setError(null);
                    typeLayout.setError(null);
                    final String rawName = textOf(queryInput);
                    final HostRuleValidator.DomainResult domain =
                            HostRuleValidator.normalizeDomain(rawName, RuleKind.EXACT);
                    if (domain == null || domain.kind != RuleKind.EXACT) {
                        queryLayout.setError(getString(R.string.test_invalid_domain));
                        return;
                    }
                    final String name = domain.nameAscii;
                    if (actual) {
                        result.setText(R.string.test_loading);
                        AppExecutors.network().execute(() -> {
                            String output;
                            try {
                                InetAddress[] addresses = InetAddress.getAllByName(name);
                                StringBuilder builder = new StringBuilder();
                                for (InetAddress address : addresses) {
                                    if (builder.length() > 0) {
                                        builder.append('\n');
                                    }
                                    builder.append(address.getHostAddress());
                                }
                                output = getString(R.string.test_actual_result, builder.toString());
                            } catch (Exception e) {
                                output = getString(R.string.test_actual_failed,
                                        e.getClass().getSimpleName());
                            }
                            final String finalOutput = output;
                            runOnUi(() -> result.setText(finalOutput));
                        });
                    } else {
                        final int type = parseRecordType(textOf(typeInput));
                        if (type < 0) {
                            typeLayout.setError(getString(R.string.test_invalid_type));
                            return;
                        }
                        result.setText(R.string.test_loading);
                        AppExecutors.io().execute(() -> {
                            RuleSnapshot snapshot = repository.loadSnapshot();
                            RuleResolver.Decision decision =
                                    RuleResolver.resolve(snapshot, name, type);
                            StringBuilder addresses = new StringBuilder();
                            for (RuleAddress address : decision.getAddresses()) {
                                if (addresses.length() > 0) {
                                    addresses.append(", ");
                                }
                                addresses.append(address.getAddress());
                            }
                            String suffix = addresses.length() > 0
                                    ? " · " + addresses.toString() : "";
                            String output = getString(R.string.test_snapshot_result,
                                    snapshot.getRevision(), decision.getOutcome().name(),
                                    decision.targetRuleId(), decision.getTtlSeconds(), suffix);
                            runOnUi(() -> result.setText(output));
                        });
                    }
                }));
        dialog.show();
    }

    private int parseRecordType(String raw) {
        String value = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        if ("A".equals(value)) {
            return RuleResolver.TYPE_A;
        }
        if ("AAAA".equals(value)) {
            return RuleResolver.TYPE_AAAA;
        }
        if ("HTTPS".equals(value)) {
            return RuleResolver.TYPE_HTTPS;
        }
        if ("SVCB".equals(value)) {
            return RuleResolver.TYPE_SVCB;
        }
        return -1;
    }

    // ---------------------------------------------------------------------
    // Backup / hosts text / clipboard
    // ---------------------------------------------------------------------

    private void exportBackup() {
        AppExecutors.io().execute(() -> {
            try {
                final RuleRepository.BackupExport backup = repository.exportBackup();
                BackupCodec.BackupData data = BackupCodec.decode(backup.json);
                final int count = data.totalRuleCount();
                runOnUi(() -> {
                    pendingExportContent = backup.json;
                    pendingExportName = "virtual-hosts-backup-"
                            + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT)
                            .format(new Date()) + ".json";
                    pendingExportJson = true;
                    exportBackupLauncher.launch(pendingExportName);
                });
            } catch (Exception e) {
                runOnUi(() -> Toast.makeText(this, R.string.backup_export_failed,
                        Toast.LENGTH_LONG).show());
            }
        });
    }

    private void writePendingExport(final Uri uri) {
        final String content = pendingExportContent;
        final boolean json = pendingExportJson;
        AppExecutors.io().execute(() -> {
            try {
                byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
                try (OutputStream output = getContentResolver().openOutputStream(uri, "wt")) {
                    if (output == null) {
                        throw new IOException("No output stream");
                    }
                    output.write(bytes);
                    output.flush();
                }
                byte[] readBack;
                try (InputStream input = getContentResolver().openInputStream(uri)) {
                    if (input == null) {
                        throw new IOException("No input stream");
                    }
                    readBack = readAllBounded(input, MAX_IMPORT_BYTES);
                }
                if (!Arrays.equals(bytes, readBack)) {
                    throw new IOException("Read-back mismatch");
                }
                int count;
                if (json) {
                    count = BackupCodec.decode(content).totalRuleCount();
                } else {
                    count = countLines(content);
                }
                runOnUi(() -> {
                    String message = getString(json ? R.string.backup_export_success
                            : R.string.hosts_export_success, count);
                    Snackbar.make(rootView, message, Snackbar.LENGTH_LONG)
                            .setAnchorView(addFab)
                            .show();
                });
            } catch (Exception e) {
                runOnUi(() -> Toast.makeText(this,
                        json ? R.string.backup_export_failed : R.string.hosts_export_failed,
                        Toast.LENGTH_LONG).show());
            } finally {
                pendingExportContent = null;
            }
        });
    }

    private void exportHosts() {
        AppExecutors.io().execute(() -> {
            try {
                RuleSnapshot snapshot = repository.loadSnapshot();
                final HostsTextCodec.ExportResult result =
                        HostsTextCodec.exportStandard(snapshot.getAllRules());
                StringBuilder warnings = new StringBuilder();
                for (String warning : result.warnings) {
                    if (warnings.length() > 0) {
                        warnings.append('\n');
                    }
                    warnings.append(warning);
                }
                runOnUi(() -> {
                    showHostsExportWarningDialog(result, warnings.toString());
                });
            } catch (Exception e) {
                runOnUi(() -> Toast.makeText(this, R.string.hosts_export_failed,
                        Toast.LENGTH_LONG).show());
            }
        });
    }

    private void showHostsExportWarningDialog(final HostsTextCodec.ExportResult result,
                                              final String warnings) {
        String message = getString(R.string.hosts_export_warnings_message,
                result.exportedEntries, result.lostRules, warnings);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.hosts_export_warnings_title)
                .setMessage(message)
                .setPositiveButton(R.string.hosts_export_continue, (dialog, which) -> {
                    pendingHostsExport = result.text;
                    pendingExportName = "hosts-"
                            + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT)
                            .format(new Date()) + ".txt";
                    exportHostsLauncher.launch(pendingExportName);
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void writePendingHostsExport(final Uri uri) {
        final String content = pendingHostsExport;
        AppExecutors.io().execute(() -> {
            try {
                byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
                try (OutputStream output = getContentResolver().openOutputStream(uri, "wt")) {
                    if (output == null) {
                        throw new IOException("No output stream");
                    }
                    output.write(bytes);
                    output.flush();
                }
                byte[] readBack;
                try (InputStream input = getContentResolver().openInputStream(uri)) {
                    if (input == null) {
                        throw new IOException("No input stream");
                    }
                    readBack = readAllBounded(input, MAX_IMPORT_BYTES);
                }
                if (!Arrays.equals(bytes, readBack)) {
                    throw new IOException("Read-back mismatch");
                }
                runOnUi(() -> Snackbar.make(rootView,
                        getString(R.string.hosts_export_success, countLines(content)),
                        Snackbar.LENGTH_LONG).setAnchorView(addFab).show());
            } catch (Exception e) {
                runOnUi(() -> Toast.makeText(this, R.string.hosts_export_failed,
                        Toast.LENGTH_LONG).show());
            } finally {
                pendingHostsExport = null;
            }
        });
    }

    private void readBackupUri(final Uri uri) {
        AppExecutors.io().execute(() -> {
            try {
                byte[] bytes;
                try (InputStream input = getContentResolver().openInputStream(uri)) {
                    if (input == null) {
                        throw new IOException("No input");
                    }
                    bytes = readAllBounded(input, MAX_IMPORT_BYTES);
                }
                String json = new String(bytes, StandardCharsets.UTF_8);
                final BackupCodec.BackupData data = BackupCodec.decode(json);
                runOnUi(() -> previewImport(data, true));
            } catch (BackupCodec.BackupFormatException e) {
                runOnUi(() -> Toast.makeText(this, R.string.backup_format_invalid,
                        Toast.LENGTH_LONG).show());
            } catch (Exception e) {
                runOnUi(() -> Toast.makeText(this, R.string.backup_import_failed,
                        Toast.LENGTH_LONG).show());
            }
        });
    }

    private void readHostsUri(final Uri uri) {
        AppExecutors.io().execute(() -> {
            try {
                byte[] bytes;
                try (InputStream input = getContentResolver().openInputStream(uri)) {
                    if (input == null) {
                        throw new IOException("No input");
                    }
                    bytes = readAllBounded(input, MAX_IMPORT_BYTES);
                }
                final String text = new String(bytes, StandardCharsets.UTF_8);
                runOnUi(() -> previewHostsText(text));
            } catch (Exception e) {
                runOnUi(() -> Toast.makeText(this, R.string.backup_import_failed,
                        Toast.LENGTH_LONG).show());
            }
        });
    }

    private void importClipboard() {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = clipboard == null ? null : clipboard.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0
                || clip.getItemAt(0).getText() == null) {
            Toast.makeText(this, R.string.clipboard_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        previewHostsText(clip.getItemAt(0).getText().toString());
    }

    private void previewHostsText(final String text) {
        AppExecutors.io().execute(() -> {
            HostsTextCodec.ParseResult parsed = HostsTextCodec.parse(text);
            long now = System.currentTimeMillis();
            List<BackupCodec.BackupRule> rules = HostsTextCodec.toBackupRules(parsed, now);
            List<BackupCodec.InvalidRule> invalid = new ArrayList<>();
            StringBuilder errorText = new StringBuilder();
            int shown = 0;
            for (HostsTextCodec.ParseError error : parsed.errors) {
                invalid.add(new BackupCodec.InvalidRule("line " + error.lineNumber,
                        error.message));
                if (shown < 5) {
                    if (errorText.length() > 0) {
                        errorText.append('\n');
                    }
                    errorText.append(error.toString());
                    shown++;
                }
            }
            final BackupCodec.BackupData data = new BackupCodec.BackupData(
                    BackupCodec.FORMAT_VERSION,
                    Collections.singletonList(new BackupCodec.BackupProfile("Default", rules)),
                    invalid);
            final String errors = errorText.toString();
            runOnUi(() -> {
                if (rules.isEmpty()) {
                    Toast.makeText(this, R.string.hosts_import_empty,
                            Toast.LENGTH_LONG).show();
                    if (!parsed.errors.isEmpty()) {
                        showHostsErrors(parsed.errors.size(), errors);
                    }
                    return;
                }
                if (!parsed.errors.isEmpty()) {
                    showHostsErrors(parsed.errors.size(), errors);
                }
                previewImport(data, false);
            });
        });
    }

    private void showHostsErrors(int count, String errors) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.hosts_import_preview_title)
                .setMessage(getString(R.string.hosts_import_errors, count, errors))
                .setPositiveButton(R.string.dialog_confirm, null)
                .show();
    }

    private void previewImport(final BackupCodec.BackupData data, final boolean allowReplace) {
        AppExecutors.io().execute(() -> {
            try {
                final RuleRepository.ImportPreview merge =
                        repository.previewImport(data, false);
                final RuleRepository.ImportPreview replace =
                        repository.previewImport(data, true);
                runOnUi(() -> showImportPreviewDialog(data, merge, replace, allowReplace));
            } catch (RuntimeException e) {
                runOnUi(() -> Toast.makeText(this, R.string.backup_import_failed,
                        Toast.LENGTH_LONG).show());
            }
        });
    }

    private void showImportPreviewDialog(final BackupCodec.BackupData data,
                                         final RuleRepository.ImportPreview merge,
                                         final RuleRepository.ImportPreview replace,
                                         final boolean allowReplace) {
        String message = getString(R.string.backup_import_preview,
                merge.plan.additions.size(), merge.plan.merges.size(),
                merge.plan.conflicts.size(), merge.plan.invalid.size(),
                replace.plan.removals.size());
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.backup_import_preview_title)
                .setMessage(message)
                .setPositiveButton(R.string.backup_merge_import, (dialog, which) ->
                        applyImportAsync(data, false, merge.baseRevision, allowReplace))
                .setNegativeButton(R.string.cancel, null);
        if (allowReplace) {
            builder.setNeutralButton(R.string.backup_replace_import, (dialog, which) ->
                    confirmReplaceImport(data, replace));
        }
        builder.show();
    }

    private void confirmReplaceImport(final BackupCodec.BackupData data,
                                      final RuleRepository.ImportPreview replace) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.backup_replace_confirm_title)
                .setMessage(getString(R.string.backup_replace_confirm_message,
                        replace.plan.removals.size()))
                .setPositiveButton(R.string.backup_replace_confirm, (dialog, which) ->
                        applyImportAsync(data, true, replace.baseRevision, true))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void applyImportAsync(final BackupCodec.BackupData data, final boolean replace,
                                  final long expectedRevision, final boolean allowReplace) {
        AppExecutors.io().execute(() -> {
            try {
                RuleRepository.ImportApplyResult result = repository.applyImport(
                        data, replace, expectedRevision);
                runOnUi(() -> {
                    savedRevision = result.revision;
                    Toast.makeText(this, getString(R.string.backup_import_success,
                            result.plan.additions.size(), result.plan.merges.size(),
                            result.plan.removals.size()), Toast.LENGTH_LONG).show();
                    reloadFromStart();
                    VhostsService.reloadHostsIfRunning(this, result.revision);
                    updateVpnUi();
                });
            } catch (RuleRepository.RuleException e) {
                if (e.code == RuleRepository.ErrorCode.REVISION_CONFLICT) {
                    runOnUi(() -> {
                        Toast.makeText(this, R.string.backup_preview_stale,
                                Toast.LENGTH_LONG).show();
                        previewImport(data, allowReplace);
                    });
                } else {
                    runOnUi(() -> Toast.makeText(this, R.string.backup_import_failed,
                            Toast.LENGTH_LONG).show());
                }
            } catch (RuntimeException e) {
                runOnUi(() -> Toast.makeText(this, R.string.backup_import_failed,
                        Toast.LENGTH_LONG).show());
            }
        });
    }

    private static byte[] readAllBounded(InputStream input, int maxBytes) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            total += count;
            if (total > maxBytes) {
                throw new IOException("Input too large");
            }
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    private static int countLines(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int lines = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                lines++;
            }
        }
        return lines + (text.endsWith("\n") ? 0 : 1);
    }
}
