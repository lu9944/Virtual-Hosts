package com.github.xfalcon.vhosts.core;

import java.net.URI;
import java.util.Locale;

/** Pure validation and safety rules for remote subscription fetches. */
public final class SubscriptionPolicy {
    public static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
    public static final int MAX_LINES = 50_000;
    public static final int MAX_REDIRECTS = 3;
    public static final int CONNECT_TIMEOUT_MS = 10_000;
    public static final int READ_TIMEOUT_MS = 15_000;

    private SubscriptionPolicy() {
    }

    /** Subscriptions require HTTPS; userinfo and fragments are rejected. */
    public static boolean isValidUrl(String url) {
        if (url == null || url.trim().isEmpty()) {
            return false;
        }
        try {
            URI uri = new URI(url.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme())) {
                return false;
            }
            if (uri.getHost() == null || uri.getHost().isEmpty()) {
                return false;
            }
            if (uri.getUserInfo() != null || uri.getFragment() != null) {
                return false;
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Refuses updates that would erase the whole subscription or delete more
     * than half of a non-trivial rule set.
     */
    public static boolean isDangerousDeletion(int previousRuleCount, int newRuleCount) {
        if (previousRuleCount <= 0) {
            return false;
        }
        if (newRuleCount <= 0) {
            return true;
        }
        if (previousRuleCount >= 5 && newRuleCount * 2 < previousRuleCount) {
            return true;
        }
        return false;
    }

    public static boolean isRedirect(int statusCode) {
        return statusCode == 301 || statusCode == 302 || statusCode == 303
                || statusCode == 307 || statusCode == 308;
    }

    public static boolean isNotModified(int statusCode) {
        return statusCode == 304;
    }

    public static String normalizeHeader(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() || trimmed.length() > 1024) {
            return null;
        }
        return trimmed;
    }

    public static String describeLineLimit() {
        return "max " + MAX_LINES + " lines, " + MAX_RESPONSE_BYTES + " bytes";
    }

    public static String schemeOf(String url) {
        try {
            String scheme = new URI(url).getScheme();
            return scheme == null ? "" : scheme.toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            return "";
        }
    }
}
