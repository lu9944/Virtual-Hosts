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
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.Network;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.widget.Toast;

import androidx.core.content.ContextCompat;

import com.github.xfalcon.vhosts.QuickStartWidget;
import com.github.xfalcon.vhosts.R;
import com.github.xfalcon.vhosts.VhostsActivity;
import com.github.xfalcon.vhosts.core.AppScopeConfig;
import com.github.xfalcon.vhosts.core.NetworkState;
import com.github.xfalcon.vhosts.core.ReloadCoordinator;
import com.github.xfalcon.vhosts.core.RuleSnapshot;
import com.github.xfalcon.vhosts.core.RuntimeMetrics;
import com.github.xfalcon.vhosts.core.UpstreamConfig;
import com.github.xfalcon.vhosts.core.VpnStateMachine;
import com.github.xfalcon.vhosts.core.VpnStatus;
import com.github.xfalcon.vhosts.data.HostRule;
import com.github.xfalcon.vhosts.data.RuleRepository;
import com.github.xfalcon.vhosts.data.VhostsSettings;
import com.github.xfalcon.vhosts.network.NetworkMonitor;
import com.github.xfalcon.vhosts.network.UpstreamResolver;
import com.github.xfalcon.vhosts.util.LogUtils;

import java.io.FileDescriptor;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

public class VhostsService extends VpnService {
    private static final String TAG = VhostsService.class.getSimpleName();
    private static final String NOTIFICATION_CHANNEL_ID = "vhosts_vpn_v2";
    private static final int NOTIFICATION_ID = 1;

    private static final String VPN_ADDRESS = "192.0.2.111";
    private static final String VPN_ADDRESS6 = "fe80:49b1:7e4f:def2:e91f:95bf:fbb6:1111";
    /**
     * Dedicated VPN-local DNS ingress addresses. Only these virtual addresses
     * are routed into the TUN; real upstream DNS servers are never added to the
     * VPN routes so other services on those IPs stay untouched.
     */
    public static final String VIRTUAL_DNS_V4 = "10.111.222.53";
    public static final String VIRTUAL_DNS_V6 = "fd00:111:222::53";

    public static final String BROADCAST_VPN_STATE =
            VhostsService.class.getName() + ".VPN_STATE";
    public static final String EXTRA_RUNNING = VhostsService.class.getName() + ".RUNNING";
    public static final String EXTRA_STATE = VhostsService.class.getName() + ".STATE";
    public static final String ACTION_CONNECT = VhostsService.class.getName() + ".START";
    public static final String ACTION_DISCONNECT = VhostsService.class.getName() + ".STOP";
    public static final String ACTION_REBUILD = VhostsService.class.getName() + ".REBUILD";
    public static final String EXTRA_SILENT = VhostsService.class.getName() + ".SILENT";

    private static final Object STATIC_LOCK = new Object();
    private static volatile VhostsService instance;
    private static volatile VpnStatus status = VpnStatus.stopped("");
    private static final RuntimeMetrics METRICS = new RuntimeMetrics();

    private final Object lifecycleLock = new Object();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final VpnStateMachine stateMachine = new VpnStateMachine();
    private NotificationManager notificationManager;
    private ExecutorService reloadExecutor;
    private ReloadCoordinator reloadCoordinator;
    private Session currentSession;
    private Thread startThread;
    private boolean silentStart;
    private boolean destroyed;

    public static final class Session {
        final long sessionId;
        final RuntimeMetrics metrics = METRICS;
        volatile boolean stopping;
        volatile boolean closed;
        volatile RuleSnapshot initialSnapshot;
        volatile DnsEngine engine;
        volatile UpstreamResolver upstream;
        volatile NetworkMonitor monitor;
        volatile NetworkState networkState;
        volatile ParcelFileDescriptor vpnInterface;
        volatile SelectorHolder selectors;
        volatile BlockingQueue<Packet> deviceToNetworkUDPQueue;
        volatile BlockingQueue<Packet> deviceToNetworkTCPQueue;
        volatile BlockingQueue<ByteBuffer> networkToDeviceQueue;
        volatile ExecutorService executor;
        volatile DnsTcpProxy dnsTcpProxy;
        volatile ReentrantLock udpSelectorLock;
        volatile ReentrantLock tcpSelectorLock;
        volatile String appScopeDescription = "";
        volatile String upstreamDescription = "";
        volatile String retryStatus = "";
        volatile long appliedRevision = -1L;
        volatile String lastFailure = "";

