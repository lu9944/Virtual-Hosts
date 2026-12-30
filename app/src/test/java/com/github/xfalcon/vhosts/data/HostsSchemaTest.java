package com.github.xfalcon.vhosts.data;

import org.junit.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Exercises the exact DDL used by Android against a real SQLite engine
 * (sqlite-jdbc on the JVM). Instrumentation tests cover SQLiteOpenHelper.
 */
public class HostsSchemaTest {
    private Connection open() throws Exception {
        Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:");
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA foreign_keys = ON");
            for (String ddl : HostsSchema.CREATE_STATEMENTS) {
                statement.execute(ddl);
            }
        }
        return connection;
    }

    private long insertRule(Connection connection, long profileId, String name,
                            String kind, int ttl, String policy, String source)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO rules(profile_id, name_ascii, kind, enabled, ttl_sec,"
                        + " missing_policy, created_at, updated_at, source)"
                        + " VALUES(?, ?, ?, 1, ?, ?, 1, 2, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            statement.setLong(1, profileId);
            statement.setString(2, name);
            statement.setString(3, kind);
            statement.setInt(4, ttl);
            statement.setString(5, policy);
            statement.setString(6, source);
            statement.executeUpdate();
            try (ResultSet keys = statement.getGeneratedKeys()) {
                assertTrue(keys.next());
                return keys.getLong(1);
            }
        }
    }

    private void insertAddress(Connection connection, long ruleId, String type, String address)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO rule_addresses(rule_id, rrtype, address, sort_order)"
                        + " VALUES(?, ?, ?, 0)")) {
            statement.setLong(1, ruleId);
            statement.setString(2, type);
            statement.setString(3, address);
            statement.executeUpdate();
        }
    }

    @Test
    public void dualStackMultiAddressAndCascadeDelete() throws Exception {
        try (Connection connection = open()) {
            long ruleId = insertRule(connection, 1, "nas.example.test", "EXACT", 60,
                    "LOCAL_ONLY", "MANUAL");
            insertAddress(connection, ruleId, "A", "192.0.2.10");
            insertAddress(connection, ruleId, "A", "192.0.2.11");
            insertAddress(connection, ruleId, "AAAA", "2001:db8::10");
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery(
                         "SELECT COUNT(*) FROM rule_addresses WHERE rule_id = " + ruleId)) {
                assertTrue(rs.next());
                assertEquals(3, rs.getInt(1));
            }
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("DELETE FROM rules WHERE id = " + ruleId);
            }
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM rule_addresses")) {
                assertTrue(rs.next());
                assertEquals(0, rs.getInt(1));
            }
        }
    }

    @Test
    public void uniqueRuleKeyAllowsSameNameDifferentKindsButNotDuplicates() throws Exception {
        try (Connection connection = open()) {
            insertRule(connection, 1, "example.test", "EXACT", 60, "FORWARD", "MANUAL");
            insertRule(connection, 1, "example.test", "SUFFIX", 60, "FORWARD", "MANUAL");
            insertRule(connection, 1, "EXAMPLE.TEST", "SUBDOMAINS", 60, "FORWARD", "MANUAL");
            try {
                insertRule(connection, 1, "example.test", "EXACT", 60, "FORWARD", "MANUAL");
                fail("duplicate rule key accepted");
            } catch (SQLException expected) {
                // NOCASE + unique key enforced.
            }
        }
    }

    @Test
    public void constraintsRejectInvalidKindTtlPolicyAndAddressType() throws Exception {
        try (Connection connection = open()) {
            try {
                insertRule(connection, 1, "bad.test", "WILDCARD", 60, "FORWARD", "MANUAL");
                fail("invalid kind accepted");
            } catch (SQLException expected) {
                // Expected.
            }
            try {
                insertRule(connection, 1, "ttl.test", "EXACT", 86401, "FORWARD", "MANUAL");
                fail("ttl out of range accepted");
            } catch (SQLException expected) {
                // Expected.
            }
            try {
                insertRule(connection, 1, "policy.test", "EXACT", 60, "DROP", "MANUAL");
                fail("invalid policy accepted");
            } catch (SQLException expected) {
                // Expected.
            }
            long id = insertRule(connection, 1, "addr.test", "EXACT", 60, "FORWARD", "MANUAL");
            try {
                insertAddress(connection, id, "CNAME", "192.0.2.1");
                fail("invalid rrtype accepted");
            } catch (SQLException expected) {
                // Expected.
            }
            try {
                insertAddress(connection, id, "A", "192.0.2.1");
                insertAddress(connection, id, "A", "192.0.2.1");
                fail("duplicate address accepted");
            } catch (SQLException expected) {
                // Expected.
            }
        }
    }

    @Test
    public void subscriptionCascadeDeletesOnlyOwnedRulesAndConfigStateExists() throws Exception {
        try (Connection connection = open()) {
            long manualId = insertRule(connection, 1, "manual.test", "EXACT", 60,
                    "FORWARD", "MANUAL");
            long subscriptionId;
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO subscriptions(profile_id, name, url) VALUES(1, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                statement.setString(1, "sub");
                statement.setString(2, "https://example.com/hosts");
                statement.executeUpdate();
                try (ResultSet keys = statement.getGeneratedKeys()) {
                    assertTrue(keys.next());
                    subscriptionId = keys.getLong(1);
                }
            }
            long subRuleId;
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO rules(profile_id, name_ascii, kind, enabled, ttl_sec,"
                            + " missing_policy, created_at, updated_at, source, subscription_id)"
                            + " VALUES(1, 'sub.test', 'EXACT', 1, 60, 'FORWARD', 1, 2,"
                            + " 'SUBSCRIPTION', ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                statement.setLong(1, subscriptionId);
                statement.executeUpdate();
                try (ResultSet keys = statement.getGeneratedKeys()) {
                    assertTrue(keys.next());
                    subRuleId = keys.getLong(1);
                }
            }
            assertTrue(subRuleId > 0);
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("DELETE FROM subscriptions WHERE id = " + subscriptionId);
            }
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery(
                         "SELECT id FROM rules ORDER BY id")) {
                assertTrue(rs.next());
                assertEquals(manualId, rs.getLong(1));
                assertFalse(rs.next());
            }
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery(
                         "SELECT revision FROM config_state WHERE singleton = 1")) {
                assertTrue(rs.next());
                assertEquals(0, rs.getInt(1));
            }
        }
    }
}
