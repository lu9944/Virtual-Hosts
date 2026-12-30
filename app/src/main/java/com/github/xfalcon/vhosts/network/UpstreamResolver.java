package com.github.xfalcon.vhosts.network;

import android.net.Network;
import android.os.Build;

import com.github.xfalcon.vhosts.core.DnsFormatException;
import com.github.xfalcon.vhosts.core.DnsQueryProcessor;
import com.github.xfalcon.vhosts.core.DnsTcpFramer;
import com.github.xfalcon.vhosts.core.DnsWireCodec;
import com.github.xfalcon.vhosts.core.NetworkEpochTracker;
import com.github.xfalcon.vhosts.core.NetworkState;
import com.github.xfalcon.vhosts.core.RuntimeMetrics;
import com.github.xfalcon.vhosts.core.UpstreamConfig;
import com.github.xfalcon.vhosts.util.AppExecutors;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Performs upstream DNS over UDP/TCP bound to the selected underlying network,
 * verifies protect() results, enforces private DNS strict boundaries and
 * discards late responses from an older network epoch.
 */
public final class UpstreamResolver implements DnsQueryProcessor.Upstream, Closeable {
    public interface Protector {
        boolean protect(Socket socket);

        boolean protect(DatagramSocket socket);
    }

    public enum ErrorKind {
        NO_NETWORK,
        NO_DNS,
        PROTECT_FAILED,
        BIND_FAILED,
        PRIVATE_DNS_INCOMPATIBLE,
        TIMEOUT,
        BAD_RESPONSE,
        STALE_EPOCH,
        CANCELLED,
        INVALID_CONFIG,
        IO_ERROR
    }

    public static final class UpstreamException extends Exception {
        public final ErrorKind kind;

        public UpstreamException(ErrorKind kind, String message) {
            super(message);
            this.kind = kind;
        }

        public UpstreamException(ErrorKind kind, String message, Throwable cause) {
            super(message, cause);
            this.kind = kind;
        }
    }

    private static final int REQUEST_TIMEOUT_MS = 2000;
    private static final int MAX_UDP_RESPONSE = 65535;

    private final NetworkMonitor networkMonitor;
    private final Protector protector;
    private final RuntimeMetrics metrics;
    private final NetworkEpochTracker tracker = new NetworkEpochTracker();
    private final Set<Closeable> activeSockets = new HashSet<>();
    private volatile UpstreamConfig config = UpstreamConfig.followNetwork();
    private volatile boolean closed;

    public UpstreamResolver(NetworkMonitor networkMonitor, Protector protector,
                            RuntimeMetrics metrics) {
        this.networkMonitor = networkMonitor;
        this.protector = protector;
        this.metrics = metrics == null ? new RuntimeMetrics() : metrics;
    }

    public void updateNetwork(NetworkState state) {
        int before;
        int after;
        synchronized (tracker) {
            before = tracker.currentEpoch();
            tracker.update(state);
            after = tracker.currentEpoch();
        }
        if (after != before) {
            closeActiveSockets();
            metrics.increment("network_epoch_changes");
        }
    }

    public void updateConfig(UpstreamConfig newConfig) {
        UpstreamConfig effective = newConfig == null
                ? UpstreamConfig.followNetwork() : newConfig;
        int before;
        int after;
        synchronized (tracker) {
            config = effective;
            before = tracker.currentEpoch();
            tracker.updateConfigKey(effective.key());
            after = tracker.currentEpoch();
        }
        if (after != before) {
            closeActiveSockets();
        }
    }

    public int currentEpoch() {
        synchronized (tracker) {
            return tracker.currentEpoch();
        }
    }

    public NetworkState currentNetworkState() {
        synchronized (tracker) {
            return tracker.current();
        }
    }

    public UpstreamConfig currentConfig() {
        return config;
    }

    public String describeUpstream() {
        NetworkState state = currentNetworkState();
        return config.describe(state.getDnsServers());
    }