        Session(long sessionId) {
            this.sessionId = sessionId;
        }

        void close() {
            synchronized (this) {
                if (closed) {
                    return;
                }
                closed = true;
                stopping = true;
            }
            if (monitor != null) {
                monitor.stop();
            }
            if (upstream != null) {
                upstream.close();
            }
            if (dnsTcpProxy != null) {
                dnsTcpProxy.closeAll();
            }
            SelectorHolder holder = selectors;
            if (holder != null) {
                if (holder.udpSelector != null) {
                    holder.udpSelector.wakeup();
                    try {
                        holder.udpSelector.close();
                    } catch (IOException ignored) {
                        // Ignore.
                    }
                }
                if (holder.tcpSelector != null) {
                    holder.tcpSelector.wakeup();
                    try {
                        holder.tcpSelector.close();
                    } catch (IOException ignored) {
                        // Ignore.
                    }
                }
            }
            ExecutorService executor = this.executor;
            if (executor != null) {
                executor.shutdownNow();
            }
            ParcelFileDescriptor vpn = vpnInterface;
            if (vpn != null) {
                try {
                    vpn.close();
                } catch (IOException ignored) {
                    // Ignore.
                }
            }
            drainPacketQueue(deviceToNetworkUDPQueue);
            drainPacketQueue(deviceToNetworkTCPQueue);
            drainBufferQueue(networkToDeviceQueue);
            TCB.closeAll();
            LogUtils.i(TAG, "Closed session " + sessionId);
        }
    }

    private static void drainPacketQueue(BlockingQueue<Packet> queue) {
        if (queue == null) {
            return;
        }
        Packet packet;
        while ((packet = queue.poll()) != null) {
            if (packet.backingBuffer != null) {
                ByteBufferPool.release(packet.backingBuffer);
                packet.backingBuffer = null;
            }
        }
    }

    private static void drainBufferQueue(BlockingQueue<ByteBuffer> queue) {
        if (queue == null) {
            return;
        }
        ByteBuffer buffer;
        while ((buffer = queue.poll()) != null) {
            ByteBufferPool.release(buffer);
        }
    }

    private static final class SelectorHolder {
        volatile java.nio.channels.Selector udpSelector;
        volatile java.nio.channels.Selector tcpSelector;
    }

    public static VpnStatus getStatus() {
        return status;
    }

    public static RuntimeMetrics getMetrics() {
        return METRICS;
    }

    public static boolean isRunning() {
        return status.state == VpnStatus.State.RUNNING;
    }

    public static boolean isStarting() {
        return status.state == VpnStatus.State.STARTING
                || status.state == VpnStatus.State.PREPARING
                || status.state == VpnStatus.State.STOPPING;
    }

