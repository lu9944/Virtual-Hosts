package com.github.xfalcon.vhosts.data;

import org.xbill.DNS.Address;

import java.net.IDN;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Single place that normalizes and validates domains, addresses, TTLs and
 * address sets. It deliberately uses only numeric address parsing and never
 * performs a DNS lookup.
 */
public final class HostRuleValidator {
    private static final Pattern LABEL_PATTERN =
            Pattern.compile("^[a-z0-9_](?:[a-z0-9_-]{0,61}[a-z0-9_])?$");
    private static final int MAX_DOMAIN_LENGTH = 253;

    private HostRuleValidator() {
    }

    public static final class DomainResult {
        public final String nameAscii;
        public final RuleKind kind;
        public final String displayName;
        public final boolean idnConverted;

        DomainResult(String nameAscii, RuleKind kind, String displayName, boolean idnConverted) {
            this.nameAscii = nameAscii;
            this.kind = kind;
            this.displayName = displayName;
            this.idnConverted = idnConverted;
        }
    }

    /**
     * Normalizes user input. A leading {@code *.} selects {@link RuleKind#SUBDOMAINS},
     * a leading {@code .} selects {@link RuleKind#SUFFIX}; otherwise the supplied
     * kind is used (or EXACT when null). The stored name has no wildcard prefix
     * and no trailing root dot.
     */
    public static DomainResult normalizeDomain(String raw, RuleKind selectedKind) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        String original = value;
        RuleKind kind = selectedKind == null ? RuleKind.EXACT : selectedKind;
        if (value.startsWith("*.")) {
            if (selectedKind != null && selectedKind != RuleKind.SUBDOMAINS) {
                return null;
            }
            kind = RuleKind.SUBDOMAINS;
            value = value.substring(2);
        } else if (value.startsWith(".")) {
            if (selectedKind != null && selectedKind != RuleKind.SUFFIX) {
                return null;
            }
            kind = RuleKind.SUFFIX;
            value = value.substring(1);
        }
        if (value.endsWith(".")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.isEmpty() || value.endsWith(".") || value.contains("*")) {
            return null;
        }

