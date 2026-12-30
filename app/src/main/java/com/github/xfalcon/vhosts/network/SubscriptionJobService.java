package com.github.xfalcon.vhosts.network;

import android.app.job.JobParameters;
import android.app.job.JobService;

import com.github.xfalcon.vhosts.util.AppExecutors;

/** Periodic background subscription refresh with network constraint. */
public class SubscriptionJobService extends JobService {
    @Override
    public boolean onStartJob(final JobParameters params) {
        AppExecutors.io().execute(() -> {
            try {
                SubscriptionManager.refreshAllEnabled(getApplicationContext());
            } finally {
                jobFinished(params, false);
            }
        });
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }
}
