package com.github.xfalcon.vhosts.data;

import org.xbill.DNS.Address;

import java.net.InetAddress;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Normalizes and validates host rules before they are stored in SQLite.
 */
public final class HostRuleValidator {
    private static final Pattern LABEL_PATTERN =
            Pattern.compile("^[a-z0-9_](?:[a-z0-9_-]{0,61}[a-z0-9_])?$");

    private HostRuleValidator() {
    }

    /**
     * Accepts exact domains ({@code example.com}), wildcard domains
     * ({@code *.example.com}) and also tolerates a leading dot
     * ({@code .example.com}) or trailing dot. Returns null when invalid.
     */
    public static String normalizeDomain(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty()) {
            return null;
        }
        while (value.endsWith(".")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.isEmpty()) {
            return null;
        }

        boolean wildcard = false;
        if (value.startsWith("*.")) {
            wildcard = true;
            value = value.substring(2);
        } else if (value.startsWith(".")) {
            wildcard = true;
            value = value.substring(1);
        }
        if (value.isEmpty() || value.contains("*") || value.length() > 253) {
            return null;
        }

        String[] labels = value.split("\\.", -1);
        for (String label : labels) {
            if (label.isEmpty() || label.length() > 63
                    || !LABEL_PATTERN.matcher(label).matches()) {
                return null;
            }
        }

        try {
            Address.getByAddress(value);
            // A literal IP address is not a domain name.
            return null;
        } catch (Exception ignored) {
            // Expected for valid domain names.
        }

        return wildcard ? "*." + value : value;
    }

    /**
     * Parses an IPv4 or IPv6 literal and returns its canonical textual address.
     * Returns null when invalid.
     */
    public static String normalizeIp(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty() || value.contains("%")) {
            return null;
        }
        try {
            InetAddress address = Address.getByAddress(value);
            return address.getHostAddress();
        } catch (Exception e) {
            return null;
        }
    }
}
