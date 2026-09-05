package com.github.xfalcon.vhosts;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.widget.Button;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import androidx.core.content.ContextCompat;
import androidx.preference.PreferenceManager;

import com.github.xfalcon.vhosts.util.LogUtils;
import com.github.xfalcon.vhosts.util.UiUtils;
import com.github.xfalcon.vhosts.vservice.VhostsService;
import com.google.firebase.analytics.FirebaseAnalytics;

import java.io.InputStream;

public class VhostsActivity extends AppCompatActivity {
    public static final String EXTRA_START_VPN = "com.github.xfalcon.vhosts.extra.START_VPN";
    public static final String EXTRA_TOGGLE_VPN = "com.github.xfalcon.vhosts.extra.TOGGLE_VPN";
    private static final String TAG = VhostsActivity.class.getSimpleName();

    private SwitchCompat vpnButton;
    private Button selectHosts;
    private Button bootButton;
    private boolean updatingUi;
    private boolean receiverRegistered;

    private final ActivityResultLauncher<String[]> openDocumentLauncher = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), this::setUriByPrefs
    );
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
        UiUtils.applySystemBarInsets(this, findViewById(R.id.activity_main));
        LogUtils.context = getApplicationContext();
        FirebaseAnalytics.getInstance(this);

        vpnButton = findViewById(R.id.button_start_vpn);
        selectHosts = findViewById(R.id.button_select_hosts);
        bootButton = findViewById(R.id.fab_boot);

        if (checkHostUri() < 0) {
            selectHosts.setText(R.string.select_hosts);
        }
        updateBootButton();
        updateVpnUi(VhostsService.isRunning());

        vpnButton.setOnCheckedChangeListener((button, checked) -> {
            if (updatingUi) {
                return;
            }
            if (checked) {
                if (checkHostUri() < 0) {
                    showHostsRequiredDialog();
                } else {
                    startVpn();
                }
            } else {
                shutdownVpn();
            }
        });
        selectHosts.setOnClickListener(view -> selectFile());
        selectHosts.setOnLongClickListener(view -> {
            startActivity(new Intent(this, SettingsActivity.class));
            return true;
        });
        findViewById(R.id.fab_setting).setOnClickListener(
                view -> startActivity(new Intent(this, SettingsActivity.class))
        );
        bootButton.setOnClickListener(view -> {
            BootReceiver.setEnabled(this, !BootReceiver.getEnabled(this));
            updateBootButton();
        });
        findViewById(R.id.fab_donation).setOnClickListener(
                view -> startActivity(new Intent(this, DonationActivity.class))
        );

        handleLaunchIntent(getIntent());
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
            if (checkHostUri() < 0) {
                showHostsRequiredDialog();
            } else {
                startVpn();
            }
        }
    }

    private void selectFile() {
        try {
            openDocumentLauncher.launch(new String[]{"text/*", "application/octet-stream", "*/*"});
        } catch (RuntimeException e) {
            Toast.makeText(this, R.string.file_select_error, Toast.LENGTH_LONG).show();
            LogUtils.e(TAG, "Unable to open the system document picker", e);
            PreferenceManager.getDefaultSharedPreferences(this)
                    .edit().putBoolean(SettingsFragment.IS_NET, true).apply();
            startActivity(new Intent(this, SettingsActivity.class));
        }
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

    private int checkHostUri() {
        SharedPreferences settings = PreferenceManager.getDefaultSharedPreferences(this);
        if (settings.getBoolean(SettingsFragment.IS_NET, false)) {
            try (InputStream ignored = openFileInput(SettingsFragment.NET_HOST_FILE)) {
                return 2;
            } catch (Exception e) {
                LogUtils.e(TAG, "Network hosts file not found", e);
                return -2;
            }
        }
        String uriValue = settings.getString(SettingsFragment.HOSTS_URI, null);
        if (uriValue == null) {
            return -1;
        }
        try (InputStream ignored = getContentResolver().openInputStream(Uri.parse(uriValue))) {
            return ignored == null ? -1 : 1;
        } catch (Exception e) {
            LogUtils.e(TAG, "Local hosts file not found", e);
            return -1;
        }
    }

    private void setUriByPrefs(Uri uri) {
        if (uri == null) {
            return;
        }
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            PreferenceManager.getDefaultSharedPreferences(this).edit()
                    .putString(SettingsFragment.HOSTS_URI, uri.toString())
                    .putBoolean(SettingsFragment.IS_NET, false)
                    .apply();
            if (checkHostUri() == 1) {
                selectHosts.setText(R.string.re_select_hosts);
                updateVpnUi(false);
            } else {
                Toast.makeText(this, R.string.permission_error, Toast.LENGTH_LONG).show();
            }
        } catch (SecurityException e) {
            Toast.makeText(this, R.string.permission_error, Toast.LENGTH_LONG).show();
            LogUtils.e(TAG, "Unable to persist document permission", e);
        }
    }

    private void updateVpnUi(boolean running) {
        if (vpnButton == null) {
            return;
        }
        updatingUi = true;
        vpnButton.setChecked(running);
        vpnButton.setText(running ? R.string.stop_vpn : R.string.start_vpn);
        selectHosts.setEnabled(!running);
        selectHosts.setAlpha(running ? 0.5f : 1.0f);
        updatingUi = false;
        QuickStartWidget.updateAll(this);
    }

    private void updateBootButton() {
        bootButton.setText(BootReceiver.getEnabled(this) ? R.string.boot_enabled : R.string.boot_disabled);
    }

    private void showHostsRequiredDialog() {
        updateVpnUi(false);
        new AlertDialog.Builder(this)
                .setCancelable(false)
                .setTitle(R.string.dialog_title)
                .setMessage(R.string.dialog_message)
                .setPositiveButton(R.string.dialog_confirm, (dialog, which) -> selectFile())
                .setNegativeButton(R.string.dialog_cancel, null)
                .show();
    }
}
