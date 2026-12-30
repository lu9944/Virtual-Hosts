package com.github.xfalcon.vhosts.data;

import java.util.Objects;

/**
 * One canonical address belonging to a rule. {@code rrtype} is either
 * {@code A} or {@code AAAA}.
 */
public final class RuleAddress {
    public static final String TYPE_A = "A";
    public static final String TYPE_AAAA = "AAAA";

    private final String rrtype;
    private final String address;
    private final int sortOrder;

    public RuleAddress(String rrtype, String address) {
        this(rrtype, address, 0);
    }

    public RuleAddress(String rrtype, String address, int sortOrder) {
        this.rrtype = rrtype;
        this.address = address;
        this.sortOrder = sortOrder;
    }

    public String getRrtype() {
        return rrtype;
    }

    public String getAddress() {
        return address;
    }

    public int getSortOrder() {
        return sortOrder;
    }

    public RuleAddress withSortOrder(int newSortOrder) {
        return new RuleAddress(rrtype, address, newSortOrder);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof RuleAddress)) {
            return false;
        }
        RuleAddress that = (RuleAddress) o;
        return Objects.equals(rrtype, that.rrtype) && Objects.equals(address, that.address);
    }

    @Override
    public int hashCode() {
        return Objects.hash(rrtype, address);
    }

    @Override
    public String toString() {
        return rrtype + " " + address;
    }
}
