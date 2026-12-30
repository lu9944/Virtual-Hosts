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

public class HostsTextCodecTest {
    @Test
    public void parsesBomCrlfTabsCommentsMultiHostAndIpv6() {
        String text = "\uFEFF# comment\r\n"
                + "127.0.0.1\tlocalhost local.test # trailing\r\n"
                + "\r\n"
                + "2001:0db8::1 ipv6.test\r\n"
                + "192.0.2.1 bad..host good.test\r\n";
        HostsTextCodec.ParseResult result = HostsTextCodec.parse(text);
        assertEquals(4, result.entries.size());
        assertEquals(2, result.entries.get(0).lineNumber);
        assertEquals("127.0.0.1", result.entries.get(0).address);
        assertEquals("localhost", result.entries.get(0).hostname);
        assertEquals("local.test", result.entries.get(1).hostname);
        assertEquals("2001:db8::1", result.entries.get(2).address);
        assertEquals("AAAA", result.entries.get(2).rrtype);
        assertEquals("good.test", result.entries.get(3).hostname);
        assertEquals(1, result.errors.size());
        assertEquals(5, result.errors.get(0).lineNumber);
    }

    @Test
    public void reportsExactLineForInvalidIpAndMissingHostname() {
        HostsTextCodec.ParseResult result = HostsTextCodec.parse(
                "192.0.2.1 ok.test\n"
                        + "not-an-ip host.test\n"
                        + "192.0.2.2\n"
                        + "192.0.2.3 -bad.test\n");
        assertEquals(1, result.entries.size());
        assertEquals("ok.test", result.entries.get(0).hostname);
        assertEquals(3, result.errors.size());
        assertEquals(2, result.errors.get(0).lineNumber);
        assertEquals(3, result.errors.get(1).lineNumber);
        assertEquals(4, result.errors.get(2).lineNumber);
        assertTrue(result.hasErrors());
    }

    @Test
    public void exportOnlyExpressibleExactEnabledRulesWithWarnings() {
        HostRule exact = new HostRule(1L, 1L, "exact.test", RuleKind.EXACT, true,
                60, MissingPolicy.FORWARD, 1, 1, Arrays.asList(
                new RuleAddress("A", "192.0.2.1"),
                new RuleAddress("AAAA", "2001:db8::1")));
        HostRule disabled = new HostRule(2L, 1L, "off.test", RuleKind.EXACT, false,
                60, MissingPolicy.FORWARD, 1, 1,
                Collections.singletonList(new RuleAddress("A", "192.0.2.2")));
        HostRule wildcard = new HostRule(3L, 1L, "wild.test", RuleKind.SUFFIX, true,
                300, MissingPolicy.LOCAL_ONLY, 1, 1,
                Collections.singletonList(new RuleAddress("A", "192.0.2.3")));
        HostsTextCodec.ExportResult result = HostsTextCodec.exportStandard(
                Arrays.asList(exact, disabled, wildcard));
        assertEquals(2, result.exportedEntries);
        assertEquals(2, result.lostRules);
        assertTrue(result.text.contains("192.0.2.1\texact.test"));
        assertTrue(result.text.contains("2001:db8::1\texact.test"));
        assertFalse(result.text.contains("off.test"));
        assertFalse(result.text.contains("wild.test"));
        assertTrue(result.warnings.size() >= 3);
    }

    @Test
    public void convertsToBackupRulesGroupingAndDeduplicating() {
        HostsTextCodec.ParseResult parsed = HostsTextCodec.parse(
                "192.0.2.1 a.test\n192.0.2.1 a.test\n2001:db8::1 a.test\n");
        assertEquals(3, parsed.entries.size());
        java.util.List<BackupCodec.BackupRule> rules =
                HostsTextCodec.toBackupRules(parsed, 42L);
        assertEquals(1, rules.size());
        assertEquals("a.test", rules.get(0).name);
        assertEquals(2, rules.get(0).addresses.size());
        assertEquals(42L, rules.get(0).createdAt);
    }
}
