package com.github.xfalcon.vhosts.core;

/**
 * Monotonic network/config generation counter. Requests remember the epoch
 * they were issued under so late responses from an old network can be
 * discarded.
 */
public final class NetworkEpochTracker {
    private NetworkState current = NetworkState.offline(0);
    private int epoch = 0;
    private String configKey = "";

    public synchronized NetworkState update(NetworkState candidate) {
        if (candidate == null) {
            return current;
        }
        if (current.getEpoch() == 0 || !current.sameRouteAs(candidate)) {
            epoch++;
            current = candidate.withEpoch(epoch);
        } else {
            // Keep the already assigned epoch.
            current = candidate.withEpoch(epoch);
        }
        return current;
    }

    /** Increments the epoch when upstream configuration changes. */
    public synchronized NetworkState updateConfigKey(String newConfigKey) {
        String key = newConfigKey == null ? "" : newConfigKey;
        if (!key.equals(configKey)) {
            configKey = key;
            epoch++;
            current = current.withEpoch(epoch == 0 ? 1 : epoch);
        }
        return current;
    }

    public synchronized int currentEpoch() {
        return current.getEpoch();
    }

    public synchronized NetworkState current() {
        return current;
    }

    public synchronized boolean isCurrent(int requestEpoch) {
        return requestEpoch > 0 && requestEpoch == current.getEpoch();
    }

    public synchronized int capture() {
        return current.getEpoch();
    }

    public synchronized void reset() {
        epoch++;
        current = NetworkState.offline(epoch);
        configKey = "";
    }
}
