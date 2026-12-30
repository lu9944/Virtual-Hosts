package com.github.xfalcon.vhosts.network;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;

import com.github.xfalcon.vhosts.core.BackupCodec;
import com.github.xfalcon.vhosts.data.RuleRepository;
import com.github.xfalcon.vhosts.data.SubscriptionRecord;
import com.github.xfalcon.vhosts.data.VhostsSettings;

import java.util.List;
import java.util.concurrent.TimeUnit;

/** Coordinates subscription fetching, rollback and periodic scheduling. */
public final class SubscriptionManager {
    public static final int JOB_ID = 4201;
    public static final long PERIOD_MS = TimeUnit.HOURS.toMillis(12);

    public static final class RefreshOutcome {
        public final boolean success;
        public final boolean notModified;
        public final boolean changed;
        public final long revision;
        public final int added;
        public final int updated;
        public final int removed;
        public final int skippedConflicts;
        public final String message;

        RefreshOutcome(boolean success, boolean notModified, boolean changed, long revision,
                       int added, int updated, int removed, int skippedConflicts,
                       String message) {
            this.success = success;
            this.notModified = notModified;
            this.changed = changed;
            this.revision = revision;
            this.added = added;
            this.updated = updated;
            this.removed = removed;
            this.skippedConflicts = skippedConflicts;
            this.message = message == null ? "" : message;
        }

        public String summary() {
            if (!success) {
                return message;
            }
            if (notModified) {
                return "Not modified";
            }
            if (!changed) {
                return "No rule changes";
            }
            return "+" + added + " ~" + updated + " -" + removed
                    + (skippedConflicts > 0 ? " (" + skippedConflicts + " manual conflicts kept)" : "");
        }
    }

    private SubscriptionManager() {
    }

    public static RefreshOutcome refresh(Context context, long subscriptionId) {
        RuleRepository repository = RuleRepository.getInstance(context);
        SubscriptionRecord subscription = repository.findSubscription(subscriptionId);
        if (subscription == null) {
            return new RefreshOutcome(false, false, false, repository.getRevision(),
                    0, 0, 0, 0, "Subscription not found");
        }
        long now = System.currentTimeMillis();
        try {
            SubscriptionFetcher.FetchResult result = SubscriptionFetcher.fetch(
                    subscription.url, subscription.lastEtag, subscription.lastModified, now);
            if (result.notModified) {
                repository.markSubscriptionNotModified(subscriptionId, result.etag,
                        result.lastModified, now);
                return new RefreshOutcome(true, true, false, repository.getRevision(),
                        0, 0, 0, 0, "");
            }
            RuleRepository.SubscriptionApplyResult apply = repository.applySubscriptionFetch(
                    subscriptionId, result.rawPayload, result.etag, result.lastModified,
                    result.rules, now, false);
            return new RefreshOutcome(true, false, apply.changed, apply.revision,
                    apply.added, apply.updated, apply.removed, apply.skippedConflicts, "");
        } catch (Exception e) {
            String message = e.getMessage() == null ? e.getClass().getSimpleName()
                    : e.getMessage();
            repository.markSubscriptionAttempt(subscriptionId, now, message);
            return new RefreshOutcome(false, false, false, repository.getRevision(),
                    0, 0, 0, 0, message);
        }
    }

    public static RefreshOutcome rollback(Context context, long subscriptionId) {
        RuleRepository repository = RuleRepository.getInstance(context);
        SubscriptionRecord subscription = repository.findSubscription(subscriptionId);
        if (subscription == null) {
            return new RefreshOutcome(false, false, false, repository.getRevision(),
                    0, 0, 0, 0, "Subscription not found");
        }
        if (!subscription.hasPreviousVersion()) {
            return new RefreshOutcome(false, false, false, repository.getRevision(),
                    0, 0, 0, 0, "No previous version");
        }
        long now = System.currentTimeMillis();
        try {
            List<BackupCodec.BackupRule> rules = SubscriptionFetcher.parsePayload(
                    subscription.previousPayload, now);
            RuleRepository.SubscriptionApplyResult apply = repository.applySubscriptionFetch(
                    subscriptionId, subscription.previousPayload, null, null, rules,
                    now, true);
            return new RefreshOutcome(true, false, apply.changed, apply.revision,
                    apply.added, apply.updated, apply.removed, apply.skippedConflicts, "");
        } catch (Exception e) {
            String message = e.getMessage() == null ? e.getClass().getSimpleName()
                    : e.getMessage();
            repository.markSubscriptionAttempt(subscriptionId, now, message);
            return new RefreshOutcome(false, false, false, repository.getRevision(),
                    0, 0, 0, 0, message);
        }
    }

    public static void refreshAllEnabled(Context context) {
        RuleRepository repository = RuleRepository.getInstance(context);
        for (SubscriptionRecord subscription : repository.listSubscriptions()) {
            if (subscription.enabled) {
                refresh(context, subscription.id);
            }
        }
    }

    /**
     * Schedules or cancels the periodic worker. Call from a background thread.
     */
    public static void updateSchedule(Context context) {
        try {
            JobScheduler scheduler = (JobScheduler) context.getApplicationContext()
                    .getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (scheduler == null) {
                return;
            }
            boolean enabled = VhostsSettings.isPeriodicSubscriptionsEnabled(context);
            boolean hasEnabledSubscription = false;
            if (enabled) {
                for (SubscriptionRecord subscription :
                        RuleRepository.getInstance(context).listSubscriptions()) {
                    if (subscription.enabled) {
                        hasEnabledSubscription = true;
                        break;
                    }
                }
            }
            if (!enabled || !hasEnabledSubscription) {
                scheduler.cancel(JOB_ID);
                return;
            }
            JobInfo.Builder builder = new JobInfo.Builder(JOB_ID,
                    new ComponentName(context, SubscriptionJobService.class))
                    .setPeriodic(PERIOD_MS)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true);
            scheduler.schedule(builder.build());
        } catch (RuntimeException ignored) {
            // JobScheduler may be unavailable in restricted test environments.
        }
    }
}
