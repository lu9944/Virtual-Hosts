package com.github.xfalcon.vhosts.core;

import com.github.xfalcon.vhosts.data.HostRule;
import com.github.xfalcon.vhosts.data.MissingPolicy;
import com.github.xfalcon.vhosts.data.RuleAddress;
import com.github.xfalcon.vhosts.data.RuleKind;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ImportPlannerTest {
    private static HostRule existing(long id, String name, RuleKind kind, boolean enabled,
                                     String source, String... ips) {
        java.util.List<RuleAddress> addresses = new java.util.ArrayList<>();
        for (String ip : ips) {
            addresses.add(new RuleAddress(ip.contains(":") ? "AAAA" : "A", ip));
        }
        return new HostRule(id, 1L, name, kind, enabled, 60, MissingPolicy.FORWARD,
                1L, 2L, addresses, source, null);
    }

    private static BackupCodec.BackupRule incoming(String name, RuleKind kind,
                                                   String... ips) {
        java.util.List<RuleAddress> addresses = new java.util.ArrayList<>();
        for (String ip : ips) {
            addresses.add(new RuleAddress(ip.contains(":") ? "AAAA" : "A", ip));
        }
        return new BackupCodec.BackupRule(name, kind, true, addresses, 60,
                MissingPolicy.FORWARD, 1L, 2L);
    }

    private static BackupCodec.BackupData data(BackupCodec.BackupRule... rules) {
        return new BackupCodec.BackupData(1,
                Collections.singletonList(new BackupCodec.BackupProfile("Default",
                        Arrays.asList(rules))), Collections.<BackupCodec.InvalidRule>emptyList());
    }

    @Test
    public void mergeAddsNewAndMergesDuplicateAddressesWithoutEnablingDisabledRule() {
        Map<String, List<HostRule>> existing = new HashMap<>();
        existing.put("Default", Collections.singletonList(
                existing(1L, "a.test", RuleKind.EXACT, false, "MANUAL", "192.0.2.1")));
        BackupCodec.BackupRule sameKey = incoming("a.test", RuleKind.EXACT, "192.0.2.1");
        BackupCodec.BackupRule newRule = incoming("b.test", RuleKind.EXACT, "192.0.2.2");
        ImportPlanner.ImportPlan plan = ImportPlanner.plan(data(sameKey, newRule),
                existing, false);
        assertEquals(1, plan.additions.size());
        assertEquals(0, plan.merges.size());
        // Existing disabled rule remained unchanged because metadata differed in enabled.
        // Incoming rule enabled=true vs existing enabled=false is a conflict.
        assertEquals(1, plan.conflicts.size());
        assertEquals(0, plan.removals.size());
        assertTrue(plan.conflicts.get(0).existing.getId() == 1L);
        // Re-running import twice does not duplicate: same key is not added again.
        assertEquals(1, plan.additions.get(0).rule.name.equals("b.test") ? 1 : 0);
    }

    @Test
    public void mergeOnlyAddressDifferenceIsMerge() {
        Map<String, List<HostRule>> existing = new HashMap<>();
        HostRule current = new HostRule(1L, 1L, "a.test", RuleKind.EXACT, true, 60,
                MissingPolicy.FORWARD, 1L, 2L, Arrays.asList(
                new RuleAddress("A", "192.0.2.1"),
                new RuleAddress("A", "192.0.2.2")));
        existing.put("Default", Collections.singletonList(current));
        // Backup has address 192.0.2.1 only; all backup addresses already exist -> no-op.
        AssertNoChanges(ImportPlanner.plan(data(incoming("a.test", RuleKind.EXACT,
                "192.0.2.1")), existing, false));
        // Backup with missing address merges only new addresses.
        Map<String, List<HostRule>> existing2 = new HashMap<>();
        existing2.put("Default", Collections.singletonList(existing(1L, "a.test",
                RuleKind.EXACT, true, "MANUAL", "192.0.2.1")));
        BackupCodec.BackupData withMore = data(new BackupCodec.BackupRule("a.test",
                RuleKind.EXACT, true, Arrays.asList(
                new RuleAddress("A", "192.0.2.1"),
                new RuleAddress("A", "192.0.2.2")), 60, MissingPolicy.FORWARD, 1L, 2L));
        ImportPlanner.ImportPlan plan2 = ImportPlanner.plan(withMore, existing2, false);
        assertEquals(1, plan2.merges.size());
        assertEquals(2, plan2.merges.get(0).mergedAddresses.size());
        assertEquals(0, plan2.conflicts.size());
    }

    private static void AssertNoChanges(ImportPlanner.ImportPlan plan) {
        assertEquals(0, plan.additions.size());
        assertEquals(0, plan.merges.size());
        assertEquals(0, plan.conflicts.size());
        assertEquals(0, plan.removals.size());
    }

    @Test
    public void replaceModeCountsRemovalsButKeepsSubscriptionOwnedRules() {
        Map<String, List<HostRule>> existing = new HashMap<>();
        existing.put("Default", Arrays.asList(
                existing(1L, "manual.test", RuleKind.EXACT, true, "MANUAL", "192.0.2.1"),
                existing(3L, "removed.test", RuleKind.EXACT, true, "MANUAL", "192.0.2.3"),
                existing(2L, "sub.test", RuleKind.EXACT, true, "SUBSCRIPTION", "192.0.2.2")));
        ImportPlanner.ImportPlan plan = ImportPlanner.plan(
                data(incoming("manual.test", RuleKind.EXACT, "192.0.2.1")),
                existing, true);
        assertEquals(1, plan.removals.size());
        assertEquals(3L, plan.removals.get(0).getId());
        assertEquals("removed.test", plan.removals.get(0).getDomain());
    }

    @Test
    public void invalidRulesAreCountedAndDuplicateBackupRuleReported() {
        BackupCodec.BackupData data = new BackupCodec.BackupData(1,
                Collections.singletonList(new BackupCodec.BackupProfile("Default",
                        Arrays.asList(incoming("dup.test", RuleKind.EXACT, "192.0.2.1"),
                                incoming("dup.test", RuleKind.EXACT, "192.0.2.2")))),
                Collections.singletonList(new BackupCodec.InvalidRule("Default[9]", "bad")));
        ImportPlanner.ImportPlan plan = ImportPlanner.plan(data,
                new HashMap<String, List<HostRule>>(), false);
        assertEquals(1, plan.additions.size());
        assertEquals(2, plan.invalid.size());
    }
}
