package com.github.xfalcon.vhosts.core;

import com.github.xfalcon.vhosts.data.HostRule;
import com.github.xfalcon.vhosts.data.RuleAddress;
import com.github.xfalcon.vhosts.data.RuleKind;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Computes a preview of what an import/restore would change before any write.
 */
public final class ImportPlanner {
    public static final class Addition {
        public final String profileName;
        public final BackupCodec.BackupRule rule;

        Addition(String profileName, BackupCodec.BackupRule rule) {
            this.profileName = profileName;
            this.rule = rule;
        }
    }

    public static final class Merge {
        public final String profileName;
        public final BackupCodec.BackupRule incoming;
        public final HostRule existing;
        public final List<RuleAddress> mergedAddresses;

        Merge(String profileName, BackupCodec.BackupRule incoming, HostRule existing,
              List<RuleAddress> mergedAddresses) {
            this.profileName = profileName;
            this.incoming = incoming;
            this.existing = existing;
            this.mergedAddresses = Collections.unmodifiableList(mergedAddresses);
        }
    }

    public static final class Conflict {
        public final String profileName;
        public final BackupCodec.BackupRule incoming;
        public final HostRule existing;
        public final String reason;

        Conflict(String profileName, BackupCodec.BackupRule incoming, HostRule existing,
                 String reason) {
            this.profileName = profileName;
            this.incoming = incoming;
            this.existing = existing;
            this.reason = reason;
        }
    }

    public static final class ImportPlan {
        public final List<Addition> additions = new ArrayList<>();
        public final List<Merge> merges = new ArrayList<>();
        public final List<Conflict> conflicts = new ArrayList<>();
        public final List<BackupCodec.InvalidRule> invalid = new ArrayList<>();
        public final List<HostRule> removals = new ArrayList<>();
        public final boolean replaceMode;

        ImportPlan(boolean replaceMode) {
            this.replaceMode = replaceMode;
        }

        public String summary() {
            return "add=" + additions.size()
                    + ", merge=" + merges.size()
                    + ", conflict=" + conflicts.size()
                    + ", invalid=" + invalid.size()
                    + ", remove=" + removals.size();
        }

        public boolean hasChanges() {
            return !additions.isEmpty() || !merges.isEmpty()
                    || !removals.isEmpty();
        }
    }

    private ImportPlanner() {
    }

    public static ImportPlan plan(BackupCodec.BackupData data,
                                  Map<String, List<HostRule>> existingByProfile,
                                  boolean replaceMode) {
        ImportPlan plan = new ImportPlan(replaceMode);
        plan.invalid.addAll(data.invalidRules);
        Map<String, List<HostRule>> existing = existingByProfile == null
                ? Collections.<String, List<HostRule>>emptyMap() : existingByProfile;
        Map<String, HostRule> existingByKey = new HashMap<>();
        for (Map.Entry<String, List<HostRule>> entry : existing.entrySet()) {
            for (HostRule rule : entry.getValue()) {
                existingByKey.put(key(entry.getKey(), rule.getDomain(), rule.getKind()), rule);
            }
        }
        Set<String> incomingKeys = new LinkedHashSet<>();
        Set<String> duplicateKeys = new HashSet<>();
        for (BackupCodec.BackupProfile profile : data.profiles) {
            for (BackupCodec.BackupRule rule : profile.rules) {
                String key = key(profile.name, rule.name, rule.kind);
                if (!incomingKeys.add(key)) {
                    duplicateKeys.add(key);
                    plan.invalid.add(new BackupCodec.InvalidRule(profile.name + "/" + rule.name,
                            "Duplicate rule in backup"));
                    continue;
                }
                HostRule current = existingByKey.get(key);
                if (current == null) {
                    plan.additions.add(new Addition(profile.name, rule));
                    continue;
                }
                boolean metadataSame = current.isEnabled() == rule.enabled
                        && current.getTtlSec() == rule.ttlSec
                        && current.getMissingPolicy() == rule.missingPolicy;
                List<RuleAddress> merged = mergeAddresses(current.getAddresses(), rule.addresses);
                boolean addressesSame = merged.equals(current.getAddresses());
                boolean incomingAddressesAllPresent = current.getAddresses()
                        .containsAll(rule.addresses);
                if (metadataSame && incomingAddressesAllPresent) {
                    // Already present (possibly with extra addresses on existing rule).
                    continue;
                }
                if (!metadataSame) {
                    plan.conflicts.add(new Conflict(profile.name, rule, current,
                            "Manual rule kept; metadata differs"));
                } else {
                    plan.merges.add(new Merge(profile.name, rule, current, merged));
                }
            }
        }
        if (replaceMode) {
            for (Map.Entry<String, List<HostRule>> entry : existing.entrySet()) {
                for (HostRule rule : entry.getValue()) {
                    String key = key(entry.getKey(), rule.getDomain(), rule.getKind());
                    if (!incomingKeys.contains(key)
                            && !"SUBSCRIPTION".equals(rule.getSource())) {
                        plan.removals.add(rule);
                    }
                }
            }
        }
        return plan;
    }

    private static List<RuleAddress> mergeAddresses(List<RuleAddress> existing,
                                                    List<RuleAddress> incoming) {
        Map<String, RuleAddress> merged = new LinkedHashMap<>();
        if (existing != null) {
            for (RuleAddress address : existing) {
                merged.put(address.getRrtype() + "|" + address.getAddress(), address);
            }
        }
        if (incoming != null) {
            for (RuleAddress address : incoming) {
                String addressKey = address.getRrtype() + "|" + address.getAddress();
                if (!merged.containsKey(addressKey)) {
                    merged.put(addressKey, address);
                }
            }
        }
        List<RuleAddress> result = new ArrayList<>();
        int order = 0;
        for (RuleAddress address : merged.values()) {
            result.add(address.withSortOrder(order++));
        }
        return result;
    }

    public static String key(String profileName, String name, RuleKind kind) {
        return profileName + "|" + name + "|" + kind.name();
    }
}
