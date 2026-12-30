package com.github.xfalcon.vhosts.vservice;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import com.github.xfalcon.vhosts.core.RuntimeMetrics;
import com.github.xfalcon.vhosts.util.LogUtils;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.util.concurrent.BlockingQueue;

/**
 * Dedicated TUN writer. It wakes as soon as a response is queued, so a single
 * query's final answer is written without waiting for another query. The TUN
 * descriptor can be non-blocking, so transient EAGAIN writes wait for POLLOUT
 * instead of terminating the worker or busy-spinning.
 */
public final class TunWriter implements Runnable {
    private static final String TAG = "TunWriter";
    private static final int POLL_TIMEOUT_MS = 1000;

    private final FileDescriptor descriptor;
    private final BlockingQueue<ByteBuffer> outputQueue;
    private final RuntimeMetrics metrics;

    public TunWriter(FileDescriptor descriptor, BlockingQueue<ByteBuffer> outputQueue,
                     RuntimeMetrics metrics) {
        this.descriptor = descriptor;
        this.outputQueue = outputQueue;
        this.metrics = metrics;
    }

    @Override
    public void run() {
        LogUtils.i(TAG, "Started");
        FileOutputStream output = new FileOutputStream(descriptor);
        StructPollfd[] pollFds = new StructPollfd[]{new StructPollfd()};
        pollFds[0].fd = descriptor;
        pollFds[0].events = (short) OsConstants.POLLOUT;
        try {
            while (!Thread.currentThread().isInterrupted()) {
                ByteBuffer buffer;
                try {
                    buffer = outputQueue.take();
                } catch (InterruptedException e) {
                    break;
                }
                if (buffer == null) {
                    continue;
                }
                boolean failed = false;
                try {
                    buffer.flip();
                    if (!buffer.hasRemaining()) {
                        continue;
                    }
                    int remaining = buffer.remaining();
                    while (!Thread.currentThread().isInterrupted()) {
                        int position = buffer.position();
                        int written;
                        try {
                            written = Os.write(descriptor, buffer);
                        } catch (ErrnoException e) {
                            if (e.errno == OsConstants.EINTR) {
                                continue;
                            }
                            if (e.errno == OsConstants.EAGAIN) {
                                metrics.increment("tun_write_retries");
                                if (!awaitWritable(pollFds)) {
                                    failed = true;
                                    break;
                                }
                                continue;
                            }
                            metrics.increment("tun_write_errors");
                            failed = true;
                            break;
                        } catch (InterruptedIOException e) {
                            Thread.currentThread().interrupt();
                            failed = true;
                            break;
                        }
                        if (written > 0 && buffer.position() == position) {
                            buffer.position(position + written);
                        }
                        if (written == 0) {
                            if (!awaitWritable(pollFds)) {
                                failed = true;
                                break;
                            }
                            continue;
                        }
                        if (written < remaining) {
                            // TUN writes are packet-oriented; a partial packet
                            // cannot be completed without corrupting framing.
                            metrics.increment("tun_write_errors");
                            failed = true;
                            break;
                        }
                        remaining = buffer.remaining();
                        if (remaining == 0) {
                            break;
                        }
                    }
                    if (!failed && !Thread.currentThread().isInterrupted()) {
                        metrics.increment("tun_written_packets");
                    }
                } finally {
                    ByteBufferPool.release(buffer);
                }
                if (failed || Thread.currentThread().isInterrupted()) {
                    break;
                }
            }
        } finally {
            try {
                output.close();
            } catch (Exception ignored) {
                // Ignore: the interface may already be closed by the session.
            }
            LogUtils.i(TAG, "Stopped");
        }
    }

    private static boolean awaitWritable(StructPollfd[] pollFds) {
        pollFds[0].revents = 0;
        try {
            int ready = Os.poll(pollFds, POLL_TIMEOUT_MS);
            if (ready < 0) {
                return false;
            }
            int revents = pollFds[0].revents;
            return (revents & (OsConstants.POLLERR | OsConstants.POLLHUP
                    | OsConstants.POLLNVAL)) == 0;
        } catch (ErrnoException e) {
            return e.errno == OsConstants.EINTR;
        }
    }
}
