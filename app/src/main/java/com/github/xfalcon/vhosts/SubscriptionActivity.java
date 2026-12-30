package com.github.xfalcon.vhosts;

import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.github.xfalcon.vhosts.core.SubscriptionPolicy;
import com.github.xfalcon.vhosts.core.VpnStatus;
import com.github.xfalcon.vhosts.data.RuleRepository;
import com.github.xfalcon.vhosts.data.SubscriptionRecord;
import com.github.xfalcon.vhosts.network.SubscriptionManager;
import com.github.xfalcon.vhosts.util.AppExecutors;
import com.github.xfalcon.vhosts.util.UiUtils;
import com.github.xfalcon.vhosts.vservice.VhostsService;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class SubscriptionActivity extends AppCompatActivity {
    private LinearLayout listLayout;
    private RuleRepository repository;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_subscriptions);
        UiUtils.applySystemBarInsets(this, findViewById(R.id.subscriptions_root));
        MaterialToolbar toolbar = findViewById(R.id.toolbar_subscriptions);
        toolbar.setNavigationOnClickListener(v -> finish());
        listLayout = findViewById(R.id.layout_subscription_list);
        repository = RuleRepository.getInstance(this);
        findViewById(R.id.button_subscription_add).setOnClickListener(v -> showAddDialog());
        findViewById(R.id.button_subscription_refresh_all).setOnClickListener(v -> refreshAll());
        loadSubscriptions();
    }

    @Override
    protected void onResume() {
        super.onResume();
        loadSubscriptions();
    }

    private void loadSubscriptions() {
        AppExecutors.io().execute(() -> {
            List<SubscriptionRecord> records = repository.listSubscriptions();
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    render(records);
                }
            });
        });
    }

    private void render(List<SubscriptionRecord> records) {
        listLayout.removeAllViews();
        if (records.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(R.string.subscription_none);
            empty.setTextColor(getColor(R.color.on_surface_variant));
            empty.setPadding(0, 24, 0, 24);
            listLayout.addView(empty);
            return;
        }
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT);
        for (final SubscriptionRecord subscription : records) {
            com.google.android.material.card.MaterialCardView card =
                    new com.google.android.material.card.MaterialCardView(this);
            LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            cardParams.setMargins(0, 8, 0, 8);
            card.setLayoutParams(cardParams);
            card.setCardBackgroundColor(getColor(R.color.surface));
            card.setStrokeColor(getColor(R.color.outline));
            card.setStrokeWidth(1);
            card.setRadius(16);

            LinearLayout content = new LinearLayout(this);
            content.setOrientation(LinearLayout.VERTICAL);
            int pad = (int) (14 * getResources().getDisplayMetrics().density);
            content.setPadding(pad, pad, pad, pad);

            TextView title = new TextView(this);
            title.setText(subscription.name + (subscription.enabled ? "" : " (disabled)"));
            title.setTextColor(getColor(R.color.on_surface));
            title.setTextSize(16);
            content.addView(title);

            TextView url = new TextView(this);
            url.setText(subscription.url);
            url.setTextColor(getColor(R.color.on_surface_variant));
            url.setTextSize(11);
            content.addView(url);

            TextView meta = new TextView(this);
            StringBuilder metaText = new StringBuilder();
            if (subscription.lastSuccessAt > 0) {
                metaText.append(getString(R.string.subscription_last_success,
                        format.format(new Date(subscription.lastSuccessAt))));
            }
            if (subscription.lastError != null && !subscription.lastError.isEmpty()) {
                if (metaText.length() > 0) {
                    metaText.append('\n');
                }
                metaText.append(getString(R.string.subscription_last_error,
                        subscription.lastError));
            }
            if (metaText.length() > 0) {
                metaText.append('\n');
            }
            metaText.append(getString(subscription.hasPreviousVersion()
                    ? R.string.subscription_previous_available
                    : R.string.subscription_no_previous));
            meta.setText(metaText.toString());
            meta.setTextColor(getColor(R.color.on_surface_variant));
            meta.setTextSize(12);
            content.addView(meta);

            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            MaterialButton refresh = new MaterialButton(this);
            refresh.setText(R.string.subscription_refresh);
            refresh.setOnClickListener(v -> refreshSubscription(subscription.id));
            actions.addView(refresh);
            MaterialButton rollback = new MaterialButton(this);
            rollback.setText(R.string.subscription_rollback);
            rollback.setEnabled(subscription.hasPreviousVersion());
            rollback.setOnClickListener(v -> rollbackSubscription(subscription.id));
            actions.addView(rollback);
            MaterialButton delete = new MaterialButton(this);
            delete.setText(R.string.subscription_delete);
            delete.setOnClickListener(v -> confirmDelete(subscription));
            actions.addView(delete);
            content.addView(actions);

            card.addView(content);
            listLayout.addView(card);
        }
    }

    private void showAddDialog() {
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        container.setPadding(pad, pad / 2, pad, 0);
        final EditText nameInput = new EditText(this);
        nameInput.setHint(R.string.subscription_name);
        nameInput.setInputType(InputType.TYPE_CLASS_TEXT);
        container.addView(nameInput);
        final EditText urlInput = new EditText(this);
        urlInput.setHint(R.string.subscription_url);
        urlInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        container.addView(urlInput);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.subscription_add)
                .setView(container)
                .setPositiveButton(R.string.subscription_save, (dialog, which) -> {
                    final String name = nameInput.getText().toString().trim();
                    final String url = urlInput.getText().toString().trim();
                    if (name.isEmpty() || !SubscriptionPolicy.isValidUrl(url)) {
                        Toast.makeText(this, R.string.subscription_invalid_url,
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    addSubscription(name, url);
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void addSubscription(final String name, final String url) {
        AppExecutors.io().execute(() -> {
            try {
                final long id = repository.insertSubscription(name, url,
                        com.github.xfalcon.vhosts.data.HostRule.DEFAULT_PROFILE_ID);
                SubscriptionManager.RefreshOutcome outcome =
                        SubscriptionManager.refresh(getApplicationContext(), id);
                SubscriptionManager.updateSchedule(getApplicationContext());
                final long revision = outcome.revision;
                runOnUiThread(() -> {
                    int message = outcome.success ? R.string.subscription_updated
                            : R.string.subscription_failed;
                    Toast.makeText(this, getString(message, outcome.summary()),
                            Toast.LENGTH_LONG).show();
                    if (outcome.success && outcome.changed) {
                        VhostsService.reloadHostsIfRunning(getApplicationContext(), revision);
                    }
                    loadSubscriptions();
                });
            } catch (RuleRepository.RuleException e) {
                runOnUiThread(() -> Toast.makeText(this, R.string.subscription_add_failed,
                        Toast.LENGTH_LONG).show());
            }
        });
    }

    private void refreshSubscription(final long id) {
        AppExecutors.io().execute(() -> {
            SubscriptionManager.RefreshOutcome outcome =
                    SubscriptionManager.refresh(getApplicationContext(), id);
            runOnUiThread(() -> {
                int message = outcome.success ? R.string.subscription_updated
                        : R.string.subscription_failed;
                Toast.makeText(this, getString(message, outcome.summary()),
                        Toast.LENGTH_LONG).show();
                if (outcome.success && outcome.changed) {
                    VhostsService.reloadHostsIfRunning(getApplicationContext(), outcome.revision);
                }
                loadSubscriptions();
            });
        });
    }

    private void refreshAll() {
        AppExecutors.io().execute(() -> {
            RuleRepository local = RuleRepository.getInstance(getApplicationContext());
            List<SubscriptionRecord> records = local.listSubscriptions();
            boolean anyChanged = false;
            long lastRevision = -1;
            int failures = 0;
            for (SubscriptionRecord record : records) {
                if (!record.enabled) {
                    continue;
                }
                SubscriptionManager.RefreshOutcome outcome =
                        SubscriptionManager.refresh(getApplicationContext(), record.id);
                if (outcome.success && outcome.changed) {
                    anyChanged = true;
                    lastRevision = outcome.revision;
                } else if (!outcome.success) {
                    failures++;
                }
            }
            final boolean changed = anyChanged;
            final long revision = lastRevision;
            final int failureCount = failures;
            runOnUiThread(() -> {
                if (changed) {
                    VhostsService.reloadHostsIfRunning(getApplicationContext(), revision);
                }
                Toast.makeText(this, getString(R.string.subscription_updated,
                        failureCount == 0 ? "ok" : failureCount + " failed"),
                        Toast.LENGTH_LONG).show();
                loadSubscriptions();
            });
        });
    }

    private void rollbackSubscription(final long id) {
        AppExecutors.io().execute(() -> {
            SubscriptionManager.RefreshOutcome outcome =
                    SubscriptionManager.rollback(getApplicationContext(), id);
            runOnUiThread(() -> {
                int message = outcome.success ? R.string.subscription_rollback_done
                        : R.string.subscription_failed;
                Toast.makeText(this, getString(message, outcome.summary()),
                        Toast.LENGTH_LONG).show();
                if (outcome.success && outcome.changed) {
                    VhostsService.reloadHostsIfRunning(getApplicationContext(), outcome.revision);
                }
                loadSubscriptions();
            });
        });
    }

    private void confirmDelete(final SubscriptionRecord subscription) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.subscription_delete)
                .setMessage(R.string.subscription_delete_confirm)
                .setPositiveButton(R.string.subscription_delete, (dialog, which) ->
                        deleteSubscription(subscription.id))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void deleteSubscription(final long id) {
        AppExecutors.io().execute(() -> {
            try {
                final RuleRepository.BulkResult result = repository.deleteSubscription(id);
                SubscriptionManager.updateSchedule(getApplicationContext());
                runOnUiThread(() -> {
                    VhostsService.reloadHostsIfRunning(getApplicationContext(), result.revision);
                    Toast.makeText(this, R.string.rule_deleted, Toast.LENGTH_SHORT).show();
                    loadSubscriptions();
                });
            } catch (RuleRepository.RuleException e) {
                runOnUiThread(() -> Toast.makeText(this, R.string.rule_save_failed,
                        Toast.LENGTH_SHORT).show());
            }
        });
    }
}
