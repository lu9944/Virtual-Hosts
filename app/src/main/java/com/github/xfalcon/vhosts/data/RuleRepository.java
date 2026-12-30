package com.github.xfalcon.vhosts.data;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteConstraintException;
import android.database.sqlite.SQLiteDatabase;

import com.github.xfalcon.vhosts.core.BackupCodec;
import com.github.xfalcon.vhosts.core.ImportPlanner;
import com.github.xfalcon.vhosts.core.RuleSnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Transactional repository for rules and addresses. All writes update the
 * configuration revision in the same transaction. Callers must invoke these
 * methods off the UI thread.
 */
public final class RuleRepository {
    private static volatile RuleRepository instance;

    public enum ErrorCode {
        VALIDATION,
        DUPLICATE,
        NOT_FOUND,
        REVISION_CONFLICT,
        DATABASE
    }

    public static final class RuleException extends Exception {
        public final ErrorCode code;

        public RuleException(ErrorCode code, String message) {
            super(message);
            this.code = code;
        }

        public RuleException(ErrorCode code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }
    }

    public static final class WriteResult {
        public final long id;
        public final long revision;

        WriteResult(long id, long revision) {
            this.id = id;
            this.revision = revision;
        }
    }

    public static final class BulkResult {
        public final int changed;
        public final long revision;

        BulkResult(int changed, long revision) {
            this.changed = changed;
            this.revision = revision;
        }
    }

    public static final class RuleFilter {
        public final long profileId;
        public final String query;
        public final Boolean enabled;
        public final RuleKind kind;

        public RuleFilter(long profileId, String query, Boolean enabled, RuleKind kind) {
            this.profileId = profileId;
            this.query = query == null ? "" : query.trim();
            this.enabled = enabled;
            this.kind = kind;
        }
    }

    public static final class RulePage {
        public final List<HostRule> rules;
        public final int totalCount;
        public final int enabledCount;
        public final int filteredCount;

        RulePage(List<HostRule> rules, int totalCount, int enabledCount, int filteredCount) {
            this.rules = Collections.unmodifiableList(rules);
            this.totalCount = totalCount;
            this.enabledCount = enabledCount;
            this.filteredCount = filteredCount;
        }
    }

    public static final class BackupExport {
        public final String json;
        public final long revision;
        public final int ruleCount;

        BackupExport(String json, long revision, int ruleCount) {
            this.json = json;
            this.revision = revision;
            this.ruleCount = ruleCount;
        }
    }

    public static final class ImportPreview {
        public final ImportPlanner.ImportPlan plan;
        public final long baseRevision;

        ImportPreview(ImportPlanner.ImportPlan plan, long baseRevision) {
            this.plan = plan;
            this.baseRevision = baseRevision;
        }
    }

    public static final class ImportApplyResult {
        public final ImportPlanner.ImportPlan plan;
        public final long revision;

        ImportApplyResult(ImportPlanner.ImportPlan plan, long revision) {
            this.plan = plan;
            this.revision = revision;
        }
    }

    public enum RestorePolicy {
        CANCEL_IF_CONFLICT,
        KEEP_EXISTING,
        MERGE_ADDRESSES
    }

    public static final class RestoreConflict {
        public final HostRule original;
        public final HostRule existing;

        RestoreConflict(HostRule original, HostRule existing) {
            this.original = original;
            this.existing = existing;
        }
    }

    public static final class RestoreResult {
        public final int restored;
        public final int merged;
        public final List<RestoreConflict> conflicts;
        public final long revision;

        RestoreResult(int restored, int merged, List<RestoreConflict> conflicts, long revision) {
            this.restored = restored;
            this.merged = merged;
            this.conflicts = Collections.unmodifiableList(conflicts);
            this.revision = revision;
        }
    }

    public static final class Profile {
        public final long id;
        public final String name;

