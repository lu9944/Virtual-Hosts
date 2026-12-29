package com.github.xfalcon.vhosts.data;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

/**
 * SQLite storage for host resolution rules.
 */
public final class HostsDatabase extends SQLiteOpenHelper {
    private static final String DB_NAME = "virtual_hosts.db";
    private static final int DB_VERSION = 1;

    private static final String TABLE_RULES = "host_rules";
    private static final String COL_ID = "_id";
    private static final String COL_DOMAIN = "domain";
    private static final String COL_IP = "ip";
    private static final String COL_ENABLED = "enabled";
    private static final String COL_CREATED_AT = "created_at";
    private static final String COL_UPDATED_AT = "updated_at";

    private static final String CREATE_TABLE = "CREATE TABLE " + TABLE_RULES + " ("
            + COL_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, "
            + COL_DOMAIN + " TEXT NOT NULL UNIQUE COLLATE NOCASE, "
            + COL_IP + " TEXT NOT NULL, "
            + COL_ENABLED + " INTEGER NOT NULL DEFAULT 1, "
            + COL_CREATED_AT + " INTEGER NOT NULL, "
            + COL_UPDATED_AT + " INTEGER NOT NULL)";

    private static volatile HostsDatabase instance;

    public static HostsDatabase getInstance(Context context) {
        if (instance == null) {
            synchronized (HostsDatabase.class) {
                if (instance == null) {
                    instance = new HostsDatabase(context.getApplicationContext());
                }
            }
        }
        return instance;
    }

    private HostsDatabase(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL(CREATE_TABLE);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Bump DB_VERSION and add migrations here when the schema changes.
    }

    public synchronized List<HostRule> getAllHosts() {
        return queryHosts(null, null);
    }

    public synchronized List<HostRule> getEnabledHosts() {
        return queryHosts(COL_ENABLED + " = 1", null);
    }

    public synchronized int getEnabledCount() {
        SQLiteDatabase db = getReadableDatabase();
        long count = DatabaseUtils.longForQuery(
                db,
                "SELECT COUNT(*) FROM " + TABLE_RULES + " WHERE " + COL_ENABLED + " = 1",
                null
        );
        return (int) count;
    }

    public synchronized HostRule findByDomain(String domain) {
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor cursor = db.query(
                TABLE_RULES, null, COL_DOMAIN + " = ?", new String[]{domain},
                null, null, null, "1")) {
            if (cursor.moveToFirst()) {
                return readRule(cursor);
            }
        }
        return null;
    }

    public synchronized long insertHost(HostRule rule) {
        SQLiteDatabase db = getWritableDatabase();
        long now = System.currentTimeMillis();
        ContentValues values = new ContentValues();
        values.put(COL_DOMAIN, rule.getDomain());
        values.put(COL_IP, rule.getIp());
        values.put(COL_ENABLED, rule.isEnabled() ? 1 : 0);
        values.put(COL_CREATED_AT, now);
        values.put(COL_UPDATED_AT, now);
        return db.insertOrThrow(TABLE_RULES, null, values);
    }

    public synchronized int updateHost(HostRule rule) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_DOMAIN, rule.getDomain());
        values.put(COL_IP, rule.getIp());
        values.put(COL_ENABLED, rule.isEnabled() ? 1 : 0);
        values.put(COL_UPDATED_AT, System.currentTimeMillis());
        return db.update(TABLE_RULES, values, COL_ID + " = ?",
                new String[]{String.valueOf(rule.getId())});
    }

    public synchronized int setEnabled(long id, boolean enabled) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_ENABLED, enabled ? 1 : 0);
        return db.update(TABLE_RULES, values, COL_ID + " = ?",
                new String[]{String.valueOf(id)});
    }

    public synchronized int deleteHost(long id) {
        SQLiteDatabase db = getWritableDatabase();
        return db.delete(TABLE_RULES, COL_ID + " = ?", new String[]{String.valueOf(id)});
    }

    private List<HostRule> queryHosts(String selection, String[] selectionArgs) {
        List<HostRule> rules = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor cursor = db.query(
                TABLE_RULES, null, selection, selectionArgs,
                null, null, COL_ID + " DESC")) {
            while (cursor.moveToNext()) {
                rules.add(readRule(cursor));
            }
        }
        return rules;
    }

    private HostRule readRule(Cursor cursor) {
        long id = cursor.getLong(cursor.getColumnIndexOrThrow(COL_ID));
        String domain = cursor.getString(cursor.getColumnIndexOrThrow(COL_DOMAIN));
        String ip = cursor.getString(cursor.getColumnIndexOrThrow(COL_IP));
        boolean enabled = cursor.getInt(cursor.getColumnIndexOrThrow(COL_ENABLED)) != 0;
        long createdAt = cursor.getLong(cursor.getColumnIndexOrThrow(COL_CREATED_AT));
        long updatedAt = cursor.getLong(cursor.getColumnIndexOrThrow(COL_UPDATED_AT));
        return new HostRule(id, domain, ip, enabled, createdAt, updatedAt);
    }
}
