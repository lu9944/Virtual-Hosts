package com.github.xfalcon.vhosts.data;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class MigrationPlannerTest {
    @Test
    public void emptyAndSingleRows() throws Exception {
        assertTrue(MigrationPlanner.plan(new ArrayList<>()).isEmpty());
        List<HostRule> rules = MigrationPlanner.plan(Arrays.asList(
                new MigrationPlanner.LegacyRow(7L, "Example.Test", "2001:0db8::10",
                        true, 100L, 200L)));
        assertEquals(1, rules.size());
        HostRule rule = rules.get(0);
        assertEquals(7L, rule.getId());
        assertEquals("example.test", rule.getDomain());
        assertEquals(RuleKind.EXACT, rule.getKind());
        assertEquals(60, rule.getTtlSec());
        assertEquals(MissingPolicy.FORWARD, rule.getMissingPolicy());
        assertEquals(100L, rule.getCreatedAt());
        assertEquals(200L, rule.getUpdatedAt());
        assertEquals("AAAA", rule.getAddresses().get(0).getRrtype());
        assertEquals("2001:db8::10", rule.getAddresses().get(0).getAddress());
    }

    @Test
    public void legacyWildcardMigratesToSuffixIncludingApex() throws Exception {
        List<HostRule> rules = MigrationPlanner.plan(Arrays.asList(
                new MigrationPlanner.LegacyRow(1L, "*.example.test", "192.0.2.1",
                        true, 1L, 1L),
                new MigrationPlanner.LegacyRow(2L, ".other.test", "192.0.2.2",
                        false, 2L, 2L)));
        assertEquals(2, rules.size());
        assertEquals(RuleKind.SUFFIX, rules.get(0).getKind());
        assertEquals(RuleKind.SUFFIX, rules.get(1).getKind());
        assertEquals("example.test", rules.get(0).getDomain());
        assertEquals(false, rules.get(1).isEnabled());
    }

    @Test
    public void invalidRowsThrowWithRecordId() {
        try {
            MigrationPlanner.plan(Arrays.asList(
                    new MigrationPlanner.LegacyRow(42L, "bad..domain", "192.0.2.1",
                            true, 1, 1)));
            fail("invalid domain accepted");
        } catch (MigrationPlanner.MigrationException e) {
            assertEquals(42L, e.recordId);
            assertTrue(e.getMessage().contains("record id 42"));
        }
        try {
            MigrationPlanner.plan(Arrays.asList(
                    new MigrationPlanner.LegacyRow(43L, "ok.test", "not-an-ip",
                            true, 1, 1)));
            fail("invalid IP accepted");
        } catch (MigrationPlanner.MigrationException e) {
            assertEquals(43L, e.recordId);
        }
    }

    @Test
    public void normalizationConflictFailsInsteadOfSilentlyDropping() {
        try {
            MigrationPlanner.plan(Arrays.asList(
                    new MigrationPlanner.LegacyRow(1L, "Example.Test", "192.0.2.1",
                            true, 1, 1),
                    new MigrationPlanner.LegacyRow(2L, "example.test.", "192.0.2.2",
                            true, 1, 1)));
            fail("conflict accepted");
        } catch (MigrationPlanner.MigrationException e) {
            assertEquals(2L, e.recordId);
            assertTrue(e.getMessage().contains("record id 1"));
        }
    }

    @Test
    public void tenThousandRowsScale() throws Exception {
        List<MigrationPlanner.LegacyRow> rows = new ArrayList<>();
        for (int i = 1; i <= 10000; i++) {
            rows.add(new MigrationPlanner.LegacyRow(i, "host" + i + ".test",
                    "192.0." + ((i / 256) % 256) + "." + (i % 256),
                    i % 2 == 0, i, i + 1));
        }
        List<HostRule> rules = MigrationPlanner.plan(rows);
        assertEquals(10000, rules.size());
        int enabled = 0;
        for (HostRule rule : rules) {
            if (rule.isEnabled()) {
                enabled++;
            }
        }
        assertEquals(5000, enabled);
    }
}
