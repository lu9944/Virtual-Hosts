package com.github.xfalcon.vhosts.data;

/**
 * What to do when a matching rule has no address for the requested family
 * (or no local data for an unconfigured RR type).
 */
public enum MissingPolicy {
    FORWARD,
    LOCAL_ONLY;

    public static MissingPolicy fromDb(String value) {
        if (value == null) {
            return null;
        }
        try {
            return MissingPolicy.valueOf(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
