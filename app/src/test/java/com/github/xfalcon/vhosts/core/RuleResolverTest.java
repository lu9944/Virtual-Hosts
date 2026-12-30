package com.github.xfalcon.vhosts.core;

import com.github.xfalcon.vhosts.data.HostRule;
import com.github.xfalcon.vhosts.data.MissingPolicy;
import com.github.xfalcon.vhosts.data.RuleAddress;
import com.github.xfalcon.vhosts.data.RuleKind;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class RuleResolverTest {
    private static HostRule rule(long id, String domain, RuleKind kind, boolean enabled,
                                 int ttl, MissingPolicy policy, RuleAddress... addresses) {
        return new HostRule(id, HostRule.DEFAULT_PROFILE_ID, domain, kind, enabled,
                ttl, policy, 1000L, 1000L, Arrays.asList(addresses));
    }

    static List<HostRule> baseRules(boolean includeRule6) {
        List<HostRule> rules = new java.util.ArrayList<>(Arrays.asList(
                rule(1, "example.test", RuleKind.SUFFIX, true, 60, MissingPolicy.FORWARD,
                        new RuleAddress("A", "192.0.2.1")),
                rule(2, "lab.example.test", RuleKind.SUBDOMAINS, true, 60,
                        MissingPolicy.FORWARD, new RuleAddress("A", "192.0.2.2")),
                rule(3, "nas.lab.example.test", RuleKind.EXACT, true, 60,
                        MissingPolicy.LOCAL_ONLY,
                        new RuleAddress("A", "192.0.2.10"),
                        new RuleAddress("A", "192.0.2.11"),
                        new RuleAddress("AAAA", "2001:db8::10")),
                rule(4, "git.lab.example.test", RuleKind.EXACT, true, 60,
                        MissingPolicy.LOCAL_ONLY, new RuleAddress("A", "192.0.2.20")),
                rule(5, "off.lab.example.test", RuleKind.EXACT, false, 60,
                        MissingPolicy.LOCAL_ONLY, new RuleAddress("A", "192.0.2.30"))
        ));
        if (includeRule6) {
            rules.add(rule(6, "lab.example.test", RuleKind.SUFFIX, true, 60,
                    MissingPolicy.FORWARD, new RuleAddress("A", "192.0.2.40")));
        }
        return rules;
    }

    static RuleSnapshot snapshot(boolean includeRule6) {
        return RuleSnapshot.fromRules(1L, 7L, baseRules(includeRule6));
    }

    @Test
    public void t01SuffixMatchesApexLegacyBehaviour() {
        RuleResolver.Decision d = RuleResolver.resolve(snapshot(false), "example.test", 1);
        assertEquals(RuleResolver.Outcome.ANSWER, d.getOutcome());
        assertEquals(1L, d.targetRuleId());
        assertEquals("192.0.2.1", d.getAddresses().get(0).getAddress());
    }

    @Test
    public void t02SubdomainsDoesNotCoverItsOwnApex() {
        RuleResolver.Decision d = RuleResolver.resolve(snapshot(false), "lab.example.test", 1);
        assertEquals(RuleResolver.Outcome.ANSWER, d.getOutcome());
        assertEquals(1L, d.targetRuleId());
        assertEquals("192.0.2.1", d.getAddresses().get(0).getAddress());
    }

    @Test
    public void t03LongestSuffixWinsByLabelBoundary() {
        RuleResolver.Decision d = RuleResolver.resolve(snapshot(false), "a.b.lab.example.test", 1);
        assertEquals(2L, d.targetRuleId());
        assertEquals("192.0.2.2", d.getAddresses().get(0).getAddress());
    }

    @Test
    public void t04CaseAndTrailingDotAndMultipleAddresses() {
        String normalized = RuleResolver.normalizeQueryName("NAS.LAB.Example.Test.");
        assertEquals("nas.lab.example.test", normalized);
        RuleResolver.Decision d = RuleResolver.resolve(snapshot(false), normalized, 1);
        assertEquals(RuleResolver.Outcome.ANSWER, d.getOutcome());
        assertEquals(3L, d.targetRuleId());
        assertEquals(2, d.getAddresses().size());
        assertEquals("192.0.2.10", d.getAddresses().get(0).getAddress());
        assertEquals("192.0.2.11", d.getAddresses().get(1).getAddress());
        assertEquals(60, d.getTtlSeconds());
    }

    @Test
    public void t05NaaaReturnsConfiguredIpv6() {
        RuleResolver.Decision d = RuleResolver.resolve(snapshot(false),
                "nas.lab.example.test", RuleResolver.TYPE_AAAA);
        assertEquals(RuleResolver.Outcome.ANSWER, d.getOutcome());
        assertEquals("2001:db8::10", d.getAddresses().get(0).getAddress());
    }

    @Test
    public void t06DisabledRuleDoesNotMatchAndWiderRuleApplies() {
        RuleResolver.Decision d = RuleResolver.resolve(snapshot(false), "off.lab.example.test", 1);
        assertEquals(RuleResolver.Outcome.ANSWER, d.getOutcome());
        assertEquals(2L, d.targetRuleId());
        assertEquals("192.0.2.2", d.getAddresses().get(0).getAddress());
    }

    @Test
    public void t07SimilarSuffixDoesNotMatchByPlainEndsWith() {
        RuleResolver.Decision d = RuleResolver.resolve(snapshot(false), "otherexample.test", 1);
        assertEquals(RuleResolver.Outcome.FORWARD, d.getOutcome());
    }

    @Test
    public void t08MissingAaaaForwardsWithoutParentFallback() {
        RuleResolver.Decision d = RuleResolver.resolve(snapshot(false),
                "a.lab.example.test", RuleResolver.TYPE_AAAA);
        assertEquals(RuleResolver.Outcome.FORWARD, d.getOutcome());
        assertEquals(2L, d.targetRuleId());
    }

    @Test
    public void t09MissingAaaaUnderLocalOnlyIsNodata() {
        RuleResolver.Decision d = RuleResolver.resolve(snapshot(false),
                "git.lab.example.test", RuleResolver.TYPE_AAAA);
        assertEquals(RuleResolver.Outcome.LOCAL_NODATA, d.getOutcome());
        assertEquals(4L, d.targetRuleId());
        assertTrue(d.getAddresses().isEmpty());
    }

    @Test
    public void t10AndT11HttpsAndSvcbUnderLocalOnlyAreNodata() {
        RuleResolver.Decision https = RuleResolver.resolve(snapshot(false),
                "git.lab.example.test", RuleResolver.TYPE_HTTPS);
        RuleResolver.Decision svcb = RuleResolver.resolve(snapshot(false),
                "git.lab.example.test", RuleResolver.TYPE_SVCB);
        assertEquals(RuleResolver.Outcome.LOCAL_NODATA, https.getOutcome());
        assertEquals(RuleResolver.Outcome.LOCAL_NODATA, svcb.getOutcome());
        assertEquals(4L, https.targetRuleId());
    }

    @Test
    public void t12ExactAAnswer() {
        RuleResolver.Decision d = RuleResolver.resolve(snapshot(false),
                "git.lab.example.test", RuleResolver.TYPE_A);
        assertEquals(RuleResolver.Outcome.ANSWER, d.getOutcome());
        assertEquals(4L, d.targetRuleId());
        assertEquals("192.0.2.20", d.getAddresses().get(0).getAddress());
    }

    @Test
    public void t13SameSuffixRuleTakesApexWhenPresent() {
        RuleResolver.Decision d = RuleResolver.resolve(snapshot(true), "lab.example.test", 1);
        assertEquals(6L, d.targetRuleId());
        assertEquals("192.0.2.40", d.getAddresses().get(0).getAddress());
    }

    @Test
    public void t14SubdomainsPreferredOverSuffixAtSameBoundary() {
        RuleResolver.Decision d = RuleResolver.resolve(snapshot(true),
                "a.lab.example.test", RuleResolver.TYPE_A);
        assertEquals(2L, d.targetRuleId());
        assertEquals("192.0.2.2", d.getAddresses().get(0).getAddress());
    }

    @Test
    public void suffixMatchesProperSubdomainWhenNoSubdomainsRule() {
        RuleResolver.Decision d = RuleResolver.resolve(snapshot(false),
                "deep.sub.example.test", 1);
        assertEquals(1L, d.targetRuleId());
        assertEquals(RuleResolver.Outcome.ANSWER, d.getOutcome());
    }
}
