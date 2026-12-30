package com.github.xfalcon.vhosts.core;

import com.github.xfalcon.vhosts.data.HostRule;
import com.github.xfalcon.vhosts.data.MissingPolicy;
import com.github.xfalcon.vhosts.data.RuleAddress;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Pure matching engine. It never touches Android classes or the network.
 */
public final class RuleResolver {
    public static final int TYPE_A = 1;
    public static final int TYPE_AAAA = 28;
    public static final int TYPE_HTTPS = 65;
    public static final int TYPE_SVCB = 64;

    public enum Outcome {
        /** Answer from local rule addresses with the rule TTL. */
        ANSWER,
        /** No local answer; send the original request to the selected upstream. */
        FORWARD,
        /** Matching LOCAL_ONLY rule; return NOERROR with an empty answer. */
        LOCAL_NODATA
    }

    public static final class Decision {
        private final Outcome outcome;
        private final long ruleId;
        private final String ruleDomain;
        private final com.github.xfalcon.vhosts.data.RuleKind ruleKind;
        private final int ttlSeconds;
        private final List<RuleAddress> addresses;
        private final int rcode;

        private Decision(Outcome outcome, long ruleId, String ruleDomain,
                         com.github.xfalcon.vhosts.data.RuleKind ruleKind,
                         int ttlSeconds, List<RuleAddress> addresses, int rcode) {
            this.outcome = outcome;
            this.ruleId = ruleId;
            this.ruleDomain = ruleDomain;
            this.ruleKind = ruleKind;
            this.ttlSeconds = ttlSeconds;
            this.addresses = addresses == null ? Collections.<RuleAddress>emptyList()
                    : Collections.unmodifiableList(addresses);
            this.rcode = rcode;
        }

        public Outcome getOutcome() {
            return outcome;
        }

        public long getRuleId() {
            return ruleId;
        }

        public String getRuleDomain() {
            return ruleDomain;
        }

        public com.github.xfalcon.vhosts.data.RuleKind getRuleKind() {
            return ruleKind;
        }

        public int getTtlSeconds() {
            return ttlSeconds;
        }

        public List<RuleAddress> getAddresses() {
            return addresses;
        }

        public int getRcode() {
            return rcode;
        }

        /** Rule ID as displayed in diagnostics/tests (-1 when no rule selected). */
        public long targetRuleId() {
            return ruleId;
        }

        @Override
        public String toString() {
            return "Decision{" + outcome + ", rule=" + ruleId + ", ttl=" + ttlSeconds
                    + ", addrs=" + addresses + "}";
        }
    }

    private RuleResolver() {
    }

    public static String normalizeQueryName(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw.trim();
        if (value.endsWith(".")) {
            value = value.substring(0, value.length() - 1);
        }
        return value.toLowerCase(Locale.ROOT);
    }

    public static Decision resolve(RuleSnapshot snapshot, String queryName, int qtype) {
        if (snapshot == null) {
            return forwardDecision();
        }
        String normalized = normalizeQueryName(queryName);
        HostRule rule = snapshot.matchRule(normalized);
        if (rule == null) {
            // No rule at all: always forward, including unsupported RR types.
            return forwardDecision();
        }
        if (qtype == TYPE_A || qtype == TYPE_AAAA) {
            String wanted = qtype == TYPE_A ? RuleAddress.TYPE_A : RuleAddress.TYPE_AAAA;
            List<RuleAddress> matches = new ArrayList<>();
            for (RuleAddress address : rule.getAddresses()) {
                if (wanted.equals(address.getRrtype())) {
                    matches.add(address);
                }
            }
            if (!matches.isEmpty()) {
                return new Decision(Outcome.ANSWER, rule.getId(), rule.getDomain(),
                        rule.getKind(), rule.getTtlSec(), matches, 0);
            }
            // Domain rule already selected: never fall back to a parent rule for
            // the missing address family.
            if (rule.getMissingPolicy() == MissingPolicy.LOCAL_ONLY) {
                return new Decision(Outcome.LOCAL_NODATA, rule.getId(), rule.getDomain(),
                        rule.getKind(), rule.getTtlSec(), Collections.<RuleAddress>emptyList(), 0);
            }
            return forwardDecision(rule);
        }
        // Unconfigured type (e.g. HTTPS/SVCB/other): a LOCAL_ONLY rule keeps the
        // whole name local; otherwise forward untouched.
        if (rule.getMissingPolicy() == MissingPolicy.LOCAL_ONLY) {
            return new Decision(Outcome.LOCAL_NODATA, rule.getId(), rule.getDomain(),
                    rule.getKind(), rule.getTtlSec(), Collections.<RuleAddress>emptyList(), 0);
        }
        return forwardDecision(rule);
    }

    private static Decision forwardDecision() {
        return new Decision(Outcome.FORWARD, -1L, null, null, 0,
                Collections.<RuleAddress>emptyList(), 0);
    }

    private static Decision forwardDecision(HostRule rule) {
        return new Decision(Outcome.FORWARD, rule.getId(), rule.getDomain(), rule.getKind(),
                rule.getTtlSec(), Collections.<RuleAddress>emptyList(), 0);
    }
}
