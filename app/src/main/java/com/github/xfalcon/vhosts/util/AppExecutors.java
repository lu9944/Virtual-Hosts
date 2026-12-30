package com.github.xfalcon.vhosts.util;

import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/** Shared background executors so SQLite and network work never run on the UI thread. */
public final class AppExecutors {
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(
            namedFactory("vhosts-db"));
    private static final ExecutorService NETWORK = Executors.newFixedThreadPool(4,
            namedFactory("vhosts-net"));
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private AppExecutors() {
    }

    public static ExecutorService io() {
        return IO;
    }

    public static ExecutorService network() {
        return NETWORK;
    }

    public static Handler main() {
        return MAIN;
    }

    private static ThreadFactory namedFactory(final String prefix) {
        return new ThreadFactory() {
            private int count;

            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, prefix + "-" + (++count));
                thread.setDaemon(true);
                return thread;
            }
        };
    }
}
