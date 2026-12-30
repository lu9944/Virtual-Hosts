package com.github.xfalcon.vhosts.data;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * One persistent rule and its ordered address set.
 */
public final class HostRule {
    public static final long DEFAULT_PROFILE_ID = 1L;
    public static final int DEFAULT_TTL_SECONDS = 60;
    public static final int MIN_TTL_SECONDS = 0;
    public static final int MAX_TTL_SECONDS = 86400;

    private final long id;
    private final long profileId;
    private final String domain;
    private final RuleKind kind;
    private final boolean enabled;
    private final int ttlSec;
    private final MissingPolicy missingPolicy;
    private final long createdAt;
    private final long updatedAt;
    private final List<RuleAddress> addresses;
    private final String source;
    private final Long subscriptionId;

    public HostRule(long id, long profileId, String domain, RuleKind kind, boolean enabled,
                    int ttlSec, MissingPolicy missingPolicy, long createdAt, long updatedAt,
                    List<RuleAddress> addresses) {
        this(id, profileId, domain, kind, enabled, ttlSec, missingPolicy,
                createdAt, updatedAt, addresses, "MANUAL", null);
    }

    public HostRule(long id, long profileId, String domain, RuleKind kind, boolean enabled,
                    int ttlSec, MissingPolicy missingPolicy, long createdAt, long updatedAt,
                    List<RuleAddress> addresses, String source, Long subscriptionId) {
        this.id = id;
        this.profileId = profileId;
        this.domain = domain;
        this.kind = kind == null ? RuleKind.EXACT : kind;
        this.enabled = enabled;
        this.ttlSec = ttlSec;
        this.missingPolicy = missingPolicy == null ? MissingPolicy.FORWARD : missingPolicy;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        if (addresses == null) {
            this.addresses = Collections.emptyList();
        } else {
            List<RuleAddress> copy = new ArrayList<>(addresses);
            this.addresses = Collections.unmodifiableList(copy);
        }
        this.source = source == null ? "MANUAL" : source;
        this.subscriptionId = subscriptionId;
    }

    /** Convenience constructor for drafts/tests; defaults to profile 1, TTL 60, FORWARD. */
    public HostRule(long id, String domain, RuleKind kind, boolean enabled, int ttlSec,
                    MissingPolicy missingPolicy, long createdAt, long updatedAt,
                    List<RuleAddress> addresses) {
        this(id, DEFAULT_PROFILE_ID, domain, kind, enabled, ttlSec, missingPolicy,
                createdAt, updatedAt, addresses);
    }

    /** Legacy-compatible two-field constructor used only by older helpers/tests. */
    public HostRule(String domain, String ip, boolean enabled) {
        this(0L, DEFAULT_PROFILE_ID,
                domain == null ? "" : (domain.startsWith("*.") || domain.startsWith(".")
                        ? domain.substring(1) : domain),
                domain != null && (domain.startsWith("*.") || domain.startsWith("."))
                        ? RuleKind.SUFFIX : RuleKind.EXACT,
                enabled, DEFAULT_TTL_SECONDS, MissingPolicy.FORWARD, 0L, 0L,
                ip == null ? Collections.<RuleAddress>emptyList()
                        : Collections.singletonList(new RuleAddress(
                        ip.contains(":") ? RuleAddress.TYPE_AAAA : RuleAddress.TYPE_A, ip)));
    }

    public long getId() {
        return id;
    }

    public long getProfileId() {
        return profileId;
    }

    /** Canonical lowercase ASCII name without wildcard prefix or trailing dot. */
    public String getDomain() {
        return domain;
    }

    public RuleKind getKind() {
        return kind;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public int getTtlSec() {
        return ttlSec;
    }

    public MissingPolicy getMissingPolicy() {
        return missingPolicy;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public long getUpdatedAt() {
        return updatedAt;
    }

    public List<RuleAddress> getAddresses() {
        return addresses;
    }

    public String getSource() {
        return source;
    }

    public Long getSubscriptionId() {
        return subscriptionId;
    }

    public boolean isWildcard() {
        return kind != RuleKind.EXACT;
    }

    /** User-facing shorthand for the stored rule. */
    public String getDisplayDomain() {
        switch (kind) {
            case SUBDOMAINS:
                return "*." + domain;
            case SUFFIX:
                return "." + domain;
            default:
                return domain;
        }
    }

    public String getAddressSummary() {
        StringBuilder builder = new StringBuilder();
        for (RuleAddress address : addresses) {
            if (builder.length() > 0) {
                builder.append(", ");
            }
            builder.append(address.getAddress());
        }
        return builder.toString();
    }

    public List<String> getAddressesOfType(String rrtype) {
        List<String> result = new ArrayList<>();
        for (RuleAddress address : addresses) {
            if (address.getRrtype().equals(rrtype)) {
                result.add(address.getAddress());
            }
        }
        return result;
    }

    public HostRule withId(long newId) {
        return new HostRule(newId, profileId, domain, kind, enabled, ttlSec,
                missingPolicy, createdAt, updatedAt, addresses, source, subscriptionId);
    }

    public HostRule withEnabled(boolean newEnabled) {
        return new HostRule(id, profileId, domain, kind, newEnabled, ttlSec,
                missingPolicy, createdAt, updatedAt, addresses, source, subscriptionId);
    }

    public HostRule withAddresses(List<RuleAddress> newAddresses) {
        return new HostRule(id, profileId, domain, kind, enabled, ttlSec,
                missingPolicy, createdAt, updatedAt, newAddresses, source, subscriptionId);
    }

    public HostRule withSource(String newSource, Long newSubscriptionId) {
        return new HostRule(id, profileId, domain, kind, enabled, ttlSec,
                missingPolicy, createdAt, updatedAt, addresses, newSource, newSubscriptionId);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof HostRule)) {
            return false;
        }
        HostRule hostRule = (HostRule) o;
        return id == hostRule.id
                && profileId == hostRule.profileId
                && enabled == hostRule.enabled
                && ttlSec == hostRule.ttlSec
                && createdAt == hostRule.createdAt
                && updatedAt == hostRule.updatedAt
                && Objects.equals(domain, hostRule.domain)
                && kind == hostRule.kind
                && missingPolicy == hostRule.missingPolicy
                && Objects.equals(addresses, hostRule.addresses);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, profileId, domain, kind, enabled, ttlSec,
                missingPolicy, createdAt, updatedAt, addresses);
    }

    @Override
    public String toString() {
        return "HostRule{" + id + " " + getDisplayDomain() + " " + kind
                + " -> " + getAddressSummary() + ", enabled=" + enabled
                + ", ttl=" + ttlSec + ", missing=" + missingPolicy + "}";
    }
}
