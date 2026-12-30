package com.github.xfalcon.vhosts;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.github.xfalcon.vhosts.core.DiagnosticsRingBuffer;
import com.github.xfalcon.vhosts.core.RuntimeMetrics;
import com.github.xfalcon.vhosts.core.VpnStatus;
import com.github.xfalcon.vhosts.data.VhostsSettings;
import com.github.xfalcon.vhosts.util.LogUtils;
import com.github.xfalcon.vhosts.util.UiUtils;
import com.github.xfalcon.vhosts.vservice.VhostsService;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;

import java.util.List;

public class DiagnosticsActivity extends AppCompatActivity {
    private MaterialSwitch diagnosticsSwitch;
    private TextView statusText;
    private TextView metricsText;
    private TextView entriesText;
    private boolean binding;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_diagnostics);
        UiUtils.applySystemBarInsets(this, findViewById(R.id.diagnostics_root));
        MaterialToolbar toolbar = findViewById(R.id.toolbar_diagnostics);
        toolbar.setNavigationOnClickListener(v -> finish());
        diagnosticsSwitch = findViewById(R.id.switch_diagnostics);
        statusText = findViewById(R.id.text_diag_status);
        metricsText = findViewById(R.id.text_diag_metrics);
        entriesText = findViewById(R.id.text_diag_entries);

        diagnosticsSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (binding) {
                return;
            }
            VhostsSettings.setDiagnosticsEnabled(this, isChecked);
            refresh();
        });
        findViewById(R.id.button_diag_refresh).setOnClickListener(v -> refresh());
        findViewById(R.id.button_diag_clear).setOnClickListener(v -> {
            LogUtils.clearDiagnostics();
            refresh();
        });
        findViewById(R.id.button_diag_export).setOnClickListener(v -> showExportPreview());
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        binding = true;
        diagnosticsSwitch.setChecked(LogUtils.isDiagnosticsEnabled());
        binding = false;

        VpnStatus status = VhostsService.getStatus();
        StringBuilder builder = new StringBuilder();
        builder.append("state=").append(status.state.name()).append('\n');
        builder.append("session=").append(status.sessionId).append('\n');
        builder.append("message=").append(status.message).append('\n');
        builder.append("rules_enabled=").append(status.enabledRuleCount).append('\n');
        builder.append("saved_revision=").append(status.savedRevision).append('\n');
        builder.append("applied_revision=").append(status.appliedRevision).append('\n');
        if (!status.networkDescription.isEmpty()) {
            builder.append("network=").append(status.networkDescription).append('\n');
        }
        if (!status.upstreamDescription.isEmpty()) {
            builder.append("upstream=").append(status.upstreamDescription).append('\n');
        }
        if (!status.appScopeDescription.isEmpty()) {
            builder.append("app_scope=").append(status.appScopeDescription).append('\n');
        }
        if (!status.retryStatus.isEmpty()) {
            builder.append("retry=").append(status.retryStatus).append('\n');
        }
        builder.append("diagnostics_enabled=").append(LogUtils.isDiagnosticsEnabled());
        statusText.setText(builder.toString());

        RuntimeMetrics metrics = VhostsService.getMetrics();
        String metricText = metrics.describe();
        metricsText.setText(metricText.isEmpty() ? "(no counters)" : metricText);

        List<DiagnosticsRingBuffer.Entry> entries = LogUtils.diagnosticEntries();
        if (entries.isEmpty()) {
            entriesText.setText(R.string.diagnostics_empty);
        } else {
            String exported = LogUtils.diagnostics().exportText(true);
            entriesText.setText(exported);
        }
    }

    private String buildExportText() {
        String status = statusText.getText() == null ? "" : statusText.getText().toString();
        String metrics = metricsText.getText() == null ? "" : metricsText.getText().toString();
        String entries = LogUtils.diagnostics().exportText(true);
        String combined = "== status ==\n" + status + "\n== metrics ==\n" + metrics
                + "\n== entries ==\n" + entries;
        return DiagnosticsRingBuffer.redact(combined);
    }

    private void showExportPreview() {
        final String text = buildExportText();
        TextView preview = new TextView(this);
        preview.setText(text);
        preview.setTextIsSelectable(true);
        preview.setPadding(48, 24, 48, 24);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.diagnostics_export)
                .setView(preview)
                .setPositiveButton(R.string.diagnostics_copy, (d, w) -> {
                    ClipboardManager clipboard = (ClipboardManager) getSystemService(
                            Context.CLIPBOARD_SERVICE);
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(ClipData.newPlainText(
                                "virtual-hosts-diagnostics", text));
                        Toast.makeText(this, R.string.diagnostics_copied,
                                Toast.LENGTH_SHORT).show();
                    }
                })
                .setNeutralButton(R.string.diagnostics_share, (d, w) -> {
                    Intent share = new Intent(Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, text);
                    startActivity(Intent.createChooser(share, getString(R.string.diagnostics_share)));
                })
                .setNegativeButton(R.string.test_close, null)
                .create();
        dialog.show();
    }
}