        Profile(long id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    private interface TransactionWork<T> {
        T run(SQLiteDatabase db) throws RuleException;
    }

    private final HostsDatabase database;

    private RuleRepository(Context context) {
        this.database = HostsDatabase.getInstance(context.getApplicationContext());
    }

    public static RuleRepository getInstance(Context context) {
        if (instance == null) {
            synchronized (RuleRepository.class) {
                if (instance == null) {
                    instance = new RuleRepository(context);
                }
            }
        }
        return instance;
    }

    /** Visible for tests. */
    public static RuleRepository forDatabase(HostsDatabase database) {
        return new RuleRepository(database);
    }

    private RuleRepository(HostsDatabase database) {
        this.database = database;
    }

    // ---------------------------------------------------------------------
    // Reads
    // ---------------------------------------------------------------------

    public RuleSnapshot loadSnapshot() {
        return loadSnapshot(HostRule.DEFAULT_PROFILE_ID);
    }

    public RuleSnapshot loadSnapshot(long profileId) {
        SQLiteDatabase db = database.getReadableDatabase();
        db.beginTransaction();
        try {
            long revision = getRevision(db);
            List<HostRule> rules = queryRules(db, profileId, null, null, null);
            RuleSnapshot snapshot = RuleSnapshot.fromRules(profileId, revision, rules);
            db.setTransactionSuccessful();
            return snapshot;
        } finally {
            db.endTransaction();
        }
    }

    public long getRevision() {
        return getRevision(database.getReadableDatabase());
    }

    public Profile getDefaultProfile() {
        SQLiteDatabase db = database.getReadableDatabase();
        try (Cursor cursor = db.rawQuery(
                "SELECT id, name FROM profiles ORDER BY id ASC", null)) {
            if (cursor.moveToFirst()) {
                return new Profile(cursor.getLong(0), cursor.getString(1));
            }
        }
        return new Profile(HostRule.DEFAULT_PROFILE_ID, "Default");
    }

    public List<Profile> getProfiles() {
        List<Profile> result = new ArrayList<>();
        SQLiteDatabase db = database.getReadableDatabase();
        try (Cursor cursor = db.rawQuery(
                "SELECT id, name FROM profiles ORDER BY id ASC", null)) {
            while (cursor.moveToNext()) {
                result.add(new Profile(cursor.getLong(0), cursor.getString(1)));
            }
        }
        return result;
    }

    public HostRule findRule(long id) {
        SQLiteDatabase db = database.getReadableDatabase();
        List<HostRule> rules = queryRules(db, null, "id = ?",
                new String[]{String.valueOf(id)}, null);
        return rules.isEmpty() ? null : rules.get(0);
    }

    public HostRule findByKey(long profileId, String name, RuleKind kind) {
        SQLiteDatabase db = database.getReadableDatabase();
        List<HostRule> rules = queryRules(db, profileId,
                "name_ascii = ? AND kind = ?",
                new String[]{name, kind.name()}, null);
        return rules.isEmpty() ? null : rules.get(0);
    }

    public RulePage queryRulesPage(RuleFilter filter, int limit, int offset) {
        SQLiteDatabase db = database.getReadableDatabase();
        db.beginTransaction();
        try {
            long profileId = filter.profileId <= 0 ? HostRule.DEFAULT_PROFILE_ID : filter.profileId;
            int total = countQuery(db, "SELECT COUNT(*) FROM rules WHERE profile_id = ?",
                    new String[]{String.valueOf(profileId)});
            int enabled = countQuery(db,
                    "SELECT COUNT(*) FROM rules WHERE profile_id = ? AND enabled = 1",
                    new String[]{String.valueOf(profileId)});
            StringBuilder where = new StringBuilder("r.profile_id = ?");
            List<String> args = new ArrayList<>();
            args.add(String.valueOf(profileId));
            if (filter.enabled != null) {
                where.append(" AND r.enabled = ?");
                args.add(filter.enabled ? "1" : "0");
            }
            if (filter.kind != null) {
                where.append(" AND r.kind = ?");
                args.add(filter.kind.name());
            }
            if (!filter.query.isEmpty()) {
                String escaped = escapeLike(filter.query.toLowerCase(Locale.ROOT));
                String pattern = "%" + escaped + "%";
                where.append(" AND (r.name_ascii LIKE ? ESCAPE '\\'"
                        + " OR r.kind LIKE ? ESCAPE '\\'"
                        + " OR EXISTS (SELECT 1 FROM rule_addresses a"
                        + " WHERE a.rule_id = r.id AND a.address LIKE ? ESCAPE '\\'))");
                args.add(pattern);
                args.add(pattern);
                args.add(pattern);
            }
            String whereSql = where.toString();
            String[] argArray = args.toArray(new String[0]);
            int filtered = countQuery(db, "SELECT COUNT(*) FROM rules r WHERE " + whereSql,
                    argArray);
            int safeLimit = Math.max(1, Math.min(limit, 500));
            int safeOffset = Math.max(0, offset);
            List<String> pageArgs = new ArrayList<>(args);
            pageArgs.add(String.valueOf(safeLimit));
            pageArgs.add(String.valueOf(safeOffset));
            List<HostRule> rules = queryRulesSql(db,
                    "SELECT r.* FROM rules r WHERE " + whereSql
                            + " ORDER BY r.id DESC LIMIT ? OFFSET ?",
                    pageArgs.toArray(new String[0]));
            db.setTransactionSuccessful();
            return new RulePage(rules, total, enabled, filtered);
        } finally {
            db.endTransaction();
        }
    }

    public BackupExport exportBackup() {
        SQLiteDatabase db = database.getReadableDatabase();
        db.beginTransaction();
        try {
            List<Profile> profiles = new ArrayList<>();
            try (Cursor cursor = db.rawQuery(
                    "SELECT id, name FROM profiles ORDER BY id ASC", null)) {
                while (cursor.moveToNext()) {
                    profiles.add(new Profile(cursor.getLong(0), cursor.getString(1)));
                }
            }
            List<BackupCodec.BackupProfile> backupProfiles = new ArrayList<>();
            int ruleCount = 0;
            for (Profile profile : profiles) {
                List<HostRule> rules = queryRules(db, profile.id, null, null, null);
                List<BackupCodec.BackupRule> backupRules = new ArrayList<>();
                for (HostRule rule : rules) {
                    backupRules.add(new BackupCodec.BackupRule(rule.getDomain(), rule.getKind(),
                            rule.isEnabled(), rule.getAddresses(), rule.getTtlSec(),
                            rule.getMissingPolicy(), rule.getCreatedAt(), rule.getUpdatedAt()));
                    ruleCount++;
                }
                backupProfiles.add(new BackupCodec.BackupProfile(profile.name, backupRules));
            }
            long revision = getRevision(db);
            db.setTransactionSuccessful();
            return new BackupExport(BackupCodec.encode(backupProfiles), revision, ruleCount);
        } finally {
            db.endTransaction();
        }
    }

    public ImportPreview previewImport(BackupCodec.BackupData data, boolean replaceMode) {
        SQLiteDatabase db = database.getReadableDatabase();
        db.beginTransaction();
        try {
            Map<String, List<HostRule>> existing = loadAllRulesByProfileName(db);
            ImportPlanner.ImportPlan plan = ImportPlanner.plan(data, existing, replaceMode);
            long revision = getRevision(db);
            db.setTransactionSuccessful();
            return new ImportPreview(plan, revision);
        } finally {
            db.endTransaction();
        }
    }

    // ---------------------------------------------------------------------
    // Writes
    // ---------------------------------------------------------------------

    public WriteResult insertRule(HostRule input) throws RuleException {
        final HostRule rule = validateRule(input);
        return inTransaction(db -> {
            ensureProfileExists(db, rule.getProfileId());
            checkDuplicate(db, rule.getProfileId(), rule.getDomain(), rule.getKind(), -1L);
            long now = System.currentTimeMillis();
            long createdAt = rule.getCreatedAt() > 0 ? rule.getCreatedAt() : now;
            long updatedAt = rule.getUpdatedAt() > 0 ? rule.getUpdatedAt() : createdAt;
            long id = insertRuleRow(db, rule, 0L, rule.getSource(),
                    rule.getSubscriptionId(), createdAt, updatedAt);
            long revision = incrementRevision(db);
            return new WriteResult(id, revision);
        });
    }

    public WriteResult updateRule(HostRule input) throws RuleException {
        final HostRule rule = validateRule(input);
        return inTransaction(db -> {
            ensureProfileExists(db, rule.getProfileId());
            HostRule existing = findRuleById(db, rule.getId());
            if (existing == null) {
                throw new RuleException(ErrorCode.NOT_FOUND, "Rule not found");
            }
            checkDuplicate(db, rule.getProfileId(), rule.getDomain(), rule.getKind(), rule.getId());
            ContentValues values = new ContentValues();
            values.put("profile_id", rule.getProfileId());
            values.put("name_ascii", rule.getDomain());
            values.put("kind", rule.getKind().name());
            values.put("enabled", rule.isEnabled() ? 1 : 0);
            values.put("ttl_sec", rule.getTtlSec());
            values.put("missing_policy", rule.getMissingPolicy().name());
            values.put("updated_at", System.currentTimeMillis());
            values.put("source", "MANUAL");
            values.putNull("subscription_id");
            int changed = db.update("rules", values, "id = ?",
                    new String[]{String.valueOf(rule.getId())});
            if (changed == 0) {
                throw new RuleException(ErrorCode.NOT_FOUND, "Rule not found");
            }
            db.delete("rule_addresses", "rule_id = ?",
                    new String[]{String.valueOf(rule.getId())});
            insertAddresses(db, rule.getId(), rule.getAddresses());
            long revision = incrementRevision(db);
            return new WriteResult(rule.getId(), revision);
        });
    }

    public BulkResult setEnabled(long id, boolean enabled) throws RuleException {
        return bulkSetEnabled(Collections.singletonList(id), enabled);
    }

    public BulkResult bulkSetEnabled(List<Long> ids, boolean enabled) throws RuleException {
        if (ids == null || ids.isEmpty()) {
            return new BulkResult(0, getRevision());
        }
        return inTransaction(db -> {
            int changed = 0;
            long now = System.currentTimeMillis();
            for (Long id : ids) {
                if (id == null) {
                    continue;
                }
                ContentValues values = new ContentValues();
                values.put("enabled", enabled ? 1 : 0);
                values.put("updated_at", now);
                changed += db.update("rules", values, "id = ?",
                        new String[]{String.valueOf(id)});
            }
            long revision = changed > 0 ? incrementRevision(db) : getRevision(db);
            return new BulkResult(changed, revision);
        });
    }

    public BulkResult deleteRules(List<Long> ids) throws RuleException {
        if (ids == null || ids.isEmpty()) {
            return new BulkResult(0, getRevision());
        }
        return inTransaction(db -> {
            int changed = 0;
            for (Long id : ids) {
                if (id == null) {
                    continue;
                }
                changed += db.delete("rules", "id = ?",
                        new String[]{String.valueOf(id)});
            }
            long revision = changed > 0 ? incrementRevision(db) : getRevision(db);
            return new BulkResult(changed, revision);
        });
    }

    public BulkResult deleteRule(long id) throws RuleException {
        return deleteRules(Collections.singletonList(id));
    }

    public RestoreResult restoreRules(List<HostRule> rules, RestorePolicy policy)
            throws RuleException {
        if (rules == null || rules.isEmpty()) {
            return new RestoreResult(0, 0, Collections.<RestoreConflict>emptyList(), getRevision());
        }
        final RestorePolicy effectivePolicy = policy == null
                ? RestorePolicy.CANCEL_IF_CONFLICT : policy;
        List<HostRule> normalizedInputs = new ArrayList<>();
        for (HostRule rule : rules) {
            normalizedInputs.add(validateRule(rule));
        }
        return inTransaction(db -> {
            List<RestoreConflict> conflicts = new ArrayList<>();
            List<HostRule> freeRestores = new ArrayList<>();
            List<RestoreConflict> mergeable = new ArrayList<>();
            for (HostRule rule : normalizedInputs) {
                HostRule byId = findRuleById(db, rule.getId());
                HostRule byKey = findRuleByKey(db, rule.getProfileId(), rule.getDomain(),
                        rule.getKind(), 0L);
                HostRule conflict = byKey != null ? byKey : byId;
                if (conflict == null) {
                    freeRestores.add(rule);
                } else {
                    RestoreConflict item = new RestoreConflict(rule, conflict);
                    conflicts.add(item);
                    mergeable.add(item);
                }
            }
            if (effectivePolicy == RestorePolicy.CANCEL_IF_CONFLICT && !conflicts.isEmpty()) {
                return new RestoreResult(0, 0, conflicts, getRevision(db));
            }
            int restored = 0;
            int merged = 0;
            for (HostRule rule : freeRestores) {
                ensureProfileExists(db, rule.getProfileId());
                Long subscriptionId = rule.getSubscriptionId();
                String source = rule.getSource();
                if (subscriptionId != null && !existsSubscription(db, subscriptionId)) {
                    subscriptionId = null;
                    source = "MANUAL";
                }
                insertRuleRow(db, rule, rule.getId(), source, subscriptionId,
                        rule.getCreatedAt(), rule.getUpdatedAt());
                restored++;
            }
            if (effectivePolicy == RestorePolicy.MERGE_ADDRESSES) {
                for (RestoreConflict conflict : mergeable) {
                    HostRule existing = conflict.existing;
                    List<RuleAddress> combined = new ArrayList<>(existing.getAddresses());
                    combined.addAll(conflict.original.getAddresses());
                    List<RuleAddress> normalized = normalizeAddressesStrict(combined);
                    ContentValues values = new ContentValues();
                    values.put("updated_at", System.currentTimeMillis());
                    db.update("rules", values, "id = ?",
                            new String[]{String.valueOf(existing.getId())});
                    db.delete("rule_addresses", "rule_id = ?",
                            new String[]{String.valueOf(existing.getId())});
                    insertAddresses(db, existing.getId(), normalized);
                    merged++;
                }
            }
            long revision = (restored > 0 || merged > 0) ? incrementRevision(db) : getRevision(db);
            return new RestoreResult(restored, merged, conflicts, revision);
        });
    }

    public ImportApplyResult applyImport(BackupCodec.BackupData data, boolean replaceMode,
                                         long expectedRevision) throws RuleException {
        return inTransaction(db -> {
            long currentRevision = getRevision(db);
            if (expectedRevision >= 0 && currentRevision != expectedRevision) {
                throw new RuleException(ErrorCode.REVISION_CONFLICT,
                        "Preview is stale; recalculate changes");
            }
            Map<String, List<HostRule>> existing = loadAllRulesByProfileName(db);
            ImportPlanner.ImportPlan plan = ImportPlanner.plan(data, existing, replaceMode);
            Map<String, Long> profileIds = new HashMap<>();
            for (Profile profile : listProfiles(db)) {
                profileIds.put(profile.name, profile.id);
            }
            for (BackupCodec.BackupProfile profile : data.profiles) {
                if (!profileIds.containsKey(profile.name)) {
                    long id = ensureProfileByName(db, profile.name);
                    profileIds.put(profile.name, id);
                }
            }
            // Reload existing rules after any profile creation (keys unchanged).
            Map<Long, HostRule> byId = new HashMap<>();
            for (List<HostRule> list : existing.values()) {
                for (HostRule rule : list) {
                    byId.put(rule.getId(), rule);
                }
            }
            long now = System.currentTimeMillis();
            int changed = 0;
            if (replaceMode) {
                for (HostRule removal : plan.removals) {
                    changed += db.delete("rules", "id = ?",
                            new String[]{String.valueOf(removal.getId())});
                }
                for (BackupCodec.BackupProfile profile : data.profiles) {
                    long profileId = profileIds.get(profile.name);
                    for (BackupCodec.BackupRule incoming : profile.rules) {
                        HostRule current = findByKeyIn(db, profileId, incoming.name, incoming.kind);
                        if (current == null) {
                            HostRule rule = fromBackup(profileId, incoming);
                            insertRuleRow(db, rule, 0L, "IMPORT", null,
                                    incoming.createdAt, incoming.updatedAt);
                            changed++;
                        } else {
                            ContentValues values = new ContentValues();
                            values.put("profile_id", profileId);
                            values.put("name_ascii", incoming.name);
                            values.put("kind", incoming.kind.name());
                            values.put("enabled", incoming.enabled ? 1 : 0);
                            values.put("ttl_sec", incoming.ttlSec);
                            values.put("missing_policy", incoming.missingPolicy.name());
                            values.put("updated_at", now);
                            values.put("source", "IMPORT");
                            values.putNull("subscription_id");
                            db.update("rules", values, "id = ?",
                                    new String[]{String.valueOf(current.getId())});
                            db.delete("rule_addresses", "rule_id = ?",
                                    new String[]{String.valueOf(current.getId())});
                            insertAddresses(db, current.getId(), incoming.addresses);
                            changed++;
                        }
                    }
                }
            } else {
                for (ImportPlanner.Addition addition : plan.additions) {
                    long profileId = profileIds.get(addition.profileName);
                    HostRule rule = fromBackup(profileId, addition.rule);
                    insertRuleRow(db, rule, 0L, "IMPORT", null,
                            addition.rule.createdAt, addition.rule.updatedAt);
                    changed++;
                }
                for (ImportPlanner.Merge merge : plan.merges) {
                    HostRule existingRule = byId.get(merge.existing.getId());
                    if (existingRule == null) {
                        continue;
                    }
                    ContentValues values = new ContentValues();
                    values.put("updated_at", now);
                    db.update("rules", values, "id = ?",
                            new String[]{String.valueOf(existingRule.getId())});
                    db.delete("rule_addresses", "rule_id = ?",
                            new String[]{String.valueOf(existingRule.getId())});
                    insertAddresses(db, existingRule.getId(), merge.mergedAddresses);
                    changed++;
                }
                // Conflicts keep the manual/existing rule (manual priority).
            }
            long revision = changed > 0 ? incrementRevision(db) : currentRevision;
            return new ImportApplyResult(plan, revision);
        });
    }

    // ---------------------------------------------------------------------
    // Remote subscriptions
    // ---------------------------------------------------------------------

    public static final class SubscriptionApplyResult {
        public final int added;
        public final int updated;
        public final int removed;
        public final int skippedConflicts;
        public final boolean changed;
        public final long revision;

        SubscriptionApplyResult(int added, int updated, int removed, int skippedConflicts,
                                boolean changed, long revision) {
            this.added = added;
            this.updated = updated;
            this.removed = removed;
            this.skippedConflicts = skippedConflicts;
            this.changed = changed;
            this.revision = revision;
        }
    }

    public List<SubscriptionRecord> listSubscriptions() {
        List<SubscriptionRecord> result = new ArrayList<>();
        SQLiteDatabase db = database.getReadableDatabase();
        try (Cursor cursor = db.rawQuery(
                "SELECT s.id, s.profile_id, p.name, s.name, s.url, s.enabled,"
                        + " s.last_etag, s.last_modified, s.last_attempt_at,"
                        + " s.last_success_at, s.last_error, s.last_valid_payload,"
                        + " s.last_valid_hash, s.previous_payload, s.previous_hash,"
                        + " s.previous_saved_at FROM subscriptions s"
                        + " JOIN profiles p ON p.id = s.profile_id ORDER BY s.id ASC",
                null)) {
            while (cursor.moveToNext()) {
                result.add(readSubscription(cursor));
            }
        }
        return result;
    }

    public SubscriptionRecord findSubscription(long id) {
        SQLiteDatabase db = database.getReadableDatabase();
        try (Cursor cursor = db.rawQuery(
                "SELECT s.id, s.profile_id, p.name, s.name, s.url, s.enabled,"
                        + " s.last_etag, s.last_modified, s.last_attempt_at,"
                        + " s.last_success_at, s.last_error, s.last_valid_payload,"
                        + " s.last_valid_hash, s.previous_payload, s.previous_hash,"
                        + " s.previous_saved_at FROM subscriptions s"
                        + " JOIN profiles p ON p.id = s.profile_id WHERE s.id = ?",
                new String[]{String.valueOf(id)})) {
            if (cursor.moveToFirst()) {
                return readSubscription(cursor);
            }
        }
        return null;
    }

    private SubscriptionRecord readSubscription(Cursor cursor) {
        return new SubscriptionRecord(
                cursor.getLong(0), cursor.getLong(1), cursor.getString(2),
                cursor.getString(3), cursor.getString(4), cursor.getInt(5) != 0,
                cursor.isNull(6) ? null : cursor.getString(6),
                cursor.isNull(7) ? null : cursor.getString(7),
                cursor.getLong(8), cursor.getLong(9),
                cursor.isNull(10) ? null : cursor.getString(10),
                cursor.isNull(11) ? null : cursor.getString(11),
                cursor.isNull(12) ? null : cursor.getString(12),
                cursor.isNull(13) ? null : cursor.getString(13),
                cursor.isNull(14) ? null : cursor.getString(14),
                cursor.getLong(15));
    }

    public long insertSubscription(String name, String url, long profileId)
            throws RuleException {
        if (name == null || name.trim().isEmpty()) {
            throw new RuleException(ErrorCode.VALIDATION, "Subscription name is required");
        }
        if (!com.github.xfalcon.vhosts.core.SubscriptionPolicy.isValidUrl(url)) {
            throw new RuleException(ErrorCode.VALIDATION,
                    "Subscription URL must be HTTPS without credentials");
        }
        final String cleanName = name.trim();
        final String cleanUrl = url.trim();
        return inTransaction(db -> {
            ensureProfileExists(db, profileId <= 0
                    ? HostRule.DEFAULT_PROFILE_ID : profileId);
            ContentValues values = new ContentValues();
            values.put("profile_id", profileId <= 0
                    ? HostRule.DEFAULT_PROFILE_ID : profileId);
            values.put("name", cleanName);
            values.put("url", cleanUrl);
            values.put("enabled", 1);
            try {
                return db.insertOrThrow("subscriptions", null, values);
            } catch (SQLiteConstraintException e) {
                throw new RuleException(ErrorCode.DUPLICATE,
                        "Subscription URL already exists", e);
            }
        });
    }

    public void updateSubscription(long id, String name, String url) throws RuleException {
        if (name == null || name.trim().isEmpty()) {
            throw new RuleException(ErrorCode.VALIDATION, "Subscription name is required");
        }
        if (!com.github.xfalcon.vhosts.core.SubscriptionPolicy.isValidUrl(url)) {
            throw new RuleException(ErrorCode.VALIDATION,
                    "Subscription URL must be HTTPS without credentials");
        }
        inTransaction(db -> {
            ContentValues values = new ContentValues();
            values.put("name", name.trim());
            values.put("url", url.trim());
            int changed;
            try {
                changed = db.update("subscriptions", values, "id = ?",
                        new String[]{String.valueOf(id)});
            } catch (SQLiteConstraintException e) {
                throw new RuleException(ErrorCode.DUPLICATE,
                        "Subscription URL already exists", e);
            }
            if (changed == 0) {
                throw new RuleException(ErrorCode.NOT_FOUND, "Subscription not found");
            }
            return null;
        });
    }

    public BulkResult deleteSubscription(long id) throws RuleException {
        return inTransaction(db -> {
            int rulesDeleted = db.delete("rules", "subscription_id = ?",
                    new String[]{String.valueOf(id)});
            int deleted = db.delete("subscriptions", "id = ?",
                    new String[]{String.valueOf(id)});
            long revision = rulesDeleted > 0 ? incrementRevision(db) : getRevision(db);
            return new BulkResult(deleted, revision);
        });
    }

    public void setSubscriptionEnabled(long id, boolean enabled) throws RuleException {
        inTransaction(db -> {
            ContentValues values = new ContentValues();
            values.put("enabled", enabled ? 1 : 0);
            db.update("subscriptions", values, "id = ?",
                    new String[]{String.valueOf(id)});
            return null;
        });
    }

    public void markSubscriptionAttempt(long id, long now, String error) {
        SQLiteDatabase db = database.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put("last_attempt_at", now);
        if (error == null) {
            values.putNull("last_error");
        } else {
            values.put("last_error", error);
        }
        db.update("subscriptions", values, "id = ?",
                new String[]{String.valueOf(id)});
    }

    public void markSubscriptionNotModified(long id, String etag, String lastModified,
                                             long now) {
        SQLiteDatabase db = database.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put("last_attempt_at", now);
        values.put("last_success_at", now);
        values.putNull("last_error");
        if (etag != null) {
            values.put("last_etag", etag);
        }
        if (lastModified != null) {
            values.put("last_modified", lastModified);
        }
        db.update("subscriptions", values, "id = ?",
                new String[]{String.valueOf(id)});
    }

    public SubscriptionApplyResult applySubscriptionFetch(long id, String rawPayload,
                                                           String etag, String lastModified,
                                                           List<BackupCodec.BackupRule> incoming,
                                                           long now, boolean bypassDeletionGuard)
            throws RuleException {
        if (rawPayload == null || incoming == null || incoming.isEmpty()) {
            throw new RuleException(ErrorCode.VALIDATION, "Subscription contains no rules");
        }
        return inTransaction(db -> {
            SubscriptionRecord subscription = findSubscriptionInTx(db, id);
            if (subscription == null) {
                throw new RuleException(ErrorCode.NOT_FOUND, "Subscription not found");
            }
            List<HostRule> currentSubRules = queryRules(db, null,
                    "r.subscription_id = ?", new String[]{String.valueOf(id)}, null);
            if (!bypassDeletionGuard && com.github.xfalcon.vhosts.core.SubscriptionPolicy
                    .isDangerousDeletion(currentSubRules.size(), incoming.size())) {
                throw new RuleException(ErrorCode.VALIDATION,
                        "Update would delete too many rules; keeping last valid version");
            }
            Map<String, HostRule> currentByKey = new HashMap<>();
            for (HostRule rule : currentSubRules) {
                currentByKey.put(rule.getDomain() + "|" + rule.getKind().name(), rule);
            }
            Map<String, BackupCodec.BackupRule> incomingByKey = new LinkedHashMap<>();
            for (BackupCodec.BackupRule rule : incoming) {
                String normalizedName = HostRuleValidator.normalizeStoredName(
                        rule.name, rule.kind);
                if (normalizedName == null) {
                    throw new RuleException(ErrorCode.VALIDATION,
                            "Invalid rule in subscription");
                }
                String incomingKey = normalizedName + "|" + rule.kind.name();
                if (!incomingByKey.containsKey(incomingKey)) {
                    incomingByKey.put(incomingKey, rule);
                }
            }
            int added = 0;
            int updated = 0;
            int removed = 0;
            int skipped = 0;
            for (HostRule current : currentSubRules) {
                String key = current.getDomain() + "|" + current.getKind().name();
                if (!incomingByKey.containsKey(key)) {
                    db.delete("rules", "id = ?",
                            new String[]{String.valueOf(current.getId())});
                    removed++;
                }
            }
            for (Map.Entry<String, BackupCodec.BackupRule> entry : incomingByKey.entrySet()) {
                BackupCodec.BackupRule rule = entry.getValue();
                HostRule current = currentByKey.get(entry.getKey());
                if (current != null) {
                    if (sameBackupRule(current, rule, subscription.profileId)) {
                        continue;
                    }
                    ContentValues values = new ContentValues();
                    values.put("enabled", rule.enabled ? 1 : 0);
                    values.put("ttl_sec", rule.ttlSec);
                    values.put("missing_policy", rule.missingPolicy.name());
                    values.put("updated_at", now);
                    values.put("source", "SUBSCRIPTION");
                    values.put("subscription_id", id);
                    db.update("rules", values, "id = ?",
                            new String[]{String.valueOf(current.getId())});
                    db.delete("rule_addresses", "rule_id = ?",
                            new String[]{String.valueOf(current.getId())});
                    insertAddresses(db, current.getId(), rule.addresses);
                    updated++;
                } else {
                    HostRule conflict = findByKeyIn(db, subscription.profileId,
                            rule.name, rule.kind);
                    if (conflict != null) {
                        skipped++;
                        continue;
                    }
                    HostRule newRule = new HostRule(0L, subscription.profileId,
                            rule.name, rule.kind, rule.enabled, rule.ttlSec,
                            rule.missingPolicy, rule.createdAt > 0 ? rule.createdAt : now,
                            rule.updatedAt > 0 ? rule.updatedAt : now, rule.addresses,
                            "SUBSCRIPTION", id);
                    insertRuleRow(db, newRule, 0L, "SUBSCRIPTION", id,
                            newRule.getCreatedAt(), newRule.getUpdatedAt());
                    added++;
                }
            }
            ContentValues values = new ContentValues();
            values.put("last_attempt_at", now);
            values.put("last_success_at", now);
            values.putNull("last_error");
            if (etag == null) {
                values.putNull("last_etag");
            } else {
                values.put("last_etag", etag);
            }
            if (lastModified == null) {
                values.putNull("last_modified");
            } else {
                values.put("last_modified", lastModified);
            }
            boolean payloadChanged = subscription.lastValidPayload != null
                    && !subscription.lastValidPayload.equals(rawPayload);
            if (payloadChanged) {
                values.put("previous_payload", subscription.lastValidPayload);
                values.put("previous_hash", subscription.lastValidHash);
                values.put("previous_saved_at", subscription.lastSuccessAt);
            }
            values.put("last_valid_payload", rawPayload);
            values.put("last_valid_hash", sha256(rawPayload));
            db.update("subscriptions", values, "id = ?",
                    new String[]{String.valueOf(id)});
            boolean changed = added + updated + removed > 0;
            long revision = changed ? incrementRevision(db) : getRevision(db);
            return new SubscriptionApplyResult(added, updated, removed, skipped,
                    changed, revision);
        });
    }

    private SubscriptionRecord findSubscriptionInTx(SQLiteDatabase db, long id) {
        try (Cursor cursor = db.rawQuery(
                "SELECT s.id, s.profile_id, p.name, s.name, s.url, s.enabled,"
                        + " s.last_etag, s.last_modified, s.last_attempt_at,"
                        + " s.last_success_at, s.last_error, s.last_valid_payload,"
                        + " s.last_valid_hash, s.previous_payload, s.previous_hash,"
                        + " s.previous_saved_at FROM subscriptions s"
                        + " JOIN profiles p ON p.id = s.profile_id WHERE s.id = ?",
                new String[]{String.valueOf(id)})) {
            if (cursor.moveToFirst()) {
                return readSubscription(cursor);
            }
        }
        return null;
    }

    private boolean sameBackupRule(HostRule current, BackupCodec.BackupRule incoming,
                                   long profileId) {
        if (current.getProfileId() != profileId) {
            return false;
        }
        if (current.isEnabled() != incoming.enabled
                || current.getTtlSec() != incoming.ttlSec
                || current.getMissingPolicy() != incoming.missingPolicy) {
            return false;
        }
        return current.getAddresses().equals(incoming.addresses);
    }

    private static String sha256(String value) {
        try {
            java.security.MessageDigest digest =
                    java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder();
            for (byte b : hash) {
                builder.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
            }
            return builder.toString();
        } catch (Exception e) {
            return Integer.toHexString(value.hashCode());
        }
    }

    // ---------------------------------------------------------------------
    // Validation and SQL helpers
    // ---------------------------------------------------------------------

    public HostRule validateRule(HostRule input) throws RuleException {
        if (input == null) {
            throw new RuleException(ErrorCode.VALIDATION, "Rule is null");
        }
        long profileId = input.getProfileId() <= 0
                ? HostRule.DEFAULT_PROFILE_ID : input.getProfileId();
        if (input.getKind() == null) {
            throw new RuleException(ErrorCode.VALIDATION, "Kind is required");
        }
        HostRuleValidator.DomainResult domain =
                HostRuleValidator.normalizeDomain(input.getDomain(), input.getKind());
        if (domain == null || domain.kind != input.getKind()) {
            throw new RuleException(ErrorCode.VALIDATION, "Invalid domain");
        }
        if (!HostRuleValidator.isValidTtl(input.getTtlSec())) {
            throw new RuleException(ErrorCode.VALIDATION, "Invalid TTL");
        }
        if (input.getMissingPolicy() == null) {
            throw new RuleException(ErrorCode.VALIDATION, "Missing policy is required");
        }
        String source = input.getSource();
        if (!"MANUAL".equals(source) && !"IMPORT".equals(source)
                && !"SUBSCRIPTION".equals(source)) {
            throw new RuleException(ErrorCode.VALIDATION, "Invalid source");
        }
        List<RuleAddress> addresses = normalizeAddressesStrict(input.getAddresses());
        if (addresses.isEmpty()) {
            throw new RuleException(ErrorCode.VALIDATION, "At least one valid address is required");
        }
        return new HostRule(input.getId(), profileId, domain.nameAscii, input.getKind(),
                input.isEnabled(), input.getTtlSec(), input.getMissingPolicy(),
                input.getCreatedAt(), input.getUpdatedAt(), addresses,
                source, input.getSubscriptionId());
    }

    private List<RuleAddress> normalizeAddressesStrict(List<RuleAddress> input)
            throws RuleException {
        if (input == null || input.isEmpty()) {
            return Collections.emptyList();
        }
        List<RuleAddress> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        int order = 0;
        for (RuleAddress item : input) {
            if (item == null || item.getRrtype() == null) {
                throw new RuleException(ErrorCode.VALIDATION, "Invalid address entry");
            }
            String normalized = HostRuleValidator.normalizeIp(item.getAddress());
            if (normalized == null) {
                throw new RuleException(ErrorCode.VALIDATION, "Invalid IP address");
            }
            String type = HostRuleValidator.rrtypeForIp(normalized);
            if (!type.equals(item.getRrtype())) {
                throw new RuleException(ErrorCode.VALIDATION, "Address family mismatch");
            }
            if (seen.add(type + "|" + normalized)) {
                result.add(new RuleAddress(type, normalized, order++));
            }
        }
        return result;
    }

    private long insertRuleRow(SQLiteDatabase db, HostRule rule, long explicitId,
                               String source, Long subscriptionId,
                               long createdAt, long updatedAt) throws RuleException {
        ContentValues values = new ContentValues();
        if (explicitId > 0) {
            values.put("id", explicitId);
        }
        values.put("profile_id", rule.getProfileId());
        values.put("name_ascii", rule.getDomain());
        values.put("kind", rule.getKind().name());
        values.put("enabled", rule.isEnabled() ? 1 : 0);
        values.put("ttl_sec", rule.getTtlSec());
        values.put("missing_policy", rule.getMissingPolicy().name());
        values.put("created_at", createdAt);
        values.put("updated_at", updatedAt);
        values.put("source", source);
        if (subscriptionId != null) {
            values.put("subscription_id", subscriptionId);
        } else {
            values.putNull("subscription_id");
        }
        long id;
        try {
            id = db.insertOrThrow("rules", null, values);
        } catch (SQLiteConstraintException e) {
            throw new RuleException(ErrorCode.DUPLICATE, "Rule already exists", e);
        }
        if (id <= 0) {
            throw new RuleException(ErrorCode.DATABASE, "Failed to insert rule");
        }
        insertAddresses(db, id, rule.getAddresses());
        return id;
    }

    private void insertAddresses(SQLiteDatabase db, long ruleId, List<RuleAddress> addresses) {
        int order = 0;
        for (RuleAddress address : addresses) {
            ContentValues values = new ContentValues();
            values.put("rule_id", ruleId);
            values.put("rrtype", address.getRrtype());
            values.put("address", address.getAddress());
            values.put("sort_order", order++);
            db.insertOrThrow("rule_addresses", null, values);
        }
    }

    private void checkDuplicate(SQLiteDatabase db, long profileId, String name,
                                RuleKind kind, long excludeId) throws RuleException {
        HostRule existing = findRuleByKey(db, profileId, name, kind, excludeId);
        if (existing != null) {
            throw new RuleException(ErrorCode.DUPLICATE, "Rule already exists");
        }
    }

    private HostRule findRuleByKey(SQLiteDatabase db, long profileId, String name,
                                   RuleKind kind, long excludeId) {
        try (Cursor cursor = db.rawQuery(
                "SELECT id FROM rules WHERE profile_id = ? AND name_ascii = ?"
                        + " AND kind = ? AND id != ?",
                new String[]{String.valueOf(profileId), name, kind.name(),
                        String.valueOf(excludeId)})) {
            if (cursor.moveToFirst()) {
                return findRuleById(db, cursor.getLong(0));
            }
        }
        return null;
    }

    private HostRule findByKeyIn(SQLiteDatabase db, long profileId, String name,
                                 RuleKind kind) {
        return findRuleByKey(db, profileId, name, kind, -1L);
    }

    private HostRule findRuleById(SQLiteDatabase db, long id) {
        if (id <= 0) {
            return null;
        }
        List<HostRule> rules = queryRules(db, null, "r.id = ?",
                new String[]{String.valueOf(id)}, null);
        return rules.isEmpty() ? null : rules.get(0);
    }

    private void ensureProfileExists(SQLiteDatabase db, long profileId) {
        if (profileId == HostRule.DEFAULT_PROFILE_ID) {
            try (Cursor cursor = db.rawQuery(
                    "SELECT 1 FROM profiles WHERE id = ?",
                    new String[]{String.valueOf(profileId)})) {
                if (cursor.moveToFirst()) {
                    return;
                }
            }
            ensureProfileByName(db, "Default");
            return;
        }
        try (Cursor cursor = db.rawQuery("SELECT 1 FROM profiles WHERE id = ?",
                new String[]{String.valueOf(profileId)})) {
            if (!cursor.moveToFirst()) {
                ContentValues values = new ContentValues();
                values.put("id", profileId);
                values.put("name", "Profile " + profileId);
                db.insertOrThrow("profiles", null, values);
            }
        }
    }

    private long ensureProfileByName(SQLiteDatabase db, String name) {
        try (Cursor cursor = db.rawQuery("SELECT id FROM profiles WHERE name = ?",
                new String[]{name})) {
            if (cursor.moveToFirst()) {
                return cursor.getLong(0);
            }
        }
        ContentValues values = new ContentValues();
        values.put("name", name);
        return db.insertOrThrow("profiles", null, values);
    }

    private List<Profile> listProfiles(SQLiteDatabase db) {
        List<Profile> result = new ArrayList<>();
        try (Cursor cursor = db.rawQuery(
                "SELECT id, name FROM profiles ORDER BY id ASC", null)) {
            while (cursor.moveToNext()) {
                result.add(new Profile(cursor.getLong(0), cursor.getString(1)));
            }
        }
        return result;
    }

    private Map<String, List<HostRule>> loadAllRulesByProfileName(SQLiteDatabase db) {
        Map<String, List<HostRule>> result = new LinkedHashMap<>();
        for (Profile profile : listProfiles(db)) {
            result.put(profile.name, queryRules(db, profile.id, null, null, null));
        }
        return result;
    }

    private boolean existsSubscription(SQLiteDatabase db, long subscriptionId) {
        try (Cursor cursor = db.rawQuery("SELECT 1 FROM subscriptions WHERE id = ?",
                new String[]{String.valueOf(subscriptionId)})) {
            return cursor.moveToFirst();
        }
    }

    private HostRule fromBackup(long profileId, BackupCodec.BackupRule backup) {
        return new HostRule(0L, profileId, backup.name, backup.kind, backup.enabled,
                backup.ttlSec, backup.missingPolicy, backup.createdAt, backup.updatedAt,
                backup.addresses, "IMPORT", null);
    }

    private long getRevision(SQLiteDatabase db) {
        try (Cursor cursor = db.rawQuery(
                "SELECT revision FROM config_state WHERE singleton = 1", null)) {
            return cursor.moveToFirst() ? cursor.getLong(0) : 0L;
        }
    }

    private long incrementRevision(SQLiteDatabase db) {
        db.execSQL("UPDATE config_state SET revision = revision + 1 WHERE singleton = 1");
        return getRevision(db);
    }

    private int countQuery(SQLiteDatabase db, String sql, String[] args) {
        try (Cursor cursor = db.rawQuery(sql, args)) {
            return cursor.moveToFirst() ? cursor.getInt(0) : 0;
        }
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private List<HostRule> queryRules(SQLiteDatabase db, Long profileId, String where,
                                      String[] args, String order) {
        StringBuilder sql = new StringBuilder("SELECT r.* FROM rules r");
        List<String> clauses = new ArrayList<>();
        List<String> allArgs = new ArrayList<>();
        if (profileId != null) {
            clauses.add("r.profile_id = ?");
            allArgs.add(String.valueOf(profileId));
        }
        if (where != null && !where.isEmpty()) {
            clauses.add(where);
            if (args != null) {
                Collections.addAll(allArgs, args);
            }
        }
        if (!clauses.isEmpty()) {
            sql.append(" WHERE ").append(String.join(" AND ", clauses));
        }
        sql.append(" ORDER BY ").append(order == null ? "r.id DESC" : order);
        return queryRulesSql(db, sql.toString(), allArgs.toArray(new String[0]));
    }

    private List<HostRule> queryRulesSql(SQLiteDatabase db, String sql, String[] args) {
        List<HostRule> rules = new ArrayList<>();
        List<Long> ids = new ArrayList<>();
        try (Cursor cursor = db.rawQuery(sql, args)) {
            while (cursor.moveToNext()) {
                HostRule rule = readRule(cursor, Collections.<RuleAddress>emptyList());
                rules.add(rule);
                ids.add(rule.getId());
            }
        }
        if (rules.isEmpty()) {
            return rules;
        }
        Map<Long, List<RuleAddress>> addresses = queryAddresses(db, ids);
        List<HostRule> result = new ArrayList<>(rules.size());
        for (HostRule rule : rules) {
            List<RuleAddress> list = addresses.get(rule.getId());
            result.add(rule.withAddresses(list == null
                    ? Collections.<RuleAddress>emptyList() : list));
        }
        return result;
    }

    private Map<Long, List<RuleAddress>> queryAddresses(SQLiteDatabase db, List<Long> ruleIds) {
        Map<Long, List<RuleAddress>> result = new HashMap<>();
        if (ruleIds.isEmpty()) {
            return result;
        }
        StringBuilder in = new StringBuilder();
        for (int i = 0; i < ruleIds.size(); i++) {
            if (i > 0) {
                in.append(',');
            }
            in.append('?');
        }
        String[] args = new String[ruleIds.size()];
        for (int i = 0; i < ruleIds.size(); i++) {
            args[i] = String.valueOf(ruleIds.get(i));
        }
        try (Cursor cursor = db.rawQuery(
                "SELECT rule_id, rrtype, address, sort_order FROM rule_addresses"
                        + " WHERE rule_id IN (" + in + ") ORDER BY rule_id, sort_order, rrtype, address",
                args)) {
            while (cursor.moveToNext()) {
                long ruleId = cursor.getLong(0);
                List<RuleAddress> list = result.get(ruleId);
                if (list == null) {
                    list = new ArrayList<>();
                    result.put(ruleId, list);
                }
                list.add(new RuleAddress(cursor.getString(1), cursor.getString(2),
                        cursor.getInt(3)));
            }
        }
        return result;
    }

    private HostRule readRule(Cursor cursor, List<RuleAddress> addresses) {
        long id = cursor.getLong(cursor.getColumnIndexOrThrow("id"));
        long profileId = cursor.getLong(cursor.getColumnIndexOrThrow("profile_id"));
        String name = cursor.getString(cursor.getColumnIndexOrThrow("name_ascii"));
        RuleKind kind = RuleKind.fromDb(cursor.getString(cursor.getColumnIndexOrThrow("kind")));
        boolean enabled = cursor.getInt(cursor.getColumnIndexOrThrow("enabled")) != 0;
        int ttl = cursor.getInt(cursor.getColumnIndexOrThrow("ttl_sec"));
        MissingPolicy policy = MissingPolicy.fromDb(
                cursor.getString(cursor.getColumnIndexOrThrow("missing_policy")));
        long createdAt = cursor.getLong(cursor.getColumnIndexOrThrow("created_at"));
        long updatedAt = cursor.getLong(cursor.getColumnIndexOrThrow("updated_at"));
        String source = cursor.getString(cursor.getColumnIndexOrThrow("source"));
        int subscriptionIndex = cursor.getColumnIndex("subscription_id");
        Long subscriptionId = null;
        if (subscriptionIndex >= 0 && !cursor.isNull(subscriptionIndex)) {
            subscriptionId = cursor.getLong(subscriptionIndex);
        }
        return new HostRule(id, profileId, name, kind == null ? RuleKind.EXACT : kind,
                enabled, ttl, policy == null ? MissingPolicy.FORWARD : policy,
                createdAt, updatedAt, addresses, source, subscriptionId);
    }

    private <T> T inTransaction(TransactionWork<T> work) throws RuleException {
        SQLiteDatabase db = database.getWritableDatabase();
        db.beginTransaction();
        try {
            T result = work.run(db);
            db.setTransactionSuccessful();
            return result;
        } catch (RuleException e) {
            throw e;
        } catch (Exception e) {
            throw new RuleException(ErrorCode.DATABASE, "Database operation failed", e);
        } finally {
            db.endTransaction();
        }
    }
}
