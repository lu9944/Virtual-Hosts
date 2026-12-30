package com.github.xfalcon.vhosts.core;

import com.github.xfalcon.vhosts.data.HostRule;
import com.github.xfalcon.vhosts.data.RuleKind;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Immutable, pre-indexed rule set for one profile and configuration revision.
 * The matching structures are built once when a snapshot is published and are
 * safe to share between resolver threads.
 */
public final class RuleSnapshot {
    public static final RuleSnapshot EMPTY = new RuleSnapshot(1L, 0L,
            Collections.<HostRule>emptyList());

    private final long profileId;
    private final long revision;
    private final List<HostRule> allRules;
    private final List<HostRule> enabledRules;
    private final Map<String, HostRule> exact;
    private final Map<String, HostRule> subdomains;
    private final Map<String, HostRule> suffixes;

    private RuleSnapshot(long profileId, long revision, List<HostRule> rules) {
        this.profileId = profileId;
        this.revision = revision;
        List<HostRule> copy = new ArrayList<>();
        if (rules != null) {
            for (HostRule rule : rules) {
                if (rule != null && rule.getProfileId() == profileId) {
                    copy.add(rule);
                }
            }
        }
        this.allRules = Collections.unmodifiableList(copy);
        List<HostRule> enabled = new ArrayList<>();
        Map<String, HostRule> exactMap = new HashMap<>();
        Map<String, HostRule> subdomainMap = new HashMap<>();
        Map<String, HostRule> suffixMap = new HashMap<>();
        for (HostRule rule : copy) {
            if (!rule.isEnabled()) {
                continue;
            }
            enabled.add(rule);
            String name = rule.getDomain().toLowerCase(Locale.ROOT);
            switch (rule.getKind()) {
                case EXACT:
                    exactMap.put(name, rule);
                    break;
                case SUBDOMAINS:
                    subdomainMap.put(name, rule);
                    break;
                case SUFFIX:
                    suffixMap.put(name, rule);
                    break;
                default:
                    break;
            }
        }
        this.enabledRules = Collections.unmodifiableList(enabled);
        this.exact = Collections.unmodifiableMap(exactMap);
        this.subdomains = Collections.unmodifiableMap(subdomainMap);
        this.suffixes = Collections.unmodifiableMap(suffixMap);
    }

    public static RuleSnapshot fromRules(long profileId, long revision, List<HostRule> rules) {
        return new RuleSnapshot(profileId, revision, rules);
    }

    public long getProfileId() {
        return profileId;
    }

    public long getRevision() {
        return revision;
    }

    public List<HostRule> getAllRules() {
        return allRules;
    }

    public List<HostRule> getEnabledRules() {
        return enabledRules;
    }

    public int getEnabledRuleCount() {
        return enabledRules.size();
    }

    /** Returns the selected rule for a normalized query name, or null. */
    public HostRule matchRule(String normalizedQueryName) {
        if (normalizedQueryName == null || normalizedQueryName.isEmpty()) {
            return null;
        }
        HostRule exactRule = exact.get(normalizedQueryName);
        if (exactRule != null) {
            return exactRule;
        }
        String[] labels = normalizedQueryName.split("\\.", -1);
        for (int offset = 0; offset < labels.length; offset++) {
            if (labels[offset].isEmpty()) {
                continue;
            }
            String suffix = join(labels, offset);
            if (offset == 0) {
                // Only SUFFIX ("include root") matches its own apex.
                HostRule apex = suffixes.get(suffix);
                if (apex != null) {
                    return apex;
                }
            } else {
                // Proper subdomain: SUBDOMAINS wins over SUFFIX at the same suffix.
                HostRule sub = subdomains.get(suffix);
                if (sub != null) {
                    return sub;
                }
                HostRule suffixRule = suffixes.get(suffix);
                if (suffixRule != null) {
                    return suffixRule;
                }
            }
        }
        return null;
    }

    private static String join(String[] labels, int start) {
        StringBuilder builder = new StringBuilder();
        for (int i = start; i < labels.length; i++) {
            if (builder.length() > 0) {
                builder.append('.');
            }
            builder.append(labels[i]);
        }
        return builder.toString();
    }

    @Override
    public String toString() {
        return "RuleSnapshot{profile=" + profileId + ", revision=" + revision
                + ", enabled=" + enabledRules.size() + "}";
    }
}
