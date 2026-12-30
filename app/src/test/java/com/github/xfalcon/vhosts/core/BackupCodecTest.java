package com.github.xfalcon.vhosts.core;

import com.github.xfalcon.vhosts.data.HostRule;
import com.github.xfalcon.vhosts.data.MissingPolicy;
import com.github.xfalcon.vhosts.data.RuleAddress;
import com.github.xfalcon.vhosts.data.RuleKind;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class BackupCodecTest {
    @Test
    public void roundTripPreservesEverySemanticField() throws Exception {
        BackupCodec.BackupRule rule = new BackupCodec.BackupRule("nas.example.test",
                RuleKind.EXACT, false,
                Arrays.asList(new RuleAddress("A", "192.0.2.10"),
                        new RuleAddress("A", "192.0.2.11"),
                        new RuleAddress("AAAA", "2001:db8::10")),
                300, MissingPolicy.LOCAL_ONLY, 1700000000000L, 1700000000123L);
        BackupCodec.BackupRule wildcard = new BackupCodec.BackupRule("example.test",
                RuleKind.SUFFIX, true,
                Collections.singletonList(new RuleAddress("A", "192.0.2.20")),
                60, MissingPolicy.FORWARD, 1L, 2L);
        String json = BackupCodec.encode(Collections.singletonList(
                new BackupCodec.BackupProfile("Default", Arrays.asList(rule, wildcard))));
        BackupCodec.BackupData decoded = BackupCodec.decode(json);
        assertEquals(BackupCodec.FORMAT_VERSION, decoded.formatVersion);
        assertTrue(decoded.invalidRules.isEmpty());
        assertEquals(1, decoded.profiles.size());
        assertEquals(2, decoded.profiles.get(0).rules.size());
        BackupCodec.BackupRule decodedRule = decoded.profiles.get(0).rules.get(0);
        assertEquals("nas.example.test", decodedRule.name);
        assertEquals(RuleKind.EXACT, decodedRule.kind);
        assertFalse(decodedRule.enabled);
        assertEquals(3, decodedRule.addresses.size());
        assertEquals("2001:db8::10", decodedRule.addresses.get(2).getAddress());
        assertEquals(300, decodedRule.ttlSec);
        assertEquals(MissingPolicy.LOCAL_ONLY, decodedRule.missingPolicy);
        assertEquals(1700000000000L, decodedRule.createdAt);
        assertEquals(1700000000123L, decodedRule.updatedAt);
        assertEquals(RuleKind.SUFFIX, decoded.profiles.get(0).rules.get(1).kind);
    }

    @Test
    public void rejectsUnknownHigherVersionAndBadJson() {
        try {
            BackupCodec.decode("{\"formatVersion\":2,\"profiles\":[]}");
            fail("version 2 accepted");
        } catch (BackupCodec.BackupFormatException expected) {
            assertTrue(expected.getMessage().contains("Unsupported"));
        }
        try {
            BackupCodec.decode("not json");
            fail("malformed JSON accepted");
        } catch (BackupCodec.BackupFormatException expected) {
            // Expected.
        }
        try {
            BackupCodec.decode("{}");
            fail("missing formatVersion accepted");
        } catch (BackupCodec.BackupFormatException expected) {
            // Expected.
        }
    }

    @Test
    public void invalidRulesAreReportedAndValidRulesStillDecode() throws Exception {
        String json = "{\"formatVersion\":1,\"profiles\":[{\"name\":\"Default\",\"rules\":["
                + "{\"name\":\"ok.test\",\"kind\":\"EXACT\",\"enabled\":true,"
                + "\"addresses\":[{\"rrtype\":\"A\",\"address\":\"192.0.2.1\"}],"
                + "\"ttlSec\":60,\"missingPolicy\":\"FORWARD\",\"createdAt\":1,\"updatedAt\":2},"
                + "{\"name\":\"bad.test\",\"kind\":\"EXACT\",\"enabled\":true,"
                + "\"addresses\":[{\"rrtype\":\"A\",\"address\":\"999.1.1.1\"}],"
                + "\"ttlSec\":60,\"missingPolicy\":\"FORWARD\",\"createdAt\":1,\"updatedAt\":2},"
                + "{\"name\":\"badttl.test\",\"kind\":\"EXACT\",\"enabled\":true,"
                + "\"addresses\":[{\"rrtype\":\"A\",\"address\":\"192.0.2.2\"}],"
                + "\"ttlSec\":90000,\"missingPolicy\":\"FORWARD\",\"createdAt\":1,\"updatedAt\":2}"
                + "]}]}";
        BackupCodec.BackupData data = BackupCodec.decode(json);
        assertEquals(1, data.totalRuleCount());
        assertEquals(2, data.invalidRules.size());
        assertEquals("Default[1]", data.invalidRules.get(0).location);
    }

    @Test
    public void bomIsAccepted() throws Exception {
        String json = BackupCodec.encode(Collections.singletonList(
                new BackupCodec.BackupProfile("Default", Collections.<BackupCodec.BackupRule>emptyList())));
        BackupCodec.BackupData data = BackupCodec.decode("\uFEFF" + json);
        assertEquals(0, data.totalRuleCount());
    }

    @Test
    public void encodeSnapshotIncludesDisabledRules() throws Exception {
        HostRule rule = new HostRule(1L, 1L, "off.test", RuleKind.EXACT, false,
                60, MissingPolicy.FORWARD, 1, 2,
                Collections.singletonList(new RuleAddress("A", "192.0.2.9")));
        RuleSnapshot snapshot = RuleSnapshot.fromRules(1L, 5L, Collections.singletonList(rule));
        String json = BackupCodec.encodeSnapshot(snapshot, "Default");
        BackupCodec.BackupData data = BackupCodec.decode(json);
        assertEquals(1, data.totalRuleCount());
        assertFalse(data.profiles.get(0).rules.get(0).enabled);
    }
}
