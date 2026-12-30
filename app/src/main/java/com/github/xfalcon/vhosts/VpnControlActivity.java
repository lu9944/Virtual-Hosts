package com.github.xfalcon.vhosts;

import android.app.Activity;
import android.content.Intent;
import android.net.VpnService;
import android.os.Bundle;
import android.widget.Toast;

import com.github.xfalcon.vhosts.core.VpnStatus;
import com.github.xfalcon.vhosts.data.HostRule;
import com.github.xfalcon.vhosts.data.RuleRepository;
import com.github.xfalcon.vhosts.util.AppExecutors;
import com.github.xfalcon.vhosts.vservice.VhostsService;

/**
 * Non-exported internal control entry point for widgets and the quick tile.
 * It accepts only explicit actions from same-app PendingIntents; external apps
 * cannot reach it because it is not exported.
 */
public class VpnControlActivity extends Activity {
    public static final String ACTION_TOGGLE =
            "com.github.xfalcon.vhosts.action.CONTROL_TOGGLE";
    public static final String ACTION_START =
            "com.github.xfalcon.vhosts.action.CONTROL_START";
    private static final int REQUEST_VPN_PERMISSION = 41;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            finish();
            return;
        }
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_VPN_PERMISSION) {
            if (resultCode == RESULT_OK) {
                startVpnIfRulesExist();
            } else {
                finish();
            }
        }
    }

    private void handleIntent(Intent intent) {
        if (intent == null || intent.getAction() == null) {
            finish();
            return;
        }
        String action = intent.getAction();
        if (ACTION_TOGGLE.equals(action)) {
            VpnStatus status = VhostsService.getStatus();
            if (status.isRunning() || status.state == VpnStatus.State.STARTING
                    || status.state == VpnStatus.State.PREPARING) {
                VhostsService.stopVService(this);
                finish();
                return;
            }
            requestPermissionOrStart();
        } else if (ACTION_START.equals(action)) {
            requestPermissionOrStart();
        } else {
            finish();
        }
    }

    private void requestPermissionOrStart() {
        Intent prepare = VpnService.prepare(this);
        if (prepare != null) {
            startActivityForResult(prepare, REQUEST_VPN_PERMISSION);
        } else {
            startVpnIfRulesExist();
        }
    }

    private void startVpnIfRulesExist() {
        AppExecutors.io().execute(() -> {
            int enabled;
            try {
                enabled = RuleRepository.getInstance(getApplicationContext())
                        .queryRulesPage(new RuleRepository.RuleFilter(
                                HostRule.DEFAULT_PROFILE_ID, "", true, null), 1, 0)
                        .filteredCount;
            } catch (RuntimeException e) {
                enabled = 0;
            }
            final boolean hasRules = enabled > 0;
            runOnUiThread(() -> {
                if (hasRules) {
                    VhostsService.startVService(getApplicationContext());
                } else {
                    Toast.makeText(getApplicationContext(), R.string.no_enabled_rules,
                            Toast.LENGTH_LONG).show();
                    Intent open = new Intent(this, VhostsActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    startActivity(open);
                }
                finish();
            });
        });
    }
}