    public static long getAppliedRevision() {
        return status.appliedRevision;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        LogUtils.init(this);
        notificationManager = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    getString(R.string.vpn_notification_channel),
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription(getString(R.string.vpn_notification_channel_description));
            notificationManager.createNotificationChannel(channel);
        }
        reloadExecutor = Executors.newSingleThreadExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, "vhosts-reload");
                thread.setDaemon(true);
                return thread;
            }
        });
        reloadCoordinator = new ReloadCoordinator(reloadExecutor,
                new ReloadCoordinator.SnapshotLoader() {
                    @Override
                    public RuleSnapshot load() {
                        return RuleRepository.getInstance(getApplicationContext()).loadSnapshot();
                    }
                },
                new ReloadCoordinator.SnapshotApplier() {
                    @Override
                    public boolean apply(RuleSnapshot snapshot) {
                        return applySnapshotFromCoordinator(snapshot);
                    }
                },
                new ReloadCoordinator.Listener() {
                    @Override
                    public void onApplied(RuleSnapshot snapshot) {
                        handleSnapshotApplied(snapshot);
                    }

                    @Override
                    public void onFailed(long requestedRevision, Exception error,
                                         RuleSnapshot retained) {
                        handleSnapshotFailed(error, retained);
                    }
                });
        synchronized (STATIC_LOCK) {
            instance = this;
        }
    }

    private Notification buildNotification() {
        Intent activityIntent = new Intent(this, VhostsActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(this, 0,
                activityIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, NOTIFICATION_CHANNEL_ID)
                : new Notification.Builder(this);
        String text = status.message.isEmpty()
                ? getString(R.string.vpn_notification_description) : status.message;
        return builder
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(getString(R.string.runing_notice))
                .setContentText(text)
                .setContentIntent(contentIntent)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
    }

    private void startForegroundCompat() {
        Notification notification = buildNotification();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void publishStatus(VpnStatus newStatus) {
        status = newStatus;
        Intent stateIntent = new Intent(BROADCAST_VPN_STATE)
                .setPackage(getPackageName())
                .putExtra(EXTRA_RUNNING, newStatus.isRunning())
                .putExtra(EXTRA_STATE, newStatus.state.name());
        sendBroadcast(stateIntent);
        if (notificationManager != null) {
            try {
                notificationManager.notify(NOTIFICATION_ID, buildNotification());
            } catch (RuntimeException ignored) {
                // Notification permission may be denied; VPN state still works.
            }
        }
        if (newStatus.isRunning()) {
            mainHandler.post(() -> QuickStartWidget.updateAll(this));
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_DISCONNECT.equals(intent.getAction())) {
            stopSession(getString(R.string.vpn_status_stopped), true);
            return START_NOT_STICKY;
        }
        silentStart = intent != null && intent.getBooleanExtra(EXTRA_SILENT, false);
        startForegroundCompat();
        if (intent != null && ACTION_REBUILD.equals(intent.getAction())) {
            stopSessionInternal(false, getString(R.string.vpn_status_stopped));
            startNewSession();
            return START_STICKY;
        }
        startNewSession();
        return START_STICKY;
    }

    private void startNewSession() {
        synchronized (lifecycleLock) {
            if (status.state == VpnStatus.State.STARTING
                    || status.state == VpnStatus.State.RUNNING
                    || (currentSession != null && !currentSession.stopping
                    && (status.state == VpnStatus.State.STARTING
                    || status.state == VpnStatus.State.RUNNING))) {
                return; // Duplicate start requests merge into the active session.
            }
            long sessionId = stateMachine.beginStart();
            VpnStatus starting = new VpnStatus(VpnStatus.State.STARTING, sessionId,
                    getString(R.string.vpn_status_starting), 0,
                    status.savedRevision, -1L, "", "", "", "", false);
            publishStatus(starting);
            Thread thread = new Thread(() -> startSessionWork(sessionId),
                    "vhosts-start-" + sessionId);
            startThread = thread;
            thread.start();
        }
    }

    private boolean isSessionActive(Session session) {
        if (session == null || session.stopping) {
            return false;
        }
        synchronized (lifecycleLock) {
            return !destroyed && currentSession == session
                    && stateMachine.isCurrentSession(session.sessionId)
                    && (stateMachine.getState() == VpnStatus.State.STARTING
                    || stateMachine.getState() == VpnStatus.State.RUNNING);
        }
    }

    private void startSessionWork(long sessionId) {
        Session session = new Session(sessionId);
        synchronized (lifecycleLock) {
            if (destroyed || !stateMachine.isCurrentSession(sessionId)
                    || stateMachine.getState() != VpnStatus.State.STARTING) {
                return;
            }
            currentSession = session;
        }
        try {
            RuleRepository repository = RuleRepository.getInstance(getApplicationContext());
            RuleSnapshot snapshot = repository.loadSnapshot();
            session.initialSnapshot = snapshot;
            session.appliedRevision = snapshot.getRevision();
            if (session.stopping || !stateMachine.isCurrentSession(sessionId)) {
                return;
            }
            if (snapshot.getEnabledRuleCount() == 0) {
                failStart(session, getString(R.string.no_enabled_rules), true);
                return;
            }
            UpstreamConfig upstreamConfig = VhostsSettings.getUpstreamConfig(this);
            if (!upstreamConfig.isValid()) {
                failStart(session, getString(R.string.upstream_config_invalid), true);
                return;
            }
            NetworkMonitor monitor = new NetworkMonitor(this, state -> {
                UpstreamResolver resolver = session.upstream;
                if (resolver != null) {
                    resolver.updateNetwork(state);
                }
                session.networkState = state;
                session.upstreamDescription = session.upstream == null
                        ? "" : session.upstream.describeUpstream();
                session.retryStatus = describeRetryState(session);
                refreshRuntimeStatus(session);
            });
            session.monitor = monitor;
            UpstreamResolver upstream = new UpstreamResolver(monitor,
                    new UpstreamResolver.Protector() {
                        @Override
                        public boolean protect(Socket socket) {
                            return VhostsService.this.protect(socket);
                        }

                        @Override
                        public boolean protect(DatagramSocket socket) {
                            return VhostsService.this.protect(socket);
                        }
                    }, METRICS);
            session.upstream = upstream;
            upstream.updateConfig(upstreamConfig);
            DnsEngine engine = new DnsEngine(upstream, METRICS);
            engine.installSnapshot(snapshot);
            session.engine = engine;
            monitor.start();
            NetworkState initialState = monitor.getCurrentState();
            upstream.updateNetwork(initialState);
            session.networkState = initialState;
            session.upstreamDescription = upstream.describeUpstream();
            if (initialState.isPrivateDnsStrict()
                    && upstreamConfig.getMode() == UpstreamConfig.Mode.CUSTOM) {
                failStart(session, getString(R.string.private_dns_incompatible), true);
                return;
            }
            session.retryStatus = describeRetryState(session);
            if (!isSessionActive(session)) {
                session.close();
                return;
            }
            ParcelFileDescriptor vpn = establishVpn(session);
            if (vpn == null) {
                failStart(session, getString(R.string.vpn_establish_failed), true);
                return;
            }
            synchronized (session) {
                if (session.closed || session.stopping
                        || !stateMachine.isCurrentSession(sessionId)) {
                    try {
                        vpn.close();
                    } catch (IOException ignored) {
                        // Ignore.
                    }
                    return;
                }
                session.vpnInterface = vpn;
            }
            if (!isSessionActive(session)) {
                session.close();
                return;
            }
            session.deviceToNetworkUDPQueue =
                    new ArrayBlockingQueue<>(QueueUtils.CAPACITY);
            session.deviceToNetworkTCPQueue =
                    new ArrayBlockingQueue<>(QueueUtils.CAPACITY);
            session.networkToDeviceQueue =
                    new ArrayBlockingQueue<>(QueueUtils.CAPACITY);
            session.udpSelectorLock = new ReentrantLock();
            session.tcpSelectorLock = new ReentrantLock();
            SelectorHolder holder = new SelectorHolder();
            holder.udpSelector = java.nio.channels.Selector.open();
            holder.tcpSelector = java.nio.channels.Selector.open();
            ExecutorService workers = Executors.newFixedThreadPool(6,
                    namedFactory("vhosts-worker-" + sessionId + "-"));
            synchronized (session) {
                if (session.closed || session.stopping) {
                    closeQuietly(holder.udpSelector);
                    closeQuietly(holder.tcpSelector);
                    workers.shutdownNow();
                    return;
                }
                session.selectors = holder;
                session.dnsTcpProxy = new DnsTcpProxy();
                session.executor = workers;
            }
            if (!isSessionActive(session)) {
                session.close();
                return;
            }
            FileDescriptor fd = vpn.getFileDescriptor();
            submitWorker(session, "tun-reader", new TunReader(fd,
                    session.deviceToNetworkUDPQueue, session.deviceToNetworkTCPQueue, METRICS));
            submitWorker(session, "tun-writer", new TunWriter(fd,
                    session.networkToDeviceQueue, METRICS));
            submitWorker(session, "udp-input", new UDPInput(session.networkToDeviceQueue,
                    holder.udpSelector, session.udpSelectorLock, METRICS));
            submitWorker(session, "udp-output", new UDPOutput(session.deviceToNetworkUDPQueue,
                    session.networkToDeviceQueue, holder.udpSelector,
                    session.udpSelectorLock, this, engine, METRICS));
            submitWorker(session, "tcp-input", new TCPInput(session.networkToDeviceQueue,
                    holder.tcpSelector, session.tcpSelectorLock, METRICS));
            submitWorker(session, "tcp-output", new TCPOutput(session.deviceToNetworkTCPQueue,
                    session.networkToDeviceQueue, holder.tcpSelector,
                    session.tcpSelectorLock, this, engine, session.dnsTcpProxy, METRICS));
            if (!isSessionActive(session)) {
                session.close();
                return;
            }
            if (!stateMachine.markRunning(sessionId)) {
                failStart(session, getString(R.string.vpn_establish_failed), true);
                return;
            }
            RuleSnapshot live = engine.getSnapshot();
            VpnStatus running = new VpnStatus(VpnStatus.State.RUNNING, sessionId,
                    getString(R.string.vpn_status_running), live.getEnabledRuleCount(),
                    live.getRevision(), live.getRevision(),
                    session.upstreamDescription,
                    initialState == null ? "" : initialState.summary(),
                    session.appScopeDescription, session.retryStatus, false);
            publishStatus(running);
            reloadCoordinator.startSession(sessionId, snapshot.getProfileId());
            LogUtils.i(TAG, "Started session " + sessionId);
        } catch (Exception e) {
            if (session.stopping || !stateMachine.isCurrentSession(sessionId)) {
                session.close();
                return;
            }
            LogUtils.e(TAG, "Start failed: " + e.getClass().getSimpleName());
            failStart(session, mapStartError(e), true);
        } finally {
            synchronized (lifecycleLock) {
                if (startThread == Thread.currentThread()) {
                    startThread = null;
                }
            }
        }
    }

    private static void closeQuietly(java.io.Closeable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (IOException ignored) {
            // Ignore.
        }
    }

    private void submitWorker(final Session session, final String name, final Runnable task) {
        session.executor.submit(new Runnable() {
            @Override
            public void run() {
                try {
                    task.run();
                    if (!session.stopping && !Thread.currentThread().isInterrupted()) {
                        mainHandler.post(() -> onWorkerFailed(session, name));
                    }
                } catch (Throwable t) {
                    if (!session.stopping) {
                        LogUtils.e(TAG, "Worker failed: " + name + " "
                                + t.getClass().getSimpleName());
                        mainHandler.post(() -> onWorkerFailed(session, name));
                    }
                }
            }
        });
    }

    private ThreadFactory namedFactory(final String prefix) {
        return new ThreadFactory() {
            private int count;

            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, prefix + (++count));
                thread.setDaemon(true);
                return thread;
            }
        };
    }

    private ParcelFileDescriptor establishVpn(Session session) throws IOException {
        Builder builder = new Builder();
        builder.addAddress(VPN_ADDRESS, 32);
        builder.addAddress(VPN_ADDRESS6, 128);
        builder.addDnsServer(VIRTUAL_DNS_V4);
        builder.addDnsServer(VIRTUAL_DNS_V6);
        builder.addRoute(VIRTUAL_DNS_V4, 32);
        builder.addRoute(VIRTUAL_DNS_V6, 128);

        AppScopeConfig scope = VhostsSettings.getAppScope(this);
        Set<String> installed = new HashSet<>();
        for (AppScopeConfig.AppEntry entry : scope.getEntries()) {
            try {
                getPackageManager().getPackageInfo(entry.packageName, 0);
                installed.add(entry.packageName);
            } catch (PackageManager.NameNotFoundException ignored) {
                // Uninstalled app: ignore.
            }
        }
        AppScopeConfig.Resolution resolution = scope.resolve(installed);
        if (resolution.requiresReselection) {
            throw new VpnScopeException(getString(R.string.app_scope_reselect_required));
        }
        if (resolution.mode == AppScopeConfig.Mode.SELECTED) {
            int added = 0;
            for (String packageName : resolution.packages) {
                try {
                    builder.addAllowedApplication(packageName);
                    added++;
                } catch (PackageManager.NameNotFoundException ignored) {
                    // App was uninstalled after resolution; do not widen scope.
                }
            }
            if (added == 0) {
                throw new VpnScopeException(getString(R.string.app_scope_reselect_required));
            }
        } else if (resolution.mode == AppScopeConfig.Mode.EXCLUDED) {
            for (String packageName : resolution.packages) {
                try {
                    builder.addDisallowedApplication(packageName);
                } catch (PackageManager.NameNotFoundException ignored) {
                    // Already filtered.
                }
            }
        }
        String scopeDescription = resolution.mode == AppScopeConfig.Mode.ALL
                ? getString(R.string.app_scope_all)
                : resolution.mode == AppScopeConfig.Mode.SELECTED
                ? getString(R.string.app_scope_selected_count, resolution.packages.size())
                : getString(R.string.app_scope_excluded_count, resolution.packages.size());
        if (resolution.excludedListBecameEmpty) {
            scopeDescription = getString(R.string.app_scope_excluded_became_all);
        }
        session.appScopeDescription = scopeDescription;

        PendingIntent configureIntent = PendingIntent.getActivity(this, 0,
                new Intent(this, VhostsActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        ParcelFileDescriptor descriptor = builder
                .setSession(getString(R.string.app_name))
                .setConfigureIntent(configureIntent)
                .establish();
        if (descriptor == null) {
            throw new IOException("establish returned null");
        }
        return descriptor;
    }

    private static final class VpnScopeException extends IOException {
        VpnScopeException(String message) {
            super(message);
        }
    }

    private String mapStartError(Exception e) {
        if (e instanceof VpnScopeException) {
            return e.getMessage();
        }
        if (e instanceof SecurityException) {
            return getString(R.string.vpn_permission_revoked);
        }
        return getString(R.string.vpn_establish_failed);
    }

    private void refreshRuntimeStatus(final Session session) {
        mainHandler.post(() -> {
            synchronized (lifecycleLock) {
                if (currentSession != session || session.stopping) {
                    return;
                }
                VpnStatus current = status;
                if (current.state != VpnStatus.State.RUNNING
                        && current.state != VpnStatus.State.STARTING) {
                    return;
                }
                NetworkState state = session.networkState;
                VpnStatus updated = current
                        .withRuntimeInfo(session.upstreamDescription,
                                state == null ? "" : state.summary(),
                                session.appScopeDescription,
                                session.retryStatus, current.canRetry);
                publishStatus(updated);
            }
        });
    }

    private String describeRetryState(Session session) {
        NetworkState state = session.networkState;
        if (state == null || !state.isAvailable()) {
            return getString(R.string.network_state_offline_waiting);
        }
        UpstreamConfig config = session.upstream == null
                ? UpstreamConfig.followNetwork() : session.upstream.currentConfig();
        if (state.isPrivateDnsStrict() && config.getMode() == UpstreamConfig.Mode.CUSTOM) {
            return getString(R.string.private_dns_incompatible);
        }
        if (config.getMode() == UpstreamConfig.Mode.FOLLOW_NETWORK
                && state.getDnsServers().isEmpty()) {
            return getString(R.string.upstream_no_dns_available);
        }
        return getString(R.string.network_state_ready);
    }

    private void failStart(Session session, String message, boolean stopService) {
        synchronized (lifecycleLock) {
            if (currentSession == session) {
                currentSession = null;
            }
        }
        session.stopping = true;
        session.close();
        reloadCoordinator.stopSession();
        if (silentStart) {
            stateMachine.markStopped();
            status = VpnStatus.stopped("");
            if (stopService) {
                stopForegroundCompat();
                stopSelf();
            }
            return;
        }
        stateMachine.markError(session.sessionId, true);
        VpnStatus error = new VpnStatus(VpnStatus.State.ERROR, session.sessionId,
                message, 0, status.savedRevision, session.appliedRevision,
                session.upstreamDescription,
                session.networkState == null ? "" : session.networkState.summary(),
                session.appScopeDescription, session.retryStatus, true);
        publishStatus(error);
        showToast(message);
        if (stopService) {
            stopForegroundCompat();
            stopSelf();
        }
    }

    private void onWorkerFailed(Session session, String name) {
        if (currentSession != session || session.stopping) {
            return;
        }
        String message = getString(R.string.vpn_worker_failed, name);
        failStart(session, message, true);
    }

    private boolean applySnapshotFromCoordinator(RuleSnapshot snapshot) {
        Session session = currentSession;
        if (session == null || session.engine == null || session.stopping
                || session.sessionId != reloadCoordinator.getSessionId()) {
            return false;
        }
        if (!session.engine.installSnapshot(snapshot)) {
            return false;
        }
        session.appliedRevision = snapshot.getRevision();
        if (snapshot.getEnabledRuleCount() == 0) {
            mainHandler.post(() -> stopForNoRules(session.sessionId));
        }
        return true;
    }

    private void handleSnapshotApplied(RuleSnapshot snapshot) {
        Session session = currentSession;
        if (session == null || session.sessionId != reloadCoordinator.getSessionId()) {
            return;
        }
        VpnStatus current = status;
        VpnStatus updated = current
                .withState(VpnStatus.State.RUNNING, getString(R.string.vpn_status_running))
                .withVersions(Math.max(current.savedRevision, snapshot.getRevision()),
                        snapshot.getRevision())
                .withEnabledCount(snapshot.getEnabledRuleCount())
                .withRuntimeInfo(session.upstreamDescription,
                        session.networkState == null ? "" : session.networkState.summary(),
                        session.appScopeDescription,
                        describeRetryState(session), false);
        publishStatus(updated);
    }

    private void handleSnapshotFailed(Exception error, RuleSnapshot retained) {
        Session session = currentSession;
        if (session == null || session.sessionId != reloadCoordinator.getSessionId()) {
            return;
        }
        LogUtils.w(TAG, "Reload failed: " + (error == null ? "unknown"
                : error.getClass().getSimpleName()));
        VpnStatus current = status;
        String message = retained == null
                ? getString(R.string.vpn_reload_failed)
                : getString(R.string.vpn_reload_failed_retained,
                retained.getRevision());
        VpnStatus updated = current
                .withState(current.state == VpnStatus.State.ERROR
                        ? VpnStatus.State.ERROR : VpnStatus.State.RUNNING, message)
                .withRuntimeInfo(current.upstreamDescription,
                        session.networkState == null ? "" : session.networkState.summary(),
                        session.appScopeDescription,
                        getString(R.string.reload_retry_available), true);
        publishStatus(updated);
    }

    private void stopForNoRules(long sessionId) {
        synchronized (lifecycleLock) {
            if (currentSession == null || currentSession.sessionId != sessionId) {
                return;
            }
        }
        stopSession(getString(R.string.vpn_stopped_no_rules), true);
    }

    private void stopSession(String message, boolean stopService) {
        stopSessionInternal(true, message);
        if (stopService) {
            stopForegroundCompat();
            stopSelf();
        }
    }

    private void stopSessionInternal(boolean publishStopped, String message) {
        Session session;
        boolean hadActive;
        synchronized (lifecycleLock) {
            session = currentSession;
            currentSession = null;
            Thread thread = startThread;
            if (thread != null) {
                thread.interrupt();
                startThread = null;
            }
            hadActive = stateMachine.beginStop();
            if (hadActive) {
                stateMachine.markStopped();
            }
        }
        if (reloadCoordinator != null) {
            reloadCoordinator.stopSession();
        }
        if (session != null) {
            session.stopping = true;
            session.close();
            long deadline = System.currentTimeMillis() + 500;
            ExecutorService executor = session.executor;
            if (executor != null) {
                try {
                    executor.awaitTermination(Math.max(1, deadline - System.currentTimeMillis()),
                            TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        if (session == null) {
            // If no session was built yet, still make sure the interface is gone.
            TCB.closeAll();
        }
        ByteBufferPool.clear();
        if (publishStopped && hadActive) {
            VpnStatus stopped = new VpnStatus(VpnStatus.State.STOPPED, 0L,
                    message == null ? "" : message, 0, status.savedRevision,
                    status.appliedRevision, status.upstreamDescription,
                    status.networkDescription, status.appScopeDescription,
                    status.retryStatus, false);
            publishStatus(stopped);
        }
    }

    private void stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            //noinspection deprecation
            stopForeground(true);
        }
    }

    private void showToast(final String message) {
        if (message == null || message.isEmpty()) {
            return;
        }
        mainHandler.post(() -> Toast.makeText(getApplicationContext(), message,
                Toast.LENGTH_LONG).show());
    }

    @Override
    public void onRevoke() {
        if (instance != null) {
            mainHandler.post(() -> stopSession(
                    getString(R.string.vpn_permission_revoked), true));
        } else {
            shutdownFromStatic();
        }
        super.onRevoke();
    }

    private void shutdownFromStatic() {
        stopSessionInternal(true, getString(R.string.vpn_permission_revoked));
    }

    @Override
    public void onDestroy() {
        synchronized (lifecycleLock) {
            destroyed = true;
        }
        boolean preserveError = status.state == VpnStatus.State.ERROR;
        if (currentSession != null || status.isRunning()
                || status.state == VpnStatus.State.STARTING) {
            stopSessionInternal(!preserveError, getString(R.string.vpn_status_stopped));
        } else if (!preserveError) {
            stopSessionInternal(true, getString(R.string.vpn_status_stopped));
        }
        if (reloadCoordinator != null) {
            reloadCoordinator.close();
        }
        if (reloadExecutor != null) {
            reloadExecutor.shutdownNow();
        }
        stopForegroundCompat();
        synchronized (STATIC_LOCK) {
            if (instance == this) {
                instance = null;
            }
        }
        super.onDestroy();
    }

    /** Static API used by activities, tiles and widgets. */
    public static boolean startVService(Context context) {
        return startVService(context, false);
    }

    public static boolean startVService(Context context, boolean silent) {
        try {
            if (VpnService.prepare(context) != null) {
                LogUtils.w(TAG, "VPN permission has not been granted");
                return false;
            }
            Intent intent = new Intent(context, VhostsService.class)
                    .setAction(ACTION_CONNECT)
                    .putExtra(EXTRA_SILENT, silent);
            ContextCompat.startForegroundService(context, intent);
            return true;
        } catch (RuntimeException e) {
            LogUtils.e(TAG, "Not allowed to start service Intent");
            return false;
        }
    }

    public static void stopVService(Context context) {
        VhostsService service = instance;
        if (service == null) {
            status = new VpnStatus(VpnStatus.State.STOPPED, 0L, "", 0,
                    status.savedRevision, status.appliedRevision,
                    status.upstreamDescription, status.networkDescription,
                    status.appScopeDescription, status.retryStatus, false);
            return;
        }
        service.mainHandler.post(() -> service.stopSession(
                service.getString(R.string.vpn_status_stopped), false));
        try {
            context.stopService(new Intent(context, VhostsService.class));
        } catch (RuntimeException ignored) {
            // Ignore.
        }
    }

    public static void rebuildIfRunning(Context context) {
        VhostsService service = instance;
        if (service == null) {
            return;
        }
        try {
            service.startForegroundCompat();
            Intent intent = new Intent(context, VhostsService.class)
                    .setAction(ACTION_REBUILD);
            ContextCompat.startForegroundService(context, intent);
        } catch (RuntimeException e) {
            LogUtils.e(TAG, "Failed to request VPN rebuild");
        }
    }

    public static void reloadHostsIfRunning(Context context) {
        reloadHostsIfRunning(context, -1L);
    }

    public static void reloadHostsIfRunning(Context context, long revision) {
        VhostsService service = instance;
        if (service == null) {
            return;
        }
        service.mainHandler.post(() -> service.requestReload(revision));
    }

    public void requestReload(long revision) {
        Session session;
        synchronized (lifecycleLock) {
            session = currentSession;
        }
        if (session == null || session.engine == null || session.stopping) {
            return;
        }
        if (revision >= 0) {
            status = status.withVersions(Math.max(status.savedRevision, revision),
                    status.appliedRevision);
        }
        if (reloadCoordinator.getSessionId() == 0L) {
            // Startup not finished; it will read the latest database snapshot.
            return;
        }
        reloadCoordinator.requestReload(revision);
    }

    public static void reloadUpstreamIfRunning(Context context) {
        VhostsService service = instance;
        if (service == null) {
            return;
        }
        service.mainHandler.post(() -> {
            Session session = service.currentSession;
            if (session == null || session.upstream == null) {
                return;
            }
            UpstreamConfig config = VhostsSettings.getUpstreamConfig(
                    service.getApplicationContext());
            session.upstream.updateConfig(config);
            session.upstreamDescription = session.upstream.describeUpstream();
            session.retryStatus = service.describeRetryState(session);
            service.refreshRuntimeStatus(session);
        });
    }

    public static void retryReload(Context context) {
        reloadHostsIfRunning(context, -1L);
    }

    public static void requestStartFromInternal(Context context) {
        // Internal entry points must not change state without user consent.
        startVService(context, false);
    }
}
