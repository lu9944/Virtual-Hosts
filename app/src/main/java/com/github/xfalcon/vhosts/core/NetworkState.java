package com.github.xfalcon.vhosts.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Snapshot of the selected non-VPN underlying network and its DNS servers. */
public final class NetworkState {
    public enum Transport {
        OFFLINE,
        WIFI,
        CELLULAR,
        ETHERNET,
        OTHER
    }

    private final int epoch;
    private final Transport transport;
    private final String networkKey;
    private final List<String> dnsServers;
    private final boolean privateDnsActive;
    private final boolean privateDnsStrict;
    private final boolean available;

    public NetworkState(int epoch, Transport transport, String networkKey,
                        List<String> dnsServers, boolean privateDnsActive,
                        boolean privateDnsStrict, boolean available) {
        this.epoch = epoch;
        this.transport = transport == null ? Transport.OFFLINE : transport;
        this.networkKey = networkKey == null ? "" : networkKey;
        List<String> copy = new ArrayList<>();
        if (dnsServers != null) {
            copy.addAll(dnsServers);
        }
        this.dnsServers = Collections.unmodifiableList(copy);
        this.privateDnsActive = privateDnsActive;
        this.privateDnsStrict = privateDnsStrict;
        this.available = available;
    }

    public static NetworkState offline(int epoch) {
        return new NetworkState(epoch, Transport.OFFLINE, "", Collections.<String>emptyList(),
                false, false, false);
    }

    public int getEpoch() {
        return epoch;
    }

    public Transport getTransport() {
        return transport;
    }

    public String getNetworkKey() {
        return networkKey;
    }

    public List<String> getDnsServers() {
        return dnsServers;
    }

    public boolean isPrivateDnsActive() {
        return privateDnsActive;
    }

    public boolean isPrivateDnsStrict() {
        return privateDnsStrict;
    }

    public boolean isAvailable() {
        return available;
    }

    public boolean sameRouteAs(NetworkState other) {
        if (other == null) {
            return false;
        }
        return available == other.available
                && transport == other.transport
                && networkKey.equals(other.networkKey)
                && dnsServers.equals(other.dnsServers)
                && privateDnsActive == other.privateDnsActive
                && privateDnsStrict == other.privateDnsStrict;
    }

    public NetworkState withEpoch(int newEpoch) {
        return new NetworkState(newEpoch, transport, networkKey, dnsServers,
                privateDnsActive, privateDnsStrict, available);
    }

    public String transportLabel() {
        switch (transport) {
            case WIFI:
                return "Wi-Fi";
            case CELLULAR:
                return "Cellular";
            case ETHERNET:
                return "Ethernet";
            case OTHER:
                return "Network";
            default:
                return "Offline";
        }
    }

    public String summary() {
        String dns = dnsServers.isEmpty() ? "no DNS" : String.join(", ", dnsServers);
        String privateDns = privateDnsActive
                ? (privateDnsStrict ? "private DNS strict" : "private DNS active")
                : "private DNS off";
        return transportLabel() + " · " + dns + " · " + privateDns;
    }
}
