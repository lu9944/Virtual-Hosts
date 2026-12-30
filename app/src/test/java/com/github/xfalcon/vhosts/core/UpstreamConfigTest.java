package com.github.xfalcon.vhosts.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertNotNull;

public class UpstreamConfigTest {
    @Test
    public void acceptsOnlyUnambiguousNumericServers() {
        assertEquals("1.1.1.1", UpstreamConfig.validateServer(" 1.1.1.1 "));
        assertEquals("2001:4860:4860::8888",
                UpstreamConfig.validateServer("2001:4860:4860:0:0:0:0:8888"));
        assertEquals("192.168.1.1", UpstreamConfig.validateServer("192.168.1.1"));
        assertNotNull(UpstreamConfig.validateServer("8.8.8.8"));
        assertNull(UpstreamConfig.validateServer("dns.google"));
        assertNull(UpstreamConfig.validateServer("1.1.1.1:53"));
        assertNull(UpstreamConfig.validateServer("[2001:4860:4860::8888]"));
        assertNull(UpstreamConfig.validateServer("fe80::1%wlan0"));
        assertNull(UpstreamConfig.validateServer("0.0.0.0"));
        assertNull(UpstreamConfig.validateServer("::"));
        assertNull(UpstreamConfig.validateServer("224.0.0.251"));
        assertNull(UpstreamConfig.validateServer("ff02::1"));
        assertNull(UpstreamConfig.validateServer("255.255.255.255"));
        assertNull(UpstreamConfig.validateServer("127.0.0.1"));
        assertNull(UpstreamConfig.validateServer("fe80::1"));
        assertNull(UpstreamConfig.validateServer(""));
    }

    @Test
    public void customServersAreDeduplicatedAndNormalized() {
        UpstreamConfig config = UpstreamConfig.custom("1.1.1.1", "2001:0db8::1");
        assertEquals(2, config.getCustomServers().size());
        assertEquals("2001:db8::1", config.getCustomServers().get(1));
        UpstreamConfig duplicate = UpstreamConfig.custom("1.1.1.1", "1.1.1.1");
        assertEquals(1, duplicate.getCustomServers().size());
        assertEquals(UpstreamConfig.Mode.CUSTOM, config.getMode());
        assertEquals("custom 1.1.1.1, 2001:db8::1",
                config.describe(java.util.Collections.<String>emptyList()));
    }
}