        boolean idn = false;
        boolean nonAscii = false;
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) > 0x7f) {
                nonAscii = true;
                break;
            }
        }
        if (nonAscii) {
            try {
                value = IDN.toASCII(value, IDN.ALLOW_UNASSIGNED).toLowerCase(Locale.ROOT);
                idn = true;
            } catch (IllegalArgumentException e) {
                return null;
            }
        } else {
            value = value.toLowerCase(Locale.ROOT);
        }

        if (value.isEmpty() || value.length() > MAX_DOMAIN_LENGTH) {
            return null;
        }
        if (isNumericAddress(value)) {
            return null;
        }
        String[] labels = value.split("\\.", -1);
        for (String label : labels) {
            if (label.isEmpty() || label.length() > 63
                    || !LABEL_PATTERN.matcher(label).matches()) {
                return null;
            }
        }
        String display = kind == RuleKind.SUBDOMAINS ? "*." + value
                : kind == RuleKind.SUFFIX ? "." + value : value;
        return new DomainResult(value, kind, idn ? original + " -> " + display : display, idn);
    }

    /**
     * Normalizes a stored canonical name (backup/import/database) for the given kind.
     */
    public static String normalizeStoredName(String raw, RuleKind kind) {
        if (raw == null || kind == null) {
            return null;
        }
        DomainResult result = normalizeDomain(raw, kind);
        if (result == null || result.kind != kind) {
            return null;
        }
        return result.nameAscii;
    }

    /**
     * Backwards-compatible helper: plain names are EXACT, leading {@code *.} or
     * {@code .} are returned with their canonical prefix.
     */
    public static String normalizeDomain(String raw) {
        DomainResult result = normalizeDomain(raw, null);
        return result == null ? null : result.displayName;
    }

    /**
     * Converts database version 1 wildcard records ({@code *.example.com}) into
     * canonical SUFFIX rules, matching their historical root-inclusive behaviour.
     */
    public static DomainResult normalizeLegacyDomain(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("*.")) {
            return normalizeDomain(trimmed.substring(2), RuleKind.SUFFIX);
        }
        if (trimmed.startsWith(".")) {
            return normalizeDomain(trimmed.substring(1), RuleKind.SUFFIX);
        }
        return normalizeDomain(trimmed, RuleKind.EXACT);
    }

    public static boolean isNumericAddress(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        if (Address.toByteArray(value, Address.IPv4) != null) {
            return true;
        }
        return value.indexOf(':') >= 0 && Address.toByteArray(value, Address.IPv6) != null;
    }

    public static byte[] parseIpBytes(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty() || value.contains("%") || value.contains("[") || value.contains("]")) {
            return null;
        }
        byte[] v4 = Address.toByteArray(value, Address.IPv4);
        if (v4 != null) {
            return v4;
        }
        if (value.indexOf(':') >= 0) {
            return Address.toByteArray(value, Address.IPv6);
        }
        return null;
    }

    public static boolean isIpv6(String normalizedOrRaw) {
        if (normalizedOrRaw == null) {
            return false;
        }
        String value = normalizedOrRaw.trim();
        return value.indexOf(':') >= 0 && Address.toByteArray(value, Address.IPv6) != null;
    }

    public static boolean isIpv4(String normalizedOrRaw) {
        if (normalizedOrRaw == null) {
            return false;
        }
        return Address.toByteArray(normalizedOrRaw.trim(), Address.IPv4) != null;
    }

    /**
     * Parses IPv4 or IPv6 as a numeric literal and returns its canonical text.
     * Returns null for hostnames, zone IDs, ports and invalid values.
     */
    public static String normalizeIp(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty() || value.contains("%")) {
            return null;
        }
        byte[] v4 = Address.toByteArray(value, Address.IPv4);
        if (v4 != null) {
            try {
                return InetAddress.getByAddress(v4).getHostAddress();
            } catch (Exception e) {
                return null;
            }
        }
        if (value.indexOf(':') < 0) {
            return null;
        }
        byte[] v6 = Address.toByteArray(value, Address.IPv6);
        if (v6 == null) {
            return null;
        }
        return formatIpv6(v6);
    }

    /** RFC 5952-style canonical lowercase compressed IPv6 formatting. */
    public static String formatIpv6(byte[] bytes) {
        if (bytes == null || bytes.length != 16) {
            return null;
        }
        int[] groups = new int[8];
        for (int i = 0; i < 8; i++) {
            groups[i] = ((bytes[i * 2] & 0xFF) << 8) | (bytes[i * 2 + 1] & 0xFF);
        }
        int bestStart = -1;
        int bestLength = 0;
        int currentStart = -1;
        int currentLength = 0;
        for (int i = 0; i < 8; i++) {
            if (groups[i] == 0) {
                if (currentStart < 0) {
                    currentStart = i;
                    currentLength = 1;
                } else {
                    currentLength++;
                }
                if (currentLength > bestLength) {
                    bestStart = currentStart;
                    bestLength = currentLength;
                }
            } else {
                currentStart = -1;
                currentLength = 0;
            }
        }
        if (bestLength < 2) {
            bestStart = -1;
            bestLength = 0;
        }
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            if (i == bestStart) {
                builder.append("::");
                i += bestLength - 1;
                continue;
            }
            if (builder.length() > 0 && builder.charAt(builder.length() - 1) != ':') {
                builder.append(':');
            }
            builder.append(Integer.toHexString(groups[i]));
        }
        if (builder.length() == 0) {
            return "::";
        }
        return builder.toString();
    }

    public static String rrtypeForIp(String normalizedIp) {
        if (normalizedIp == null) {
            return null;
        }
        if (isIpv4(normalizedIp)) {
            return RuleAddress.TYPE_A;
        }
        if (isIpv6(normalizedIp)) {
            return RuleAddress.TYPE_AAAA;
        }
        return null;
    }

    /**
     * Normalizes, deduplicates (per RR type) and orders addresses. Duplicate
     * equivalent IPv6 spellings collapse to one entry. For values already
     * stored in order, the first occurrence order is preserved.
     */
    public static List<RuleAddress> normalizeAddresses(List<RuleAddress> input) {
        List<RuleAddress> result = new ArrayList<>();
        if (input == null) {
            return result;
        }
        Set<String> seen = new LinkedHashSet<>();
        for (RuleAddress item : input) {
            if (item == null) {
                continue;
            }
            String ip = normalizeIp(item.getAddress());
            if (ip == null) {
                continue;
            }
            String type = rrtypeForIp(ip);
            if (item.getRrtype() != null && !item.getRrtype().equals(type)) {
                continue;
            }
            String key = type + "|" + ip;
            if (seen.add(key)) {
                result.add(new RuleAddress(type, ip, result.size()));
            }
        }
        return result;
    }

    public static List<RuleAddress> fromIpStrings(List<String> ips) {
        List<RuleAddress> result = new ArrayList<>();
        if (ips == null) {
            return result;
        }
        for (String ip : ips) {
            String normalized = normalizeIp(ip);
            if (normalized != null) {
                result.add(new RuleAddress(rrtypeForIp(normalized), normalized));
            }
        }
        return normalizeAddresses(result);
    }

    public static boolean isValidTtl(int ttlSeconds) {
        return ttlSeconds >= HostRule.MIN_TTL_SECONDS && ttlSeconds <= HostRule.MAX_TTL_SECONDS;
    }

    /** Returns -1 when the input is not a non-negative decimal integer in range. */
    public static int parseTtl(String raw) {
        if (raw == null) {
            return -1;
        }
        String value = raw.trim();
        if (value.isEmpty() || !value.matches("[0-9]{1,6}")) {
            return -1;
        }
        try {
            int ttl = Integer.parseInt(value, 10);
            return isValidTtl(ttl) ? ttl : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
