package com.github.xfalcon.vhosts.core;

import java.util.concurrent.Executor;

/**
 * Single ordered reload path for rule hot-swaps. Tasks are serialized on the
 * supplied executor, coalesced to the latest requested revision and validated
 * against the active session and profile before publishing. A late, stale
 * task is never allowed to overwrite a newer snapshot.
 */
public final class ReloadCoordinator {
    public interface SnapshotLoader {
        RuleSnapshot load() throws Exception;
    }

    public interface SnapshotApplier {
        boolean apply(RuleSnapshot snapshot) throws Exception;
    }

    public interface Listener {
        void onApplied(RuleSnapshot snapshot);

        void onFailed(long requestedRevision, Exception error, RuleSnapshot retained);
    }

    private final Executor executor;
    private final SnapshotLoader loader;
    private final SnapshotApplier applier;
    private final Listener listener;

    private final Object lock = new Object();
    private long sessionId = 0L;
    private long profileId = 1L;
    private long requestedRevision = -1L;
    private boolean pending = false;
    private boolean scheduled = false;
    private long appliedRevision = -1L;
    private RuleSnapshot currentSnapshot;
    private boolean closed = false;

    public ReloadCoordinator(Executor executor, SnapshotLoader loader,
                             SnapshotApplier applier, Listener listener) {
        this.executor = executor;
        this.loader = loader;
        this.applier = applier;
        this.listener = listener == null ? new Listener() {
            @Override
            public void onApplied(RuleSnapshot snapshot) {
            }

            @Override
            public void onFailed(long requestedRevision, Exception error,
                                 RuleSnapshot retained) {
            }
        } : listener;
    }

    public void startSession(long newSessionId, long newProfileId) {
        synchronized (lock) {
            sessionId = newSessionId;
            profileId = newProfileId;
            appliedRevision = -1L;
            currentSnapshot = null;
            requestedRevision = -1L;
            pending = true;
            scheduleLocked();
        }
    }

    public void stopSession() {
        synchronized (lock) {
            sessionId = 0L;
            pending = false;
            appliedRevision = -1L;
            currentSnapshot = null;
            requestedRevision = -1L;
        }
    }

    /**
     * Requests a reload for a committed revision. Negative revision means
     * "read whatever is newest" (used at startup and after network changes).
     */
    public void requestReload(long revision) {
        synchronized (lock) {
            if (closed || sessionId == 0L) {
                return;
            }
            if (revision < 0) {
                requestedRevision = -1L;
            } else if (pending && requestedRevision < 0) {
                // Already coalescing toward the newest snapshot.
            } else if (!pending) {
                requestedRevision = revision;
            } else {
                requestedRevision = Math.max(requestedRevision, revision);
            }
            if (revision >= 0 && appliedRevision >= revision && !pending) {
                return;
            }
            pending = true;
            scheduleLocked();
        }
    }

    private void scheduleLocked() {
        if (!scheduled && sessionId != 0L) {
            scheduled = true;
            executor.execute(this::runLoop);
        }
    }

    private void runLoop() {
        while (true) {
            long taskSession;
            long taskProfile;
            long taskRevision;
            synchronized (lock) {
                if (sessionId == 0L || !pending) {
                    scheduled = false;
                    return;
                }
                taskSession = sessionId;
                taskProfile = profileId;
                taskRevision = requestedRevision;
                pending = false;
            }

            RuleSnapshot loaded = null;
            Exception failure = null;
            try {
                loaded = loader.load();
            } catch (Exception e) {
                failure = e;
            }

            synchronized (lock) {
                if (sessionId == 0L || sessionId != taskSession) {
                    // Session stopped or replaced while loading: discard result.
                    if (sessionId == 0L) {
                        scheduled = false;
                        return;
                    }
                    if (!pending) {
                        scheduled = false;
                        return;
                    }
                    continue;
                }
                if (failure != null) {
                    listener.onFailed(taskRevision, failure, currentSnapshot);
                    if (!pending) {
                        scheduled = false;
                        return;
                    }
                    continue;
                }
                if (loaded == null || loaded.getProfileId() != taskProfile
                        || (taskRevision >= 0 && loaded.getRevision() < taskRevision)) {
                    listener.onFailed(taskRevision,
                            new IllegalStateException("Snapshot does not satisfy request"),
                            currentSnapshot);
                    if (!pending) {
                        scheduled = false;
                        return;
                    }
                    continue;
                }
                if (currentSnapshot != null && loaded.getRevision() < appliedRevision) {
                    // Stale result must not overwrite a newer applied snapshot.
                    if (!pending) {
                        scheduled = false;
                        return;
                    }
                    continue;
                }
                boolean newerPending = pending && (requestedRevision < 0
                        || requestedRevision > loaded.getRevision());
                if (newerPending) {
                    // Coalesce: skip intermediate publish and read the latest.
                    continue;
                }
                if (pending) {
                    // Pending request is already satisfied by this snapshot.
                    pending = false;
                }
                try {
                    if (applier.apply(loaded)) {
                        currentSnapshot = loaded;
                        appliedRevision = loaded.getRevision();
                        listener.onApplied(loaded);
                    } else {
                        listener.onFailed(taskRevision, new IllegalStateException(
                                "Snapshot rejected by active session"), currentSnapshot);
                    }
                } catch (Exception e) {
                    listener.onFailed(taskRevision, e, currentSnapshot);
                }
                if (!pending) {
                    scheduled = false;
                    return;
                }
            }
        }
    }

    public long getAppliedRevision() {
        synchronized (lock) {
            return appliedRevision;
        }
    }

    public RuleSnapshot getCurrentSnapshot() {
        synchronized (lock) {
            return currentSnapshot;
        }
    }

    public long getSessionId() {
        synchronized (lock) {
            return sessionId;
        }
    }

    public void close() {
        synchronized (lock) {
            closed = true;
            sessionId = 0L;
            pending = false;
            scheduled = false;
        }
    }
}
