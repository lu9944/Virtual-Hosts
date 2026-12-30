package com.github.xfalcon.vhosts.core;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class NetworkEpochTest {
    private static NetworkState state(String key, String dns) {
        return new NetworkState(0, NetworkState.Transport.WIFI, key,
                Collections.singletonList(dns), false, false, true);
    }

    @Test
    public void epochIncrementsOnlyWhenRouteOrConfigChanges() {
        NetworkEpochTracker tracker = new NetworkEpochTracker();
        NetworkState first = tracker.update(state("wifi-1", "192.0.2.53"));
        assertEquals(1, first.getEpoch());
        int captured = tracker.capture();
        assertTrue(tracker.isCurrent(captured));
        NetworkState same = tracker.update(state("wifi-1", "192.0.2.53"));
        assertEquals(1, same.getEpoch());
        NetworkState changedDns = tracker.update(state("wifi-1", "192.0.2.54"));
        assertEquals(2, changedDns.getEpoch());
        assertFalse(tracker.isCurrent(captured));
        NetworkState cellular = tracker.update(new NetworkState(0,
                NetworkState.Transport.CELLULAR, "cell-1",
                Collections.singletonList("198.51.100.1"), false, false, true));
        assertEquals(3, cellular.getEpoch());
        tracker.updateConfigKey("follow_network|");
        assertEquals(4, tracker.currentEpoch());
        tracker.updateConfigKey("custom|1.1.1.1");
        assertEquals(5, tracker.currentEpoch());
        assertEquals(5, tracker.capture());
    }

    @Test
    public void staleResponseFromOldEpochIsRejected() {
        NetworkEpochTracker tracker = new NetworkEpochTracker();
        tracker.update(state("wifi-1", "192.0.2.53"));
        int requestEpoch = tracker.capture();
        tracker.update(state("wifi-2", "192.0.2.99"));
        assertFalse(tracker.isCurrent(requestEpoch));
        assertTrue(tracker.isCurrent(tracker.capture()));
    }

    @Test
    public void offlineAndPrivateDnsChangesAdvanceEpoch() {
        NetworkEpochTracker tracker = new NetworkEpochTracker();
        tracker.update(state("wifi-1", "192.0.2.53"));
        int e1 = tracker.capture();
        tracker.update(NetworkState.offline(0));
        assertTrue(tracker.capture() > e1);
        int e2 = tracker.capture();
        tracker.update(new NetworkState(0, NetworkState.Transport.WIFI, "wifi-1",
                Collections.singletonList("192.0.2.53"), true, true, true));
        assertTrue(tracker.capture() > e2);
    }

    @Test
    public void pureUpstreamConfigurationValidation() {
        UpstreamConfig config = UpstreamConfig.custom("1.1.1.1", "2606:4700:4700::1111");
        assertTrue(config.isValid());
        assertEquals(2, config.getCustomServers().size());
        assertEquals(UpstreamConfig.Mode.CUSTOM, config.getMode());
        assertTrue(UpstreamConfig.custom(null, "").getCustomServers().isEmpty());
        assertFalse(UpstreamConfig.custom("not-an-ip", "1.1.1.1:53").isValid());
        assertEquals("follow_network|", UpstreamConfig.followNetwork().key());
    }
}
