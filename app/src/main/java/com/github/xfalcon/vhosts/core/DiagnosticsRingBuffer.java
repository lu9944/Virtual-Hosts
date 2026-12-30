package com.github.xfalcon.vhosts.core;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Bounded in-process diagnostics buffer (max 200 entries, auto-off after 10
 * minutes). It is off by default and never records queries, addresses or SSIDs.
 */
public final class DiagnosticsRingBuffer {
    public static final int MAX_ENTRIES = 200;
    public static final long AUTO_OFF_MILLIS = 10 * 60 * 1000L;

    private static final Pattern IPV4 = Pattern.compile("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b");
    private static final Pattern IPV6 = Pattern.compile("\\b(?:[0-9a-fA-F]{1,4}:){2,}[0-9a-fA-F:]*\\b");
    private static final Pattern HOSTNAME =
            Pattern.compile("\\b[a-zA-Z0-9_-]+(?:\\.[a-zA-Z0-9_-]+)+\\b");

    public static final class Entry {
        public final long timestamp;
        public final String category;
        public final String message;

        Entry(long timestamp, String category, String message) {
            this.timestamp = timestamp;
            this.category = category == null ? "general" : category;
            this.message = message == null ? "" : message;
        }
    }

    private final ArrayDeque<Entry> entries = new ArrayDeque<>();
    private boolean enabled;
    private long enabledAt;

    public synchronized boolean isEnabled(long nowMillis) {
        if (enabled && nowMillis - enabledAt > AUTO_OFF_MILLIS) {
            enabled = false;
        }
        return enabled;
    }

    public synchronized void setEnabled(boolean enable, long nowMillis) {
        if (enable && !enabled) {
            enabledAt = nowMillis;
        }
        enabled = enable;
    }

    public synchronized boolean add(long nowMillis, String category, String message) {
        if (!isEnabled(nowMillis)) {
            return false;
        }
        while (entries.size() >= MAX_ENTRIES) {
            entries.removeFirst();
        }
        entries.addLast(new Entry(nowMillis, category, redact(message)));
        return true;
    }

    public synchronized List<Entry> snapshot() {
        return Collections.unmodifiableList(new ArrayList<>(entries));
    }

    public synchronized void clear() {
        entries.clear();
    }

    public synchronized String exportText(boolean redact) {
        StringBuilder builder = new StringBuilder();
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
        for (Entry entry : entries) {
            String message = redact ? redact(entry.message) : entry.message;
            builder.append(format.format(new Date(entry.timestamp)))
                    .append(" [").append(entry.category).append("] ")
                    .append(message).append('\n');
        }
        return builder.toString();
    }

    public static String redact(String text) {
        if (text == null) {
            return "";
        }
        String value = IPV4.matcher(text).replaceAll("<ip>");
        value = IPV6.matcher(value).replaceAll("<ip>");
        value = HOSTNAME.matcher(value).replaceAll("<host>");
        return value;
    }
}
