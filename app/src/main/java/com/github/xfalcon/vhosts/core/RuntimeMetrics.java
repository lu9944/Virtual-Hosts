package com.github.xfalcon.vhosts.core;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Aggregated runtime counters. No domain name, IP address or SSID is stored.
 */
public final class RuntimeMetrics {
    private final ConcurrentHashMap<String, AtomicLong> counters = new ConcurrentHashMap<>();

    public synchronized void increment(String name) {
        increment(name, 1L);
    }

    public synchronized void increment(String name, long delta) {
        if (name == null) {
            return;
        }
        AtomicLong value = counters.get(name);
        if (value == null) {
            value = new AtomicLong();
            counters.put(name, value);
        }
        value.addAndGet(delta);
    }

    public synchronized void recordPeak(String name, long value) {
        if (name == null) {
            return;
        }
        AtomicLong current = counters.get(name);
        if (current == null) {
            current = new AtomicLong();
            counters.put(name, current);
        }
        if (value > current.get()) {
            current.set(value);
        }
    }

    public long get(String name) {
        AtomicLong value = counters.get(name);
        return value == null ? 0L : value.get();
    }

    public synchronized Map<String, Long> snapshot() {
        Map<String, Long> result = new LinkedHashMap<>();
        java.util.List<String> keys = new java.util.ArrayList<>(counters.keySet());
        java.util.Collections.sort(keys);
        for (String key : keys) {
            result.put(key, counters.get(key).get());
        }
        return result;
    }

    public String describe() {
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, Long> entry : snapshot().entrySet()) {
            builder.append(entry.getKey()).append('=').append(entry.getValue()).append(' ');
        }
        return builder.toString().trim();
    }

    public synchronized void reset() {
        counters.clear();
    }
}
