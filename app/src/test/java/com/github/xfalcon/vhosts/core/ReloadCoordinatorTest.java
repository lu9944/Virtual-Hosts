package com.github.xfalcon.vhosts.core;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class ReloadCoordinatorTest {
    private static RuleSnapshot snapshot(long revision) {
        return RuleSnapshot.fromRules(1L, revision, java.util.Collections.emptyList());
    }

    private static void await(CountDownLatch latch) throws Exception {
        assertTrue("timed out waiting for latch", latch.await(5, TimeUnit.SECONDS));
    }

    @Test
    public void lateOldTaskCannotOverwriteNewerRequest() throws Exception {
        final CountDownLatch enteredSecond = new CountDownLatch(1);
        final CountDownLatch releaseSecond = new CountDownLatch(1);
        final CountDownLatch appliedThree = new CountDownLatch(1);
        final AtomicInteger calls = new AtomicInteger();
        final List<Long> appliedRevisions = new CopyOnWriteArrayList<>();
        final AtomicReference<RuleSnapshot> installed = new AtomicReference<>();

        ExecutorService executor = Executors.newSingleThreadExecutor();
        ReloadCoordinator coordinator = new ReloadCoordinator(executor,
                new ReloadCoordinator.SnapshotLoader() {
                    @Override
                    public RuleSnapshot load() throws Exception {
                        int call = calls.incrementAndGet();
                        if (call == 2) {
                            enteredSecond.countDown();
                            assertTrue(releaseSecond.await(5, TimeUnit.SECONDS));
                            return snapshot(2);
                        }
                        if (call == 3) {
                            return snapshot(3);
                        }
                        return snapshot(1);
                    }
                },
                new ReloadCoordinator.SnapshotApplier() {
                    @Override
                    public boolean apply(RuleSnapshot snapshot) {
                        installed.set(snapshot);
                        return true;
                    }
                },
                new ReloadCoordinator.Listener() {
                    @Override
                    public void onApplied(RuleSnapshot snapshot) {
                        appliedRevisions.add(snapshot.getRevision());
                        if (snapshot.getRevision() == 3) {
                            appliedThree.countDown();
                        }
                    }

                    @Override
                    public void onFailed(long requestedRevision, Exception error,
                                         RuleSnapshot retained) {
                    }
                });
        try {
            coordinator.startSession(1L, 1L);
            awaitApplied(appliedRevisions, 1L);
            coordinator.requestReload(2L);
            await(enteredSecond);
            coordinator.requestReload(3L);
            releaseSecond.countDown();
            await(appliedThree);
            assertEquals(3L, installed.get().getRevision());
            assertEquals(3L, coordinator.getAppliedRevision());
            assertEquals(2, appliedRevisions.size());
            assertEquals(1L, (long) appliedRevisions.get(0));
            assertEquals(3L, (long) appliedRevisions.get(1));
        } finally {
            coordinator.close();
            executor.shutdownNow();
        }
    }

    @Test
    public void stoppedSessionDiscardsLateResultAndNewSessionStillApplies() throws Exception {
        final CountDownLatch enteredFirst = new CountDownLatch(1);
        final CountDownLatch releaseFirst = new CountDownLatch(1);
        final CountDownLatch appliedFive = new CountDownLatch(1);
        final AtomicInteger calls = new AtomicInteger();
        final List<Long> appliedRevisions = new CopyOnWriteArrayList<>();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        ReloadCoordinator coordinator = new ReloadCoordinator(executor,
                new ReloadCoordinator.SnapshotLoader() {
                    @Override
                    public RuleSnapshot load() throws Exception {
                        int call = calls.incrementAndGet();
                        if (call == 1) {
                            enteredFirst.countDown();
                            assertTrue(releaseFirst.await(5, TimeUnit.SECONDS));
                            return snapshot(1);
                        }
                        return snapshot(5);
                    }
                },
                snapshot -> true,
                new ReloadCoordinator.Listener() {
                    @Override
                    public void onApplied(RuleSnapshot snapshot) {
                        appliedRevisions.add(snapshot.getRevision());
                        if (snapshot.getRevision() == 5) {
                            appliedFive.countDown();
                        }
                    }

                    @Override
                    public void onFailed(long requestedRevision, Exception error,
                                         RuleSnapshot retained) {
                    }
                });
        try {
            coordinator.startSession(1L, 1L);
            await(enteredFirst);
            coordinator.stopSession();
            releaseFirst.countDown();
            coordinator.startSession(2L, 1L);
            await(appliedFive);
            assertEquals(1, appliedRevisions.size());
            assertEquals(5L, (long) appliedRevisions.get(0));
            assertEquals(2L, coordinator.getSessionId());
        } finally {
            coordinator.close();
            executor.shutdownNow();
        }
    }

    @Test
    public void failureKeepsPreviousSnapshotAndRetrySucceeds() throws Exception {
        final AtomicInteger calls = new AtomicInteger();
        final CountDownLatch appliedOne = new CountDownLatch(1);
        final CountDownLatch failedTwo = new CountDownLatch(1);
        final CountDownLatch appliedTwo = new CountDownLatch(1);
        final AtomicReference<RuleSnapshot> retainedOnFailure = new AtomicReference<>();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        ReloadCoordinator coordinator = new ReloadCoordinator(executor,
                new ReloadCoordinator.SnapshotLoader() {
                    @Override
                    public RuleSnapshot load() throws Exception {
                        int call = calls.incrementAndGet();
                        if (call == 2) {
                            throw new IllegalStateException("database busy");
                        }
                        if (call == 3) {
                            return snapshot(2);
                        }
                        return snapshot(1);
                    }
                },
                snapshot -> true,
                new ReloadCoordinator.Listener() {
                    @Override
                    public void onApplied(RuleSnapshot snapshot) {
                        if (snapshot.getRevision() == 1) {
                            appliedOne.countDown();
                        } else if (snapshot.getRevision() == 2) {
                            appliedTwo.countDown();
                        }
                    }

                    @Override
                    public void onFailed(long requestedRevision, Exception error,
                                         RuleSnapshot retained) {
                        retainedOnFailure.set(retained);
                        failedTwo.countDown();
                    }
                });
        try {
            coordinator.startSession(1L, 1L);
            await(appliedOne);
            coordinator.requestReload(2L);
            await(failedTwo);
            assertEquals(1L, coordinator.getAppliedRevision());
            assertNotNull(retainedOnFailure.get());
            assertEquals(1L, retainedOnFailure.get().getRevision());
            coordinator.requestReload(2L);
            await(appliedTwo);
            assertEquals(2L, coordinator.getAppliedRevision());
        } finally {
            coordinator.close();
            executor.shutdownNow();
        }
    }

    @Test
    public void multipleRequestsCoalesceToLatestRevision() throws Exception {
        final CountDownLatch enteredSecond = new CountDownLatch(1);
        final CountDownLatch releaseSecond = new CountDownLatch(1);
        final CountDownLatch appliedFour = new CountDownLatch(1);
        final AtomicInteger calls = new AtomicInteger();
        final List<Long> appliedRevisions = new CopyOnWriteArrayList<>();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        ReloadCoordinator coordinator = new ReloadCoordinator(executor,
                new ReloadCoordinator.SnapshotLoader() {
                    @Override
                    public RuleSnapshot load() throws Exception {
                        int call = calls.incrementAndGet();
                        if (call == 2) {
                            enteredSecond.countDown();
                            assertTrue(releaseSecond.await(5, TimeUnit.SECONDS));
                            return snapshot(2);
                        }
                        if (call == 3) {
                            return snapshot(4);
                        }
                        return snapshot(1);
                    }
                },
                snapshot -> true,
                new ReloadCoordinator.Listener() {
                    @Override
                    public void onApplied(RuleSnapshot snapshot) {
                        appliedRevisions.add(snapshot.getRevision());
                        if (snapshot.getRevision() == 4) {
                            appliedFour.countDown();
                        }
                    }

                    @Override
                    public void onFailed(long requestedRevision, Exception error,
                                         RuleSnapshot retained) {
                    }
                });
        try {
            coordinator.startSession(1L, 1L);
            awaitApplied(appliedRevisions, 1L);
            coordinator.requestReload(2L);
            await(enteredSecond);
            coordinator.requestReload(3L);
            coordinator.requestReload(4L);
            releaseSecond.countDown();
            await(appliedFour);
            assertEquals(2, appliedRevisions.size());
            assertEquals(1L, (long) appliedRevisions.get(0));
            assertEquals(4L, (long) appliedRevisions.get(1));
            assertEquals(4L, coordinator.getAppliedRevision());
        } finally {
            coordinator.close();
            executor.shutdownNow();
        }
    }

    private static void awaitApplied(List<Long> applied, long revision) throws Exception {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            if (applied.contains(revision)) {
                return;
            }
            Thread.sleep(5);
        }
        throw new AssertionError("revision " + revision + " was not applied: " + applied);
    }
}
