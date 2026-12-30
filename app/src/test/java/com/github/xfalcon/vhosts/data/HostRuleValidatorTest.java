package com.github.xfalcon.vhosts.data;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class HostRuleValidatorTest {
    @Test
    public void normalizesExactSubdomainsAndSuffix() {
        HostRuleValidator.DomainResult exact =
                HostRuleValidator.normalizeDomain("  Example.COM. ", RuleKind.EXACT);
        assertNotNull(exact);
        assertEquals("example.com", exact.nameAscii);
        assertEquals(RuleKind.EXACT, exact.kind);

        HostRuleValidator.DomainResult sub =
                HostRuleValidator.normalizeDomain("*.Lab.Example.Test", null);
        assertEquals("lab.example.test", sub.nameAscii);
        assertEquals(RuleKind.SUBDOMAINS, sub.kind);
        assertEquals("*.lab.example.test", sub.displayName);

        HostRuleValidator.DomainResult suffix =
                HostRuleValidator.normalizeDomain(".Lab.Example.Test.", RuleKind.SUFFIX);
        assertEquals("lab.example.test", suffix.nameAscii);
        assertEquals(RuleKind.SUFFIX, suffix.kind);
        assertEquals(".lab.example.test", suffix.displayName);

        assertNull(HostRuleValidator.normalizeDomain("*.example.test", RuleKind.EXACT));
        assertNull(HostRuleValidator.normalizeDomain(".example.test", RuleKind.SUBDOMAINS));
    }

    @Test
    public void rejectsInvalidDomainsAndAcceptsLegacyUnderscore() {
        assertNull(HostRuleValidator.normalizeDomain("", RuleKind.EXACT));
        assertNull(HostRuleValidator.normalizeDomain("bad..example.test", RuleKind.EXACT));
        assertNull(HostRuleValidator.normalizeDomain("bad.example.test..", RuleKind.EXACT));
        assertNull(HostRuleValidator.normalizeDomain("bad.*.example.test", RuleKind.EXACT));
        assertNull(HostRuleValidator.normalizeDomain("-bad.example.test", RuleKind.EXACT));
        assertNull(HostRuleValidator.normalizeDomain("bad-.example.test", RuleKind.EXACT));
        assertNull(HostRuleValidator.normalizeDomain("192.0.2.10", RuleKind.EXACT));
        assertNull(HostRuleValidator.normalizeDomain("2001:db8::1", RuleKind.EXACT));
        StringBuilder longLabel = new StringBuilder();
        for (int i = 0; i < 64; i++) {
            longLabel.append('a');
        }
        assertNull(HostRuleValidator.normalizeDomain(longLabel + ".test", RuleKind.EXACT));
        assertNotNull(HostRuleValidator.normalizeDomain("_service._tcp.example.test",
                RuleKind.EXACT));
    }

    @Test
    public void convertsIdnAndReportsOriginal() {
        HostRuleValidator.DomainResult result =
                HostRuleValidator.normalizeDomain("例子.测试", RuleKind.EXACT);
        assertNotNull(result);
        assertTrue(result.idnConverted);
        assertTrue(result.nameAscii.startsWith("xn--"));
        assertTrue(result.displayName.contains("例子.测试"));
    }

    @Test
    public void legacyWildcardBecomesSuffixToPreserveApexBehaviour() {
        HostRuleValidator.DomainResult legacy =
                HostRuleValidator.normalizeLegacyDomain("*.example.test");
        assertEquals(RuleKind.SUFFIX, legacy.kind);
        assertEquals("example.test", legacy.nameAscii);
        HostRuleValidator.DomainResult plain =
                HostRuleValidator.normalizeLegacyDomain("example.test");
        assertEquals(RuleKind.EXACT, plain.kind);
    }

    @Test
    public void normalizesAndDeduplicatesEquivalentIpLiterals() {
        assertEquals("192.0.2.10", HostRuleValidator.normalizeIp(" 192.0.2.10 "));
        assertEquals("2001:db8::10",
                HostRuleValidator.normalizeIp("2001:0DB8:0:0:0:0:0:0010"));
        assertNull(HostRuleValidator.normalizeIp("example.com"));
        assertNull(HostRuleValidator.normalizeIp("1.1.1.1:53"));
        assertNull(HostRuleValidator.normalizeIp("fe80::1%wlan0"));
        assertNull(HostRuleValidator.normalizeIp("[2001:db8::1]"));
        List<RuleAddress> normalized = HostRuleValidator.normalizeAddresses(Arrays.asList(
                new RuleAddress("AAAA", "2001:0db8::10"),
                new RuleAddress("AAAA", "2001:db8::0010"),
                new RuleAddress("A", "192.0.2.1"),
                new RuleAddress("A", "192.0.2.1")));
        assertEquals(2, normalized.size());
        assertEquals("AAAA", normalized.get(0).getRrtype());
        assertEquals("2001:db8::10", normalized.get(0).getAddress());
        assertEquals("A", normalized.get(1).getRrtype());
        assertEquals("192.0.2.1", normalized.get(1).getAddress());
    }

    @Test
    public void ttlBoundariesAndOverflow() {
        assertTrue(HostRuleValidator.isValidTtl(0));
        assertTrue(HostRuleValidator.isValidTtl(60));
        assertTrue(HostRuleValidator.isValidTtl(86400));
        assertFalse(HostRuleValidator.isValidTtl(-1));
        assertFalse(HostRuleValidator.isValidTtl(86401));
        assertEquals(0, HostRuleValidator.parseTtl("0"));
        assertEquals(60, HostRuleValidator.parseTtl(" 60 "));
        assertEquals(86400, HostRuleValidator.parseTtl("86400"));
        assertEquals(-1, HostRuleValidator.parseTtl("-1"));
        assertEquals(-1, HostRuleValidator.parseTtl("86401"));
        assertEquals(-1, HostRuleValidator.parseTtl("2147483648"));
        assertEquals(-1, HostRuleValidator.parseTtl("12a"));
        assertEquals(-1, HostRuleValidator.parseTtl(""));
    }
}
