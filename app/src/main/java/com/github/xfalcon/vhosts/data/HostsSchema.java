package com.github.xfalcon.vhosts.data;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Database schema constants shared by {@link HostsDatabase} and JVM schema
 * tests. Version 2 keeps profiles, rules, addresses, subscriptions and a
 * monotonic configuration revision.
 */
public final class HostsSchema {
    public static final String DB_NAME = "virtual_hosts.db";
    public static final int DB_VERSION = 2;

    public static final String TABLE_PROFILES = "profiles";
    public static final String TABLE_RULES = "rules";
    public static final String TABLE_ADDRESSES = "rule_addresses";
    public static final String TABLE_CONFIG_STATE = "config_state";
    public static final String TABLE_SUBSCRIPTIONS = "subscriptions";
    public static final String LEGACY_TABLE_RULES = "host_rules";

    public static final List<String> CREATE_STATEMENTS = Arrays.asList(
            "CREATE TABLE profiles ("
                    + "id INTEGER PRIMARY KEY, "
                    + "name TEXT NOT NULL UNIQUE)",
            "INSERT INTO profiles(id, name) VALUES (1, 'Default')",
            "CREATE TABLE subscriptions ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                    + "profile_id INTEGER NOT NULL REFERENCES profiles(id) ON DELETE CASCADE, "
                    + "name TEXT NOT NULL, "
                    + "url TEXT NOT NULL UNIQUE, "
                    + "enabled INTEGER NOT NULL DEFAULT 1 CHECK (enabled IN (0, 1)), "
                    + "last_etag TEXT, "
                    + "last_modified TEXT, "
                    + "last_attempt_at INTEGER, "
                    + "last_success_at INTEGER, "
                    + "last_error TEXT, "
                    + "last_valid_payload TEXT, "
                    + "last_valid_hash TEXT, "
                    + "previous_payload TEXT, "
                    + "previous_hash TEXT, "
                    + "previous_saved_at INTEGER)",
            "CREATE TABLE rules ("
                    + "id INTEGER PRIMARY KEY, "
                    + "profile_id INTEGER NOT NULL REFERENCES profiles(id) ON DELETE CASCADE, "
                    + "name_ascii TEXT NOT NULL COLLATE NOCASE, "
                    + "kind TEXT NOT NULL CHECK (kind IN ('EXACT', 'SUBDOMAINS', 'SUFFIX')), "
                    + "enabled INTEGER NOT NULL CHECK (enabled IN (0, 1)), "
                    + "ttl_sec INTEGER NOT NULL DEFAULT 60 CHECK (ttl_sec BETWEEN 0 AND 86400), "
                    + "missing_policy TEXT NOT NULL DEFAULT 'FORWARD' "
                    + "CHECK (missing_policy IN ('FORWARD', 'LOCAL_ONLY')), "
                    + "created_at INTEGER NOT NULL, "
                    + "updated_at INTEGER NOT NULL, "
                    + "source TEXT NOT NULL DEFAULT 'MANUAL' "
                    + "CHECK (source IN ('MANUAL', 'IMPORT', 'SUBSCRIPTION')), "
                    + "subscription_id INTEGER REFERENCES subscriptions(id) ON DELETE CASCADE, "
                    + "UNIQUE (profile_id, name_ascii, kind))",
            "CREATE TABLE rule_addresses ("
                    + "rule_id INTEGER NOT NULL REFERENCES rules(id) ON DELETE CASCADE, "
                    + "rrtype TEXT NOT NULL CHECK (rrtype IN ('A', 'AAAA')), "
                    + "address TEXT NOT NULL, "
                    + "sort_order INTEGER NOT NULL DEFAULT 0, "
                    + "PRIMARY KEY (rule_id, rrtype, address))",
            "CREATE INDEX ix_rules_active ON rules(profile_id, enabled)",
            "CREATE INDEX ix_rules_subscription ON rules(subscription_id)",
            "CREATE TABLE config_state ("
                    + "singleton INTEGER PRIMARY KEY CHECK (singleton = 1), "
                    + "revision INTEGER NOT NULL)",
            "INSERT INTO config_state(singleton, revision) VALUES (1, 0)"
    );

    public static List<String> createStatements() {
        return new ArrayList<>(CREATE_STATEMENTS);
    }

    private HostsSchema() {
    }
}
