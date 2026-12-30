package com.github.xfalcon.vhosts.core;

import com.github.xfalcon.vhosts.data.HostRuleValidator;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Immutable upstream DNS selection. Supports "follow current network" and
 * explicit numeric custom servers; no locale-dependent defaults.
 */
public final class UpstreamConfig {
    public enum Mode {
        FOLLOW_NETWORK,
        CUSTOM
    }

    private final Mode mode;
    private final List<String> customServers;

    public UpstreamConfig(Mode mode, List<String> customServers) {
        this.mode = mode == null ? Mode.FOLLOW_NETWORK : mode;
        List<String> normalized = new ArrayList<>();
        if (customServers != null) {
            Set<String> seen = new LinkedHashSet<>();
            for (String server : customServers) {
                String valid = validateServer(server);
                if (valid != null && seen.add(valid)) {
                    normalized.add(valid);
                }
            }
        }
        this.customServers = Collections.unmodifiableList(normalized);
    }

    public static UpstreamConfig followNetwork() {
        return new UpstreamConfig(Mode.FOLLOW_NETWORK, Collections.<String>emptyList());
    }

    public static UpstreamConfig custom(String ipv4, String ipv6) {
        List<String> servers = new ArrayList<>();
        if (ipv4 != null && !ipv4.trim().isEmpty()) {
            servers.add(ipv4);
        }
        if (ipv6 != null && !ipv6.trim().isEmpty()) {
            servers.add(ipv6);
        }
        return new UpstreamConfig(Mode.CUSTOM, servers);
    }

    public Mode getMode() {
        return mode;
    }

    public List<String> getCustomServers() {
        return customServers;
    }

    public boolean isValid() {
        return mode == Mode.FOLLOW_NETWORK || !customServers.isEmpty();
    }

    /**
     * Validates a literal numeric DNS server address. Rejects ports, hostnames,
     * brackets, zone IDs, unspecified, multicast, loopback, link-local and
     * broadcast addresses.
     */
    public static String validateServer(String raw) {
        String normalized = HostRuleValidator.normalizeIp(raw);
        if (normalized == null) {
            return null;
        }
        try {
            InetAddress address = InetAddress.getByAddress(
                    HostRuleValidator.parseIpBytes(normalized));
            if (address.isAnyLocalAddress() || address.isMulticastAddress()
                    || address.isLoopbackAddress() || address.isLinkLocalAddress()) {
                return null;
            }
            byte[] bytes = address.getAddress();
            if (bytes.length == 4) {
                int b0 = bytes[0] & 0xFF;
                int b1 = bytes[1] & 0xFF;
                int b2 = bytes[2] & 0xFF;
                int b3 = bytes[3] & 0xFF;
                if (b0 == 255 && b1 == 255 && b2 == 255 && b3 == 255) {
                    return null;
                }
                if (b0 == 0) {
                    return null;
                }
            }
            return normalized;
        } catch (Exception e) {
            return null;
        }
    }

    public String describe(java.util.List<String> networkServers) {
        if (mode == Mode.CUSTOM) {
            return "custom " + join(customServers);
        }
        if (networkServers == null || networkServers.isEmpty()) {
            return "network DNS unavailable";
        }
        return "network " + join(networkServers);
    }

    private static String join(List<String> values) {
        StringBuilder builder = new StringBuilder();
        for (String value : values) {
            if (builder.length() > 0) {
                builder.append(", ");
            }
            builder.append(value);
        }
        return builder.toString();
    }

    @Override
    public String toString() {
        return mode + (customServers.isEmpty() ? "" : " " + customServers);
    }

    public String key() {
        return (mode + "|" + join(customServers)).toLowerCase(Locale.ROOT);
    }
}