    @Override
    public byte[] resolve(byte[] rawQuery, DnsWireCodec.ParsedQuery parsed, boolean tcp)
            throws Exception {
        if (closed) {
            throw new UpstreamException(ErrorKind.CANCELLED, "Resolver closed");
        }
        final int epoch;
        final NetworkState state;
        final UpstreamConfig currentConfig;
        synchronized (tracker) {
            epoch = tracker.capture();
            state = tracker.current();
            currentConfig = config;
        }
        if (!currentConfig.isValid()) {
            metrics.increment("upstream_error");
            throw new UpstreamException(ErrorKind.INVALID_CONFIG,
                    "Custom DNS is empty or invalid");
        }
        if (!state.isAvailable()) {
            metrics.increment("upstream_no_network");
            throw new UpstreamException(ErrorKind.NO_NETWORK, "No underlying network");
        }
        if (state.isPrivateDnsStrict()) {
            if (currentConfig.getMode() == UpstreamConfig.Mode.CUSTOM) {
                metrics.increment("upstream_private_dns_incompatible");
                throw new UpstreamException(ErrorKind.PRIVATE_DNS_INCOMPATIBLE,
                        "Private DNS strict mode is incompatible with custom plain DNS");
            }
            return resolveWithPrivateDns(rawQuery, parsed, epoch);
        }
        List<String> servers;
        if (currentConfig.getMode() == UpstreamConfig.Mode.CUSTOM) {
            servers = currentConfig.getCustomServers();
        } else {
            servers = state.getDnsServers();
        }
        if (servers == null || servers.isEmpty()) {
            metrics.increment("upstream_no_dns");
            throw new UpstreamException(ErrorKind.NO_DNS, "Current network has no DNS servers");
        }
        UpstreamException lastError = null;
        for (String server : servers) {
            if (closed) {
                break;
            }
            try {
                metrics.increment("upstream_requests");
                byte[] response = tcp
                        ? resolveTcp(server, rawQuery, parsed, epoch)
                        : resolveUdp(server, rawQuery, parsed, epoch);
                if (!isEpochCurrent(epoch)) {
                    metrics.increment("upstream_stale_dropped");
                    throw new UpstreamException(ErrorKind.STALE_EPOCH,
                            "Response arrived after network change");
                }
                return response;
            } catch (UpstreamException e) {
                lastError = e;
                if (e.kind == ErrorKind.PRIVATE_DNS_INCOMPATIBLE
                        || e.kind == ErrorKind.STALE_EPOCH
                        || e.kind == ErrorKind.CANCELLED) {
                    throw e;
                }
                metrics.increment("upstream_server_failure");
            } catch (Exception e) {
                lastError = new UpstreamException(ErrorKind.IO_ERROR,
                        "Upstream request failed", e);
                metrics.increment("upstream_server_failure");
            }
        }
        if (lastError == null) {
            lastError = new UpstreamException(ErrorKind.CANCELLED, "Resolver closed");
        }
        throw lastError;
    }

