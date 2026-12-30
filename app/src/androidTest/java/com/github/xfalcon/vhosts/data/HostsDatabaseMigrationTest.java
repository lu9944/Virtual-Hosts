package com.github.xfalcon.vhosts.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.github.xfalcon.vhosts.core.RuleSnapshot;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.UUID;

/**
 * Instrumented migration tests against the real Android SQLiteOpenHelper.
 * These require a device/emulator and are not a substitute for JVM tests.
 */
@RunWith(AndroidJUnit4.class)
public class HostsDatabaseMigrationTest {
    private Context context;
    private String dbName;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        dbName = "migration-" + UUID.randomUUID() + ".db";
        context.deleteDatabase(dbName);
    }

    @After
    public void tearDown() {
        context.deleteDatabase(dbName);
    }

    private void createLegacyDatabase(String name) {
        SQLiteDatabase db = context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null);
        db.execSQL("CREATE TABLE host_rules ("
                + "_id INTEGER PRIMARY KEY AUTOINCREMENT, "
                + "domain TEXT NOT NULL UNIQUE COLLATE NOCASE, "
                + "ip TEXT NOT NULL, "
                + "enabled INTEGER NOT NULL DEFAULT 1, "
                + "created_at INTEGER NOT NULL, "
                + "updated_at INTEGER NOT NULL)");
        ContentValues v1 = new ContentValues();
        v1.put("_id", 5);
        v1.put("domain", "nas.example.test");
        v1.put("ip", "2001:0db8:0:0:0:0:0:10");
        v1.put("enabled", 1);
        v1.put("created_at", 100L);
        v1.put("updated_at", 200L);
        db.insertOrThrow("host_rules", null, v1);
        ContentValues v2 = new ContentValues();
        v2.put("_id", 9);
        v2.put("domain", "*.example.test");
        v2.put("ip", "192.0.2.1");
        v2.put("enabled", 0);
        v2.put("created_at", 300L);
        v2.put("updated_at", 400L);
        db.insertOrThrow("host_rules", null, v2);
        db.setVersion(1);
        db.close();
    }

    @Test
    public void migratesV1PreservingIdsTimestampsAndLegacyWildcardSemantics() {
        createLegacyDatabase(dbName);
        HostsDatabase helper = HostsDatabase.createForTests(context, dbName);
        try {
            SQLiteDatabase db = helper.getWritableDatabase();
            RuleRepository repository = RuleRepository.forDatabase(helper);
            RuleSnapshot snapshot = repository.loadSnapshot();
            assertEquals(1L, snapshot.getRevision());
            assertEquals(2, snapshot.getAllRules().size());
            HostRule exact = null;
            HostRule wildcard = null;
            for (HostRule rule : snapshot.getAllRules()) {
                if (rule.getId() == 5L) {
                    exact = rule;
                } else if (rule.getId() == 9L) {
                    wildcard = rule;
                }
            }
            assertTrue(exact != null && wildcard != null);
            assertEquals("nas.example.test", exact.getDomain());
            assertEquals(RuleKind.EXACT, exact.getKind());
            assertEquals("2001:db8::10", exact.getAddresses().get(0).getAddress());
            assertEquals("AAAA", exact.getAddresses().get(0).getRrtype());
            assertEquals(60, exact.getTtlSec());
            assertEquals(MissingPolicy.FORWARD, exact.getMissingPolicy());
            assertEquals(100L, exact.getCreatedAt());
            assertEquals(200L, exact.getUpdatedAt());
            assertEquals(RuleKind.SUFFIX, wildcard.getKind());
            assertEquals("example.test", wildcard.getDomain());
            assertFalse(wildcard.isEnabled());
            assertEquals(300L, wildcard.getCreatedAt());

            try (Cursor cursor = db.rawQuery(
                    "SELECT name FROM sqlite_master WHERE type='table' AND name='host_rules'",
                    null)) {
                assertFalse(cursor.moveToFirst());
            }
            try (Cursor cursor = db.rawQuery("PRAGMA foreign_key_check", null)) {
                assertFalse(cursor.moveToFirst());
            }
        } finally {
            helper.close();
        }
        // Reopen the migrated database without triggering migration again.
        HostsDatabase reopened = HostsDatabase.createForTests(context, dbName);
        try {
            RuleSnapshot snapshot = RuleRepository.forDatabase(reopened).loadSnapshot();
            assertEquals(2, snapshot.getAllRules().size());
            assertEquals(1L, snapshot.getRevision());
        } finally {
            reopened.close();
        }
    }

    @Test
    public void invalidLegacyRowRollsBackEntireMigration() {
        SQLiteDatabase legacy = context.openOrCreateDatabase(dbName, Context.MODE_PRIVATE, null);
        legacy.execSQL("CREATE TABLE host_rules ("
                + "_id INTEGER PRIMARY KEY AUTOINCREMENT, "
                + "domain TEXT NOT NULL UNIQUE COLLATE NOCASE, "
                + "ip TEXT NOT NULL, "
                + "enabled INTEGER NOT NULL DEFAULT 1, "
                + "created_at INTEGER NOT NULL, "
                + "updated_at INTEGER NOT NULL)");
        ContentValues good = new ContentValues();
        good.put("_id", 1);
        good.put("domain", "good.test");
        good.put("ip", "192.0.2.1");
        good.put("created_at", 1L);
        good.put("updated_at", 1L);
        legacy.insertOrThrow("host_rules", null, good);
        ContentValues bad = new ContentValues();
        bad.put("_id", 2);
        bad.put("domain", "bad..domain");
        bad.put("ip", "192.0.2.2");
        bad.put("created_at", 1L);
        bad.put("updated_at", 1L);
        legacy.insertOrThrow("host_rules", null, bad);
        legacy.setVersion(1);
        legacy.close();

        HostsDatabase helper = HostsDatabase.createForTests(context, dbName);
        try {
            helper.getWritableDatabase();
            fail("invalid legacy row should abort migration");
        } catch (SQLiteException expected) {
            // Expected rollback.
        } finally {
            helper.close();
        }
        SQLiteDatabase verify = context.openOrCreateDatabase(dbName, Context.MODE_PRIVATE, null);
        try {
            try (Cursor cursor = verify.rawQuery(
                    "SELECT COUNT(*) FROM host_rules", null)) {
                assertTrue(cursor.moveToFirst());
                assertEquals(2, cursor.getInt(0));
            }
            try (Cursor cursor = verify.rawQuery(
                    "SELECT name FROM sqlite_master WHERE type='table' AND name='rules'", null)) {
                assertFalse(cursor.moveToFirst());
            }
        } finally {
            verify.close();
        }
    }
}
