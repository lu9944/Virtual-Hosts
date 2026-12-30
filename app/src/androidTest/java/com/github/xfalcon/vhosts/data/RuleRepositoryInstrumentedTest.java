package com.github.xfalcon.vhosts.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.database.Cursor;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.github.xfalcon.vhosts.core.BackupCodec;
import com.github.xfalcon.vhosts.core.RuleSnapshot;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;

@RunWith(AndroidJUnit4.class)
public class RuleRepositoryInstrumentedTest {
    private Context context;
    private String dbName;
    private HostsDatabase helper;
    private RuleRepository repository;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        dbName = "repo-" + UUID.randomUUID() + ".db";
        context.deleteDatabase(dbName);
        helper = HostsDatabase.createForTests(context, dbName);
        repository = RuleRepository.forDatabase(helper);
    }

    @After
    public void tearDown() {
        if (helper != null) {
            helper.close();
        }
        context.deleteDatabase(dbName);
    }

    private HostRule rule(String name, RuleKind kind, RuleAddress... addresses) {
        return new HostRule(0L, 1L, name, kind, true, 60, MissingPolicy.FORWARD,
                0L, 0L, Arrays.asList(addresses));
    }

    @Test
    public void storesDualStackMultipleAddressesAndKeepsEquivalentIpv6Unique() throws Exception {
        RuleRepository.WriteResult inserted = repository.insertRule(rule("nas.example.test",
                RuleKind.EXACT,
                new RuleAddress("A", "192.0.2.10"),
                new RuleAddress("A", "192.0.2.11"),
                new RuleAddress("AAAA", "2001:0db8::10"),
                new RuleAddress("AAAA", "2001:db8::0010")));
        RuleSnapshot snapshot = repository.loadSnapshot();
        HostRule stored = snapshot.getAllRules().get(0);
        assertEquals(inserted.id, stored.getId());
        assertEquals(2, stored.getAddressesOfType("A").size());
        assertEquals(1, stored.getAddressesOfType("AAAA").size());
        assertEquals("2001:db8::10", stored.getAddressesOfType("AAAA").get(0));
        assertEquals(inserted.revision, snapshot.getRevision());
        // Duplicate key is rejected by the database-backed repository.
        try {
            repository.insertRule(rule("NAS.EXAMPLE.TEST", RuleKind.EXACT,
                    new RuleAddress("A", "192.0.2.12")));
            fail("duplicate rule accepted");
        } catch (RuleRepository.RuleException e) {
            assertEquals(RuleRepository.ErrorCode.DUPLICATE, e.code);
        }
        // Same name with another kind is allowed.
        repository.insertRule(rule("nas.example.test", RuleKind.SUFFIX,
                new RuleAddress("A", "192.0.2.13")));
        assertEquals(2, repository.loadSnapshot().getAllRules().size());
    }

    @Test
    public void emptyAddressListIsRejected() {
        try {
            repository.insertRule(rule("empty.test", RuleKind.EXACT));
            fail("empty addresses accepted");
        } catch (RuleRepository.RuleException e) {
            assertEquals(RuleRepository.ErrorCode.VALIDATION, e.code);
        }
    }

    @Test
    public void deletingRuleCascadesAddressesAndSingleRevisionPerBulkOperation() throws Exception {
        RuleRepository.WriteResult a = repository.insertRule(rule("a.test", RuleKind.EXACT,
                new RuleAddress("A", "192.0.2.1")));
        RuleRepository.WriteResult b = repository.insertRule(rule("b.test", RuleKind.EXACT,
                new RuleAddress("A", "192.0.2.2")));
        long before = repository.getRevision();
        RuleRepository.BulkResult bulk = repository.bulkSetEnabled(
                Arrays.asList(a.id, b.id), false);
        assertEquals(2, bulk.changed);
        assertEquals(before + 1, bulk.revision);
        RuleRepository.BulkResult deleted = repository.deleteRules(Arrays.asList(a.id, b.id));
        assertEquals(2, deleted.changed);
        assertEquals(bulk.revision + 1, deleted.revision);
        try (Cursor cursor = helper.getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM rule_addresses", null)) {
            assertTrue(cursor.moveToFirst());
            assertEquals(0, cursor.getInt(0));
        }
    }

    @Test
    public void undoRestoresExactMetadataOrReportsConflicts() throws Exception {
        HostRule draft = new HostRule(0L, 1L, "undo.test", RuleKind.EXACT, true, 300,
                MissingPolicy.LOCAL_ONLY, 0L, 0L,
                Collections.singletonList(new RuleAddress("A", "192.0.2.1")));
        RuleRepository.WriteResult inserted = repository.insertRule(draft);
        HostRule original = repository.findRule(inserted.id);
        repository.deleteRule(inserted.id);
        // Recreate same key with a different address; undo must detect conflict.
        HostRule replacement = new HostRule(0L, 1L, "undo.test", RuleKind.EXACT, false,
                60, MissingPolicy.FORWARD, 0L, 0L,
                Collections.singletonList(new RuleAddress("A", "192.0.2.9")));
        repository.insertRule(replacement);
        RuleRepository.RestoreResult conflict = repository.restoreRules(
                Collections.singletonList(original),
                RuleRepository.RestorePolicy.CANCEL_IF_CONFLICT);
        assertEquals(1, conflict.conflicts.size());
        assertEquals(0, conflict.restored);
        RuleRepository.RestoreResult merged = repository.restoreRules(
                Collections.singletonList(original),
                RuleRepository.RestorePolicy.MERGE_ADDRESSES);
        assertEquals(1, merged.merged);
        HostRule mergedRule = repository.findByKey(1L, "undo.test", RuleKind.EXACT);
        assertNotNull(mergedRule);
        assertEquals(2, mergedRule.getAddresses().size());
        // Original manual disabled metadata was preserved by manual priority.
        assertEquals(false, mergedRule.isEnabled());
    }

    @Test
    public void backupExportAndImportRoundTripAndRevisionConflict() throws Exception {
        repository.insertRule(rule("dual.test", RuleKind.EXACT,
                new RuleAddress("A", "192.0.2.1"),
                new RuleAddress("AAAA", "2001:db8::1")));
        repository.insertRule(rule("wild.test", RuleKind.SUFFIX,
                new RuleAddress("A", "192.0.2.2")));
        RuleRepository.BackupExport exported = repository.exportBackup();
        BackupCodec.BackupData data = BackupCodec.decode(exported.json);
        assertEquals(2, data.totalRuleCount());
        String secondName = "repo2-" + UUID.randomUUID() + ".db";
        HostsDatabase second = HostsDatabase.createForTests(context, secondName);
        try {
            RuleRepository secondRepository = RuleRepository.forDatabase(second);
            RuleRepository.ImportPreview preview = secondRepository.previewImport(data, false);
            assertEquals(2, preview.plan.additions.size());
            long staleRevision = preview.baseRevision;
            secondRepository.applyImport(data, false, staleRevision);
            RuleSnapshot snapshot = secondRepository.loadSnapshot();
            assertEquals(2, snapshot.getAllRules().size());
            // Re-import is idempotent (no duplicate).
            RuleRepository.ImportPreview again = secondRepository.previewImport(data, false);
            assertEquals(0, again.plan.additions.size());
            assertEquals(0, again.plan.merges.size());
            try {
                secondRepository.applyImport(data, false, staleRevision);
                fail("stale preview revision accepted");
            } catch (RuleRepository.RuleException e) {
                assertEquals(RuleRepository.ErrorCode.REVISION_CONFLICT, e.code);
            }
        } finally {
            second.close();
            context.deleteDatabase(secondName);
        }
    }
}
