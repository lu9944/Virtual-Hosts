package com.github.xfalcon.vhosts.network;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;

import com.github.xfalcon.vhosts.core.NetworkState;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Tracks candidate non-VPN underlying networks and chooses the best one
 * (validated first, then Wi-Fi/Ethernet, cellular). Never returns the VPN's own
 * DNS servers.
 */
public final class NetworkMonitor {
    public interface Listener {
        void onNetworkChanged(NetworkState state);
    }

    private static final class Candidate {
        LinkProperties linkProperties;
        NetworkCapabilities capabilities;
    }

    private final ConnectivityManager connectivityManager;
    private final Listener listener;
    private final Map<Network, Candidate> candidates = new HashMap<>();
    private Network selectedNetwork;
    private NetworkState lastState = NetworkState.offline(0);
    private boolean started;

    private final ConnectivityManager.NetworkCallback callback =
            new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    synchronized (NetworkMonitor.this) {
                        candidates.put(network, readCandidate(network));
                    }
                    recompute();
                }

                @Override
                public void onCapabilitiesChanged(Network network,
                                                  NetworkCapabilities networkCapabilities) {
                    synchronized (NetworkMonitor.this) {
                        Candidate candidate = candidates.get(network);
                        if (candidate == null) {
                            candidate = new Candidate();
                            candidates.put(network, candidate);
                        }
                        candidate.capabilities = networkCapabilities;
                    }
                    recompute();
                }

                @Override
                public void onLinkPropertiesChanged(Network network,
                                                    LinkProperties linkProperties) {
                    synchronized (NetworkMonitor.this) {
                        Candidate candidate = candidates.get(network);
                        if (candidate == null) {
                            candidate = new Candidate();
                            candidates.put(network, candidate);
                        }
                        candidate.linkProperties = linkProperties;
                    }
                    recompute();
                }

                @Override
                public void onLost(Network network) {
                    synchronized (NetworkMonitor.this) {
                        candidates.remove(network);
                    }
                    recompute();
                }

                @Override
                public void onUnavailable() {
                    recompute();
                }
            };

    public NetworkMonitor(Context context, Listener listener) {
        this.connectivityManager = (ConnectivityManager) context.getApplicationContext()
                .getSystemService(Context.CONNECTIVITY_SERVICE);
        this.listener = listener;
    }

    public synchronized void start() {
        if (started || connectivityManager == null) {
            return;
        }
        started = true;
        // Seed current networks so startup does not wait for a callback.
        try {
            Network[] all = connectivityManager.getAllNetworks();
            if (all != null) {
                for (Network network : all) {
                    Candidate candidate = readCandidate(network);
                    if (candidate != null) {
                        candidates.put(network, candidate);
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Some restricted environments do not allow enumerating networks.
        }
        NetworkRequest request = new NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build();
        try {
            connectivityManager.registerNetworkCallback(request, callback);
        } catch (RuntimeException ignored) {
            started = false;
        }
        recompute();
    }

    public synchronized void stop() {
        if (!started) {
            return;
        }
        started = false;
        try {
            connectivityManager.unregisterNetworkCallback(callback);
        } catch (RuntimeException ignored) {
            // Already unregistered.
        }
        candidates.clear();
        selectedNetwork = null;
    }

    private Candidate readCandidate(Network network) {
        try {
            LinkProperties linkProperties = connectivityManager.getLinkProperties(network);
            NetworkCapabilities capabilities = connectivityManager.getNetworkCapabilities(network);
            if (linkProperties == null || capabilities == null) {
                return null;
            }
            Candidate candidate = new Candidate();
            candidate.linkProperties = linkProperties;
            candidate.capabilities = capabilities;
            return candidate;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void recompute() {
        Network bestNetwork = null;
        Candidate bestCandidate = null;
        int bestScore = Integer.MIN_VALUE;
        synchronized (this) {
            for (Map.Entry<Network, Candidate> entry : candidates.entrySet()) {
                Candidate candidate = entry.getValue();
                if (candidate == null || candidate.capabilities == null
                        || candidate.linkProperties == null) {
                    continue;
                }
                NetworkCapabilities caps = candidate.capabilities;
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    continue;
                }
                int score = 0;
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                    score += 100;
                }
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                    score += 20;
                }
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                    score += 15;
                } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    score += 12;
                } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                    score += 8;
                } else {
                    score += 2;
                }
                if (score > bestScore) {
                    bestScore = score;
                    bestNetwork = entry.getKey();
                    bestCandidate = candidate;
                }
            }
            selectedNetwork = bestCandidate == null ? null : bestNetwork;
            NetworkState newState = buildState(bestNetwork, bestCandidate);
            boolean changed = !lastState.sameRouteAs(newState);
            lastState = newState;
            if (!changed) {
                return;
            }
        }
        NetworkState snapshot;
        synchronized (this) {
            snapshot = lastState;
        }
        if (listener != null) {
            listener.onNetworkChanged(snapshot);
        }
    }

    private NetworkState buildState(Network network, Candidate candidate) {
        if (candidate == null) {
            return NetworkState.offline(0);
        }
        NetworkCapabilities caps = candidate.capabilities;
        NetworkState.Transport transport = NetworkState.Transport.OTHER;
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            transport = NetworkState.Transport.WIFI;
        } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
            transport = NetworkState.Transport.CELLULAR;
        } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
            transport = NetworkState.Transport.ETHERNET;
        }
        List<String> dns = new ArrayList<>();
        if (candidate.linkProperties.getDnsServers() != null) {
            for (InetAddress address : candidate.linkProperties.getDnsServers()) {
                if (address != null) {
                    dns.add(address.getHostAddress());
                }
            }
        }
        boolean privateDnsActive = false;
        boolean privateDnsStrict = false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            privateDnsActive = candidate.linkProperties.isPrivateDnsActive();
            privateDnsStrict = privateDnsActive
                    && candidate.linkProperties.getPrivateDnsServerName() != null;
        }
        String key;
        if (network != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            key = String.valueOf(network.getNetworkHandle());
        } else {
            key = network == null ? "" : String.valueOf(network.hashCode());
        }
        return new NetworkState(0, transport, key, dns, privateDnsActive,
                privateDnsStrict, true);
    }

    public synchronized Network getSelectedNetwork() {
        return selectedNetwork;
    }

    public synchronized NetworkState getCurrentState() {
        return lastState;
    }
}
