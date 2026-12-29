/*
 ** Copyright 2015, Mohamed Naufal
 **
 ** Licensed under the Apache License, Version 2.0 (the "License");
 ** you may not use this file except in compliance with the License.
 ** You may obtain a copy of the License at
 **
 **     http://www.apache.org/licenses/LICENSE-2.0
 **
 ** Unless required by applicable law or agreed to in writing, software
 ** distributed under the License is distributed on an "AS IS" BASIS,
 ** WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 ** See the License for the specific language governing permissions and
 ** limitations under the License.
 */

package com.github.xfalcon.vhosts.vservice;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.widget.Toast;
import androidx.core.content.ContextCompat;
import com.github.xfalcon.vhosts.R;
import com.github.xfalcon.vhosts.SettingsFragment;
import com.github.xfalcon.vhosts.VhostsActivity;
import com.github.xfalcon.vhosts.data.HostRule;
import com.github.xfalcon.vhosts.data.HostsDatabase;
import com.github.xfalcon.vhosts.util.LogUtils;
import org.xbill.DNS.Address;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.Selector;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.ReentrantLock;


public class VhostsService extends VpnService {
    private static final String TAG = VhostsService.class.getSimpleName();
    private static final String NOTIFICATION_CHANNEL_ID = "vhosts_vpn_v2";
    private static final int NOTIFICATION_ID = 1;
    private static final String VPN_ADDRESS = "192.0.2.111";
    private static final String VPN_ADDRESS6 = "fe80:49b1:7e4f:def2:e91f:95bf:fbb6:1111";
    private static final String VPN_DNS6 = "2001:4860:4860::8888";

    public static final String BROADCAST_VPN_STATE = VhostsService.class.getName() + ".VPN_STATE";
    public static final String EXTRA_RUNNING = VhostsService.class.getName() + ".RUNNING";
    public static final String ACTION_CONNECT = VhostsService.class.getName() + ".START";
    public static final String ACTION_DISCONNECT = VhostsService.class.getName() + ".STOP";

    private static volatile boolean isRunning = false;
    private static volatile boolean isStarting = false;
    private final Object lifecycleLock = new Object();
    private volatile boolean shutdownRequested;
    private ParcelFileDescriptor vpnInterface = null;
    private Thread startThread;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private ConcurrentLinkedQueue<Packet> deviceToNetworkUDPQueue;
    private ConcurrentLinkedQueue<Packet> deviceToNetworkTCPQueue;
    private ConcurrentLinkedQueue<ByteBuffer> networkToDeviceQueue;
    private ExecutorService executorService;

    private Selector udpSelector;
    private Selector tcpSelector;
    private ReentrantLock udpSelectorLock;
    private ReentrantLock tcpSelectorLock;

