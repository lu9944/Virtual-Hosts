package com.github.xfalcon.vhosts.vservice;

import com.github.xfalcon.vhosts.core.RuntimeMetrics;
import com.github.xfalcon.vhosts.util.LogUtils;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.concurrent.BlockingQueue;

/**
 * Dedicated blocking TUN writer. It wakes as soon as a response is queued, so
 * a single query's final answer is written without waiting for another query.
 */
public final class TunWriter implements Runnable {
    private static final String TAG = "TunWriter";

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
        FileChannel channel = output.getChannel();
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
                try {
                    buffer.flip();
                    while (buffer.hasRemaining()) {
                        channel.write(buffer);
                    }
                    metrics.increment("tun_written_packets");
                } catch (IOException e) {
                    metrics.increment("tun_write_errors");
                    break;
                } finally {
                    ByteBufferPool.release(buffer);
                }
            }
        } finally {
            try {
                output.close();
            } catch (IOException ignored) {
                // Ignore.
            }
            LogUtils.i(TAG, "Stopped");
        }
    }
}