    private byte[] resolveUdp(String server, byte[] rawQuery,
                              DnsWireCodec.ParsedQuery parsed, int epoch)
            throws UpstreamException {
        DatagramSocket socket = null;
        long deadline = System.currentTimeMillis() + REQUEST_TIMEOUT_MS;
        try {
            socket = new DatagramSocket();
            register(socket);
            if (protector == null || !protector.protect(socket)) {
                throw new UpstreamException(ErrorKind.PROTECT_FAILED,
                        "VPN protect failed for upstream socket");
            }
            Network network = networkMonitor == null
                    ? null : networkMonitor.getSelectedNetwork();
            if (network != null) {
                try {
                    network.bindSocket(socket);
                } catch (IOException e) {
                    throw new UpstreamException(ErrorKind.BIND_FAILED,
                            "Unable to bind upstream socket to underlying network", e);
                }
            }
            socket.connect(new InetSocketAddress(server, 53));
            socket.send(new DatagramPacket(rawQuery, rawQuery.length));
            byte[] buffer = new byte[MAX_UDP_RESPONSE];
            while (true) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) {
                    metrics.increment("upstream_timeout");
                    throw new UpstreamException(ErrorKind.TIMEOUT, "Upstream UDP timeout");
                }
                socket.setSoTimeout((int) Math.min(Integer.MAX_VALUE, remaining));
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                try {
                    socket.receive(packet);
                } catch (SocketTimeoutException e) {
                    metrics.increment("upstream_timeout");
                    throw new UpstreamException(ErrorKind.TIMEOUT, "Upstream UDP timeout", e);
                }
                byte[] response = Arrays.copyOf(packet.getData(), packet.getLength());
                try {
                    DnsWireCodec.validateUpstreamResponse(response, parsed);
                } catch (DnsFormatException e) {
                    metrics.increment("upstream_bad_response");
                    continue;
                }
                if (DnsWireCodec.isTruncated(response)) {
                    metrics.increment("upstream_tcp_retry");
                    try {
                        byte[] tcpResponse = resolveTcp(server, rawQuery, parsed, epoch);
                        return tcpResponse;
                    } catch (UpstreamException retryError) {
                        // Return the valid truncated response so the client can retry TCP.
                        return response;
                    }
                }
                return response;
            }
        } catch (UpstreamException e) {
            throw e;
        } catch (IOException e) {
            metrics.increment("upstream_io_error");
            throw new UpstreamException(ErrorKind.IO_ERROR, "Upstream UDP I/O error", e);
        } finally {
            if (socket != null) {
                unregister(socket);
                socket.close();
            }
        }
    }

    private byte[] resolveTcp(String server, byte[] rawQuery,
                              DnsWireCodec.ParsedQuery parsed, int epoch)
            throws UpstreamException {
        Socket socket = null;
        try {
            socket = new Socket();
            register(socket);
            if (protector == null || !protector.protect(socket)) {
                throw new UpstreamException(ErrorKind.PROTECT_FAILED,
                        "VPN protect failed for upstream socket");
            }
            Network network = networkMonitor == null
                    ? null : networkMonitor.getSelectedNetwork();
            if (network != null) {
                try {
                    network.bindSocket(socket);
                } catch (IOException e) {
                    throw new UpstreamException(ErrorKind.BIND_FAILED,
                            "Unable to bind upstream socket to underlying network", e);
                }
            }
            socket.connect(new InetSocketAddress(server, 53), REQUEST_TIMEOUT_MS);
            socket.setSoTimeout(REQUEST_TIMEOUT_MS);
            byte[] framed;
            try {
                framed = DnsTcpFramer.frame(rawQuery);
            } catch (DnsFormatException e) {
                throw new UpstreamException(ErrorKind.BAD_RESPONSE,
                        "Unable to frame upstream query", e);
            }
            OutputStream output = socket.getOutputStream();
            output.write(framed);
            output.flush();
            DataInputStream input = new DataInputStream(socket.getInputStream());
            int length;
            try {
                length = input.readUnsignedShort();
            } catch (IOException e) {
                metrics.increment("upstream_timeout");
                throw new UpstreamException(ErrorKind.TIMEOUT, "Upstream TCP timeout", e);
            }
            if (length <= 0 || length > DnsTcpFramer.MAX_FRAME_SIZE) {
                metrics.increment("upstream_bad_response");
                throw new UpstreamException(ErrorKind.BAD_RESPONSE,
                        "Invalid upstream TCP frame length");
            }
            byte[] response = new byte[length];
            input.readFully(response);
            try {
                DnsWireCodec.validateUpstreamResponse(response, parsed);
            } catch (DnsFormatException e) {
                metrics.increment("upstream_bad_response");
                throw new UpstreamException(ErrorKind.BAD_RESPONSE,
                        "Invalid upstream TCP response", e);
            }
            if (!isEpochCurrent(epoch)) {
                metrics.increment("upstream_stale_dropped");
                throw new UpstreamException(ErrorKind.STALE_EPOCH,
                        "Response arrived after network change");
            }
            return response;
        } catch (UpstreamException e) {
            throw e;
        } catch (SocketTimeoutException e) {
            metrics.increment("upstream_timeout");
            throw new UpstreamException(ErrorKind.TIMEOUT, "Upstream TCP timeout", e);
        } catch (IOException e) {
            metrics.increment("upstream_io_error");
            throw new UpstreamException(ErrorKind.IO_ERROR, "Upstream TCP I/O error", e);
        } finally {
            if (socket != null) {
                unregister(socket);
                try {
                    socket.close();
                } catch (IOException ignored) {
                    // Ignore.
                }
            }
        }
    }

    private byte[] resolveWithPrivateDns(byte[] rawQuery,
                                         DnsWireCodec.ParsedQuery parsed, int epoch)
            throws UpstreamException {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            metrics.increment("upstream_private_dns_incompatible");
            throw new UpstreamException(ErrorKind.PRIVATE_DNS_INCOMPATIBLE,
                    "Private DNS strict mode requires Android 10+ raw resolver support");
        }
        Network network = networkMonitor == null ? null : networkMonitor.getSelectedNetwork();
        if (network == null) {
            throw new UpstreamException(ErrorKind.NO_NETWORK, "No network for private DNS");
        }
        metrics.increment("upstream_private_dns_query");
        byte[] response = PrivateDnsApi29.rawQuery(network, rawQuery, metrics);
        try {
            DnsWireCodec.validateUpstreamResponse(response, parsed);
        } catch (DnsFormatException e) {
            throw new UpstreamException(ErrorKind.BAD_RESPONSE,
                    "Invalid private DNS response", e);
        }
        if (!isEpochCurrent(epoch)) {
            metrics.increment("upstream_stale_dropped");
            throw new UpstreamException(ErrorKind.STALE_EPOCH,
                    "Response arrived after network change");
        }
        return response;
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private static final class PrivateDnsApi29 {
        static byte[] rawQuery(Network network, byte[] rawQuery, RuntimeMetrics metrics)
                throws UpstreamException {
            final java.util.concurrent.CountDownLatch latch =
                    new java.util.concurrent.CountDownLatch(1);
            final AtomicReference<byte[]> answer = new AtomicReference<>();
            final AtomicReference<android.net.DnsResolver.DnsException> error =
                    new AtomicReference<>();
            final android.os.CancellationSignal cancellationSignal =
                    new android.os.CancellationSignal();
            android.net.DnsResolver resolver = android.net.DnsResolver.getInstance();
            resolver.rawQuery(network, rawQuery, android.net.DnsResolver.FLAG_EMPTY,
                    AppExecutors.network(), cancellationSignal,
                    new android.net.DnsResolver.Callback<byte[]>() {
                        @Override
                        public void onAnswer(byte[] data, int rcode) {
                            answer.set(data);
                            latch.countDown();
                        }

                        @Override
                        public void onError(android.net.DnsResolver.DnsException dnsResolverError) {
                            error.set(dnsResolverError);
                            latch.countDown();
                        }
                    });
            try {
                if (!latch.await(REQUEST_TIMEOUT_MS + 1000L, TimeUnit.MILLISECONDS)) {
                    cancellationSignal.cancel();
                    metrics.increment("upstream_timeout");
                    throw new UpstreamException(ErrorKind.TIMEOUT, "Private DNS timeout");
                }
            } catch (InterruptedException e) {
                cancellationSignal.cancel();
                Thread.currentThread().interrupt();
                throw new UpstreamException(ErrorKind.CANCELLED, "Private DNS interrupted");
            }
            if (error.get() != null) {
                metrics.increment("upstream_error");
                throw new UpstreamException(ErrorKind.BAD_RESPONSE,
                        "Private DNS query failed: code " + error.get().code);
            }
            byte[] response = answer.get();
            if (response == null) {
                throw new UpstreamException(ErrorKind.BAD_RESPONSE,
                        "Private DNS returned no answer");
            }
            return response;
        }
    }

    private boolean isEpochCurrent(int epoch) {
        synchronized (tracker) {
            return tracker.isCurrent(epoch);
        }
    }

    private synchronized void register(Closeable socket) {
        activeSockets.add(socket);
    }

    private synchronized void unregister(Closeable socket) {
        activeSockets.remove(socket);
    }

    private void closeActiveSockets() {
        List<Closeable> copy;
        synchronized (this) {
            copy = new ArrayList<>(activeSockets);
        }
        for (Closeable closeable : copy) {
            try {
                closeable.close();
            } catch (IOException ignored) {
                // Ignore.
            }
        }
    }

    @Override
    public void close() {
        closed = true;
        closeActiveSockets();
    }
}