    @Override
    public void onCreate() {
        super.onCreate();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    getString(R.string.vpn_notification_channel),
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription(getString(R.string.vpn_notification_channel_description));
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
        }
    }

    private Notification buildNotification() {
        Intent activityIntent = new Intent(this, VhostsActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(
                this,
                0,
                activityIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, NOTIFICATION_CHANNEL_ID)
                : new Notification.Builder(this);
        return builder
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(getString(R.string.runing_notice))
                .setContentText(getString(R.string.vpn_notification_description))
                .setContentIntent(contentIntent)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
    }

    private void startVpn() {
        try {
            if (!setupHosts()) {
                stopSelf();
                return;
            }
            if (shutdownRequested || Thread.currentThread().isInterrupted()) {
                return;
            }
            setupVPN();
            if (vpnInterface == null) {
                LogUtils.e(TAG, "Unable to establish VPN interface");
                stopSelf();
                return;
            }
            synchronized (lifecycleLock) {
                if (shutdownRequested) {
                    cleanup();
                    return;
                }
                udpSelector = Selector.open();
                tcpSelector = Selector.open();
                deviceToNetworkUDPQueue = new ConcurrentLinkedQueue<>();
                deviceToNetworkTCPQueue = new ConcurrentLinkedQueue<>();
                networkToDeviceQueue = new ConcurrentLinkedQueue<>();
                udpSelectorLock = new ReentrantLock();
                tcpSelectorLock = new ReentrantLock();
                executorService = Executors.newFixedThreadPool(5);
                executorService.submit(new UDPInput(networkToDeviceQueue, udpSelector, udpSelectorLock));
                executorService.submit(new UDPOutput(deviceToNetworkUDPQueue, networkToDeviceQueue, udpSelector, udpSelectorLock, this));
                executorService.submit(new TCPInput(networkToDeviceQueue, tcpSelector, tcpSelectorLock));
                executorService.submit(new TCPOutput(deviceToNetworkTCPQueue, networkToDeviceQueue, tcpSelector, tcpSelectorLock, this));
                executorService.submit(new VPNRunnable(vpnInterface.getFileDescriptor(),
                        deviceToNetworkUDPQueue, deviceToNetworkTCPQueue, networkToDeviceQueue));
                isRunning = true;
            }
            sendVpnState(true);
            LogUtils.i(TAG, "Started");
        } catch (Exception e) {
            LogUtils.e(TAG, "Error starting service", e);
            stopSelf();
        } finally {
            isStarting = false;
            startThread = null;
        }
    }


    private boolean setupHosts() {
        try {
            List<HostRule> rules = HostsDatabase.getInstance(this).getEnabledHosts();
            int count = DnsChange.loadHostRules(rules);
            if (count == 0) {
                showToast(R.string.no_enabled_rules);
                return false;
            }
            return true;
        } catch (Exception e) {
            showToast(R.string.no_enabled_rules);
            LogUtils.e(TAG, "error setup host rules from database", e);
            return false;
        }
    }

    /**
     * Reloads enabled rules from SQLite into the running DNS map without
     * restarting the VPN interface. No-op when the service is not running.
     */
    public static void reloadHostsIfRunning(Context context) {
        if (!isRunning) {
            return;
        }
        Context appContext = context.getApplicationContext();
        new Thread(() -> {
            try {
                List<HostRule> rules = HostsDatabase.getInstance(appContext).getEnabledHosts();
                int count = DnsChange.loadHostRules(rules);
                LogUtils.d(TAG, "Reloaded host rules: " + count);
            } catch (Exception e) {
                LogUtils.e(TAG, "Failed to reload host rules", e);
            }
        }, "VhostsService-reload").start();
    }

    private void showToast(int messageRes) {
        mainHandler.post(() -> Toast.makeText(getApplicationContext(), messageRes, Toast.LENGTH_LONG).show());
    }

    private void setupVPN() {
        if (vpnInterface == null) {
            Builder builder = new Builder();
            builder.addAddress(VPN_ADDRESS, 32);
            builder.addAddress(VPN_ADDRESS6, 128);


            SharedPreferences settings = androidx.preference.PreferenceManager.getDefaultSharedPreferences(this);
            String defaultDns4 = getString(R.string.dns_server);
            boolean isCustomDns = settings.getBoolean(SettingsFragment.IS_CUS_DNS, false);
            String vpnDns4 = defaultDns4;
            if (isCustomDns) {
                vpnDns4 = settings.getString(SettingsFragment.IPV4_DNS, defaultDns4);
                try {
                    Address.getByAddress(vpnDns4);
                } catch (Exception e) {
                    vpnDns4 = defaultDns4;
                    LogUtils.e(TAG, e.getMessage(), e);
                }
            }

            LogUtils.d(TAG, "use dns:" + vpnDns4);
            builder.addRoute(vpnDns4, 32);
            builder.addRoute(VPN_DNS6, 128);
            builder.addDnsServer(vpnDns4);
            builder.addDnsServer(VPN_DNS6);
            String[] disallowedApplications = {"com.android.vending", "com.google.android.apps.docs", "com.google.android.apps.photos", "com.google.android.gm", "com.google.android.apps.translate"};
            for (String packageName : disallowedApplications) {
                try {
                    builder.addDisallowedApplication(packageName);
                } catch (PackageManager.NameNotFoundException e) {
                    LogUtils.d(TAG, "Disallowed package is not installed: " + packageName);
                }
            }
            PendingIntent configureIntent = PendingIntent.getActivity(
                    this,
                    0,
                    new Intent(this, VhostsActivity.class),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
            );
            vpnInterface = builder
                    .setSession(getString(R.string.app_name))
                    .setConfigureIntent(configureIntent)
                    .establish();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_DISCONNECT.equals(intent.getAction())) {
            shutdown();
            stopSelf();
            return START_NOT_STICKY;
        }

        startForeground(NOTIFICATION_ID, buildNotification());
        if (!isRunning && !isStarting) {
            synchronized (lifecycleLock) {
                shutdownRequested = false;
                isStarting = true;
            }
            startThread = new Thread(this::startVpn, "VhostsService-start");
            startThread.start();
        }
        return START_STICKY;
    }

    public static boolean isRunning() {

        return isRunning;
    }

    public static boolean startVService(Context context) {
        if (VhostsService.prepare(context) != null) {
            LogUtils.w(TAG, "VPN permission has not been granted");
            return false;
        }
        try {
            ContextCompat.startForegroundService(
                    context,
                    new Intent(context, VhostsService.class).setAction(ACTION_CONNECT)
            );
            return true;
        } catch (RuntimeException e) {
            LogUtils.e(TAG, "Not allowed to start service Intent", e);
            return false;
        }
    }

    public static void stopVService(Context context) {
        context.stopService(new Intent(context, VhostsService.class));
    }

    private void shutdown() {
        boolean wasActive;
        synchronized (lifecycleLock) {
            shutdownRequested = true;
            Thread thread = startThread;
            if (thread != null) {
                thread.interrupt();
            }
            if (executorService != null) {
                executorService.shutdownNow();
                executorService = null;
            }
            wasActive = isRunning || isStarting;
            isRunning = false;
            isStarting = false;
            cleanup();
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            //noinspection deprecation
            stopForeground(true);
        }
        if (wasActive) {
            sendVpnState(false);
        }
        LogUtils.d(TAG, "Stopping");
    }

    private void sendVpnState(boolean running) {
        Intent stateIntent = new Intent(BROADCAST_VPN_STATE)
                .setPackage(getPackageName())
                .putExtra(EXTRA_RUNNING, running);
        sendBroadcast(stateIntent);
    }

    @Override
    public void onRevoke() {
        stopSelf();
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }

    private void cleanup() {
        udpSelectorLock = null;
        tcpSelectorLock = null;
        deviceToNetworkTCPQueue = null;
        deviceToNetworkUDPQueue = null;
        networkToDeviceQueue = null;
        ByteBufferPool.clear();
        closeResources(udpSelector, tcpSelector, vpnInterface);
        udpSelector = null;
        tcpSelector = null;
        vpnInterface = null;
    }

    // TODO: Move this to a "utils" class for reuse
    private static void closeResources(Closeable... resources) {
        for (Closeable resource : resources) {
            if (resource == null) {
                continue;
            }
            try {
                resource.close();
            } catch (Exception e) {
                LogUtils.e(TAG, e.toString(), e);
            }
        }
    }

    private static class VPNRunnable implements Runnable {
        private static final String TAG = VPNRunnable.class.getSimpleName();

        private FileDescriptor vpnFileDescriptor;

        private ConcurrentLinkedQueue<Packet> deviceToNetworkUDPQueue;
        private ConcurrentLinkedQueue<Packet> deviceToNetworkTCPQueue;
        private ConcurrentLinkedQueue<ByteBuffer> networkToDeviceQueue;

        public VPNRunnable(FileDescriptor vpnFileDescriptor,
                           ConcurrentLinkedQueue<Packet> deviceToNetworkUDPQueue,
                           ConcurrentLinkedQueue<Packet> deviceToNetworkTCPQueue,
                           ConcurrentLinkedQueue<ByteBuffer> networkToDeviceQueue) {
            this.vpnFileDescriptor = vpnFileDescriptor;
            this.deviceToNetworkUDPQueue = deviceToNetworkUDPQueue;
            this.deviceToNetworkTCPQueue = deviceToNetworkTCPQueue;
            this.networkToDeviceQueue = networkToDeviceQueue;
        }

        @Override
        public void run() {
            LogUtils.i(TAG, "Started");

            FileChannel vpnInput = new FileInputStream(vpnFileDescriptor).getChannel();
            FileChannel vpnOutput = new FileOutputStream(vpnFileDescriptor).getChannel();
            try {
                ByteBuffer bufferToNetwork = null;
                boolean dataSent = true;
                boolean dataReceived;
                while (!Thread.interrupted()) {
                    if (dataSent)
                        bufferToNetwork = ByteBufferPool.acquire();
                    else
                        bufferToNetwork.clear();

                    // TODO: Block when not connected
                    int readBytes = vpnInput.read(bufferToNetwork);
                    if (readBytes > 0) {
                        dataSent = true;
                        bufferToNetwork.flip();
                        Packet packet = new Packet(bufferToNetwork);
                        if (packet.isUDP()) {
                            deviceToNetworkUDPQueue.offer(packet);
                        } else if (packet.isTCP()) {
                            deviceToNetworkTCPQueue.offer(packet);
                        } else {
                            LogUtils.w(TAG, "Unknown packet type");
                            dataSent = false;
                        }
                    } else {
                        dataSent = false;
                    }
                    ByteBuffer bufferFromNetwork = networkToDeviceQueue.poll();
                    if (bufferFromNetwork != null) {
                        bufferFromNetwork.flip();
                        while (bufferFromNetwork.hasRemaining())
                            try {
                                vpnOutput.write(bufferFromNetwork);
                            } catch (Exception e) {
                                LogUtils.e(TAG, e.toString(), e);
                                break;
                            }
                        dataReceived = true;
                        ByteBufferPool.release(bufferFromNetwork);
                    } else {
                        dataReceived = false;
                    }

                    // TODO: Sleep-looping is not very battery-friendly, consider blocking instead
                    // Confirm if throughput with ConcurrentQueue is really higher compared to BlockingQueue
                    if (!dataSent && !dataReceived)
                        Thread.sleep(11);
                }
            } catch (InterruptedException e) {
                LogUtils.i(TAG, "Stopping");
            } catch (IOException e) {
                LogUtils.w(TAG, e.toString(), e);
            } finally {
                closeResources(vpnInput, vpnOutput);
            }
        }
    }

}
