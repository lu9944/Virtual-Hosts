package com.github.xfalcon.vhosts.data;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * SQLite storage for rules, addresses, profiles, subscriptions and the
 * configuration revision. Version 1 uses the legacy single-table schema and is
 * migrated transactionally to version 2.
 */
public final class HostsDatabase extends SQLiteOpenHelper {
    private static volatile HostsDatabase instance;

    public static HostsDatabase getInstance(Context context) {
        if (instance == null) {
            synchronized (HostsDatabase.class) {
                if (instance == null) {
                    instance = new HostsDatabase(context.getApplicationContext(),
                            HostsSchema.DB_NAME, HostsSchema.DB_VERSION);
                }
            }
        }
        return instance;
    }

    HostsDatabase(Context context, String name, int version) {
        super(context, name, null, version);
    }

    /** Visible for instrumentation tests only. */
    static HostsDatabase createForTests(Context context, String name) {
        return new HostsDatabase(context.getApplicationContext(), name, HostsSchema.DB_VERSION);
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        if (tableExists(db, HostsSchema.LEGACY_TABLE_RULES)) {
            // Defensive path for a legacy file whose user_version was stale.
            migrateV1ToV2(db);
            return;
        }
        for (String statement : HostsSchema.CREATE_STATEMENTS) {
            db.execSQL(statement);
        }
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            migrateV1ToV2(db);
        }
    }

    private void migrateV1ToV2(SQLiteDatabase db) {
        if (!tableExists(db, HostsSchema.LEGACY_TABLE_RULES)) {
            throw new SQLiteException("Migration failed: missing host_rules table");
        }
        List<MigrationPlanner.LegacyRow> rows = new ArrayList<>();
        int enabledCount = 0;
        try (Cursor cursor = db.rawQuery("SELECT _id, domain, ip, enabled, created_at, updated_at "
                + "FROM host_rules ORDER BY _id ASC", null)) {
            while (cursor.moveToNext()) {
                boolean enabled = cursor.getInt(3) != 0;
                if (enabled) {
                    enabledCount++;
                }
                rows.add(new MigrationPlanner.LegacyRow(
                        cursor.getLong(0),
                        cursor.getString(1),
                        cursor.getString(2),
                        enabled,
                        cursor.getLong(4),
                        cursor.getLong(5)));
            }
        }
        List<HostRule> migrated;
        try {
            migrated = MigrationPlanner.plan(rows);
        } catch (MigrationPlanner.MigrationException e) {
            throw new SQLiteException("Migration failed: " + e.getMessage());
        }

        for (String statement : HostsSchema.CREATE_STATEMENTS) {
            db.execSQL(statement);
        }
        for (HostRule rule : migrated) {
            ContentValues values = new ContentValues();
            values.put("id", rule.getId());
            values.put("profile_id", rule.getProfileId());
            values.put("name_ascii", rule.getDomain());
            values.put("kind", rule.getKind().name());
            values.put("enabled", rule.isEnabled() ? 1 : 0);
            values.put("ttl_sec", rule.getTtlSec());
            values.put("missing_policy", rule.getMissingPolicy().name());
            values.put("created_at", rule.getCreatedAt());
            values.put("updated_at", rule.getUpdatedAt());
            values.put("source", "MANUAL");
            long rowId = db.insertOrThrow("rules", null, values);
            if (rowId != rule.getId()) {
                throw new SQLiteException("Migration failed: inserted id mismatch for "
                        + rule.getId());
            }
            for (RuleAddress address : rule.getAddresses()) {
                ContentValues addressValues = new ContentValues();
                addressValues.put("rule_id", rule.getId());
                addressValues.put("rrtype", address.getRrtype());
                addressValues.put("address", address.getAddress());
                addressValues.put("sort_order", address.getSortOrder());
                db.insertOrThrow("rule_addresses", null, addressValues);
            }
        }

        // Verification before switching (still inside the framework transaction).
        int ruleCount = queryInt(db, "SELECT COUNT(*) FROM rules");
        int dbEnabledCount = queryInt(db, "SELECT COUNT(*) FROM rules WHERE enabled = 1");
        int addressCount = queryInt(db, "SELECT COUNT(*) FROM rule_addresses");
        if (ruleCount != rows.size() || dbEnabledCount != enabledCount
                || addressCount != rows.size()) {
            throw new SQLiteException("Migration verification failed: counts mismatch");
        }
        Set<Long> expectedIds = new HashSet<>();
        for (HostRule rule : migrated) {
            expectedIds.add(rule.getId());
        }
        Set<Long> actualIds = new HashSet<>();
        try (Cursor cursor = db.rawQuery("SELECT id FROM rules", null)) {
            while (cursor.moveToNext()) {
                actualIds.add(cursor.getLong(0));
            }
        }
        if (!expectedIds.equals(actualIds)) {
            throw new SQLiteException("Migration verification failed: ID set mismatch");
        }
        try (Cursor cursor = db.rawQuery("PRAGMA foreign_key_check", null)) {
            if (cursor.moveToFirst()) {
                throw new SQLiteException("Migration verification failed: foreign key check");
            }
        }
        db.execSQL("UPDATE config_state SET revision = 1 WHERE singleton = 1");
        db.execSQL("DROP TABLE host_rules");
    }

    private static boolean tableExists(SQLiteDatabase db, String table) {
        try (Cursor cursor = db.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", new String[]{table})) {
            return cursor.moveToFirst();
        }
    }

    private static int queryInt(SQLiteDatabase db, String sql) {
        try (Cursor cursor = db.rawQuery(sql, null)) {
            return cursor.moveToFirst() ? cursor.getInt(0) : 0;
        }
    }
}
