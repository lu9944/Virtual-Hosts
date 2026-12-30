package com.github.xfalcon.vhosts.data;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure conversion of database version 1 rows into the v2 rule/address model.
 * Used by {@link HostsDatabase#onUpgrade} and testable on the JVM.
 */
public final class MigrationPlanner {
    public static final int LEGACY_TTL_SECONDS = 60;

    public static final class LegacyRow {
        public final long id;
        public final String domain;
        public final String ip;
        public final boolean enabled;
        public final long createdAt;
        public final long updatedAt;

        public LegacyRow(long id, String domain, String ip, boolean enabled,
                         long createdAt, long updatedAt) {
            this.id = id;
            this.domain = domain;
            this.ip = ip;
            this.enabled = enabled;
            this.createdAt = createdAt;
            this.updatedAt = updatedAt;
        }
    }

    public static final class MigrationException extends Exception {
        public final long recordId;

        public MigrationException(long recordId, String message) {
            super("record id " + recordId + ": " + message);
            this.recordId = recordId;
        }
    }

    private MigrationPlanner() {
    }

    public static List<HostRule> plan(List<LegacyRow> rows) throws MigrationException {
        List<HostRule> result = new ArrayList<>();
        if (rows == null) {
            return result;
        }
        Map<String, Long> keys = new HashMap<>();
        Set<Long> ids = new HashSet<>();
        for (LegacyRow row : rows) {
            if (row == null) {
                continue;
            }
            if (!ids.add(row.id)) {
                throw new MigrationException(row.id, "duplicate record id");
            }
            HostRuleValidator.DomainResult domain =
                    HostRuleValidator.normalizeLegacyDomain(row.domain);
            if (domain == null) {
                throw new MigrationException(row.id, "invalid domain");
            }
            String ip = HostRuleValidator.normalizeIp(row.ip);
            if (ip == null) {
                throw new MigrationException(row.id, "invalid IP address");
            }
            String key = domain.nameAscii + "|" + domain.kind.name();
            Long previous = keys.put(key, row.id);
            if (previous != null) {
                throw new MigrationException(row.id,
                        "normalizes to same rule as record id " + previous);
            }
            String rrtype = HostRuleValidator.rrtypeForIp(ip);
            List<RuleAddress> addresses = Collections.singletonList(
                    new RuleAddress(rrtype, ip, 0));
            result.add(new HostRule(row.id, HostRule.DEFAULT_PROFILE_ID,
                    domain.nameAscii, domain.kind, row.enabled, LEGACY_TTL_SECONDS,
                    MissingPolicy.FORWARD, row.createdAt, row.updatedAt, addresses));
        }
        return result;
    }
}
