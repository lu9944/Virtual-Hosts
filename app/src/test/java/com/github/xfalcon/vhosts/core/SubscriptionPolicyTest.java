package com.github.xfalcon.vhosts.core;

import com.github.xfalcon.vhosts.network.SubscriptionFetcher;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class SubscriptionPolicyTest {
    @Test
    public void urlRequiresHttpsAndNoCredentials() {
        assertTrue(SubscriptionPolicy.isValidUrl("https://example.com/hosts.txt"));
        assertFalse(SubscriptionPolicy.isValidUrl("http://example.com/hosts.txt"));
        assertFalse(SubscriptionPolicy.isValidUrl("https://user:pass@example.com/hosts"));
        assertFalse(SubscriptionPolicy.isValidUrl("ftp://example.com/hosts"));
        assertFalse(SubscriptionPolicy.isValidUrl("not a url"));
    }

    @Test
    public void dangerousDeletionRules() {
        assertFalse(SubscriptionPolicy.isDangerousDeletion(0, 0));
        assertTrue(SubscriptionPolicy.isDangerousDeletion(3, 0));
        assertFalse(SubscriptionPolicy.isDangerousDeletion(3, 2));
        assertTrue(SubscriptionPolicy.isDangerousDeletion(10, 4));
        assertFalse(SubscriptionPolicy.isDangerousDeletion(10, 5));
        assertTrue(SubscriptionPolicy.isDangerousDeletion(5, 2));
        assertFalse(SubscriptionPolicy.isDangerousDeletion(5, 3));
    }

    @Test
    public void redirectAndNotModifiedHelpers() {
        assertTrue(SubscriptionPolicy.isRedirect(301));
        assertTrue(SubscriptionPolicy.isRedirect(308));
        assertFalse(SubscriptionPolicy.isRedirect(200));
        assertTrue(SubscriptionPolicy.isNotModified(304));
    }

    @Test
    public void parsesHostsTextAndJsonPayloads() throws Exception {
        List<BackupCodec.BackupRule> hosts = SubscriptionFetcher.parsePayload(
                "# hosts\n192.0.2.1 a.test b.test\n2001:db8::1 a.test\n", 100L);
        assertEquals(2, hosts.size());
        assertEquals("a.test", hosts.get(0).name);
        assertEquals(2, hosts.get(0).addresses.size());

        String json = BackupCodec.encode(java.util.Collections.singletonList(
                new BackupCodec.BackupProfile("Default", java.util.Collections.singletonList(
                        new BackupCodec.BackupRule("j.test", com.github.xfalcon.vhosts.data.RuleKind.EXACT,
                                true, java.util.Collections.singletonList(
                                new com.github.xfalcon.vhosts.data.RuleAddress("A", "192.0.2.5")),
                                60, com.github.xfalcon.vhosts.data.MissingPolicy.FORWARD,
                                1L, 2L)))));
        List<BackupCodec.BackupRule> parsedJson = SubscriptionFetcher.parsePayload(json, 200L);
        assertEquals(1, parsedJson.size());
        assertEquals("j.test", parsedJson.get(0).name);
    }

    @Test
    public void rejectsEmptyAndInvalidPayloads() {
        try {
            SubscriptionFetcher.parsePayload("", 1L);
            fail("empty accepted");
        } catch (SubscriptionFetcher.FetchException expected) {
            // Expected.
        }
        try {
            SubscriptionFetcher.parsePayload("not-an-ip host.test\n", 1L);
            fail("invalid hosts accepted");
        } catch (SubscriptionFetcher.FetchException expected) {
            // Expected.
        }
        try {
            SubscriptionFetcher.parsePayload("{\"formatVersion\":9,\"profiles\":[]}", 1L);
            fail("unknown version accepted");
        } catch (SubscriptionFetcher.FetchException expected) {
            // Expected.
        }
    }
}
