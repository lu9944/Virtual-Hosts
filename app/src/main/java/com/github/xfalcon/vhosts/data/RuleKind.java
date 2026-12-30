package com.github.xfalcon.vhosts.data;

/**
 * How a rule matches a queried DNS name.
 *
 * <p>{@link #EXACT} matches only the stored name, {@link #SUBDOMAINS} matches
 * proper subdomains only (never the apex) and {@link #SUFFIX} matches both the
 * apex and all subdomains. Legacy {@code *.example.com} records from database
 * version 1 are migrated to {@link #SUFFIX} to preserve their original
 * root-matching behaviour.</p>
 */
public enum RuleKind {
    EXACT,
    SUBDOMAINS,
    SUFFIX;

    public static RuleKind fromDb(String value) {
        if (value == null) {
            return null;
        }
        try {
            return RuleKind.valueOf(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
