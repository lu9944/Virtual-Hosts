package com.github.xfalcon.vhosts.core;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DiagnosticsTest {
    @Test
    public void ringBufferIsBoundedAndOffByDefault() {
        DiagnosticsRingBuffer buffer = new DiagnosticsRingBuffer();
        assertFalse(buffer.isEnabled(1000L));
        assertFalse(buffer.add(1000L, "test", "message"));
        buffer.setEnabled(true, 1000L);
        for (int i = 0; i < 250; i++) {
            assertTrue(buffer.add(1000L + i, "test", "message " + i));
        }
        List<DiagnosticsRingBuffer.Entry> entries = buffer.snapshot();
        assertEquals(200, entries.size());
        assertEquals("message 50", entries.get(0).message);
        assertEquals("message 249", entries.get(199).message);
    }

    @Test
    public void autoOffAfterTenMinutesAndManualClear() {
        DiagnosticsRingBuffer buffer = new DiagnosticsRingBuffer();
        buffer.setEnabled(true, 0L);
        assertTrue(buffer.isEnabled(10 * 60 * 1000L));
        assertFalse(buffer.isEnabled(10 * 60 * 1000L + 1));
        assertFalse(buffer.add(10 * 60 * 1000L + 2, "test", "late"));
        buffer.setEnabled(true, 20 * 60 * 1000L);
        assertTrue(buffer.add(20 * 60 * 1000L, "test", "ip 192.0.2.1 host.example.test"));
        buffer.clear();
        assertTrue(buffer.snapshot().isEmpty());
    }

    @Test
    public void redactionHidesIpsAndHostnames() {
        String redacted = DiagnosticsRingBuffer.redact(
                "query 192.0.2.10 and 2001:db8::1 for nas.example.test");
        assertFalse(redacted.contains("192.0.2.10"));
        assertFalse(redacted.contains("2001:db8::1"));
        assertFalse(redacted.contains("nas.example.test"));
        assertTrue(redacted.contains("<ip>"));
        assertTrue(redacted.contains("<host>"));
    }

    @Test
    public void metricsTrackAggregatesAndPeaks() {
        RuntimeMetrics metrics = new RuntimeMetrics();
        metrics.increment("dns_queries");
        metrics.increment("dns_queries", 4);
        metrics.recordPeak("queue_peak", 5);
        metrics.recordPeak("queue_peak", 3);
        metrics.recordPeak("queue_peak", 9);
        assertEquals(5, metrics.get("dns_queries"));
        assertEquals(9, metrics.get("queue_peak"));
        assertTrue(metrics.describe().contains("dns_queries=5"));
    }
}
