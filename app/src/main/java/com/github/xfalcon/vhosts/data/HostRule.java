package com.github.xfalcon.vhosts.data;

/**
 * One persistent hostname -> IP mapping stored in SQLite.
 * Wildcard domains are stored in canonical form, e.g. {@code *.example.com}.
 */
public final class HostRule {
    private final long id;
    private final String domain;
    private final String ip;
    private final boolean enabled;
    private final long createdAt;
    private final long updatedAt;

    public HostRule(long id, String domain, String ip, boolean enabled, long createdAt, long updatedAt) {
        this.id = id;
        this.domain = domain;
        this.ip = ip;
        this.enabled = enabled;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public HostRule(String domain, String ip, boolean enabled) {
        this(0L, domain, ip, enabled, 0L, 0L);
    }

    public long getId() {
        return id;
    }

    public String getDomain() {
        return domain;
    }

    public String getIp() {
        return ip;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public long getUpdatedAt() {
        return updatedAt;
    }

    public boolean isWildcard() {
        return domain != null && domain.startsWith("*.");
    }

    /**
     * Returns the key used by {@code DnsChange} for exact/wildcard matching.
     * For example {@code example.com -> example.com.} and
     * {@code *.example.com -> .example.com.}.
     */
    public String getMatchKey() {
        String base = domain == null ? "" : domain;
        if (base.startsWith("*.")) {
            base = base.substring(1);
        }
        if (!base.endsWith(".")) {
            base = base + ".";
        }
        return base;
    }

    public HostRule withId(long newId) {
        return new HostRule(newId, domain, ip, enabled, createdAt, updatedAt);
    }

    public HostRule withEnabled(boolean newEnabled) {
        return new HostRule(id, domain, ip, newEnabled, createdAt, updatedAt);
    }
}
