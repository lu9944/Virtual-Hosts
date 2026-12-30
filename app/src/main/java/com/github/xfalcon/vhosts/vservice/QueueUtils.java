package com.github.xfalcon.vhosts.vservice;

import com.github.xfalcon.vhosts.core.RuntimeMetrics;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/** Bounded queue helpers with explicit drop accounting. */
public final class QueueUtils {
    public static final int CAPACITY = 256;

    private QueueUtils() {
    }

    public static <T> boolean offer(BlockingQueue<T> queue, T item,
                                    RuntimeMetrics metrics, String name,
                                    long timeoutMs) {
        if (queue == null || item == null) {
            if (metrics != null) {
                metrics.increment(name + "_drops");
            }
            return false;
        }
        metrics.recordPeak(name + "_peak", queue.size());
        boolean accepted;
        try {
            if (timeoutMs <= 0) {
                accepted = queue.offer(item);
            } else {
                accepted = queue.offer(item, timeoutMs, TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            accepted = false;
        }
        if (accepted) {
            metrics.recordPeak(name + "_peak", queue.size());
        } else {
            metrics.increment(name + "_drops");
        }
        return accepted;
    }
}
