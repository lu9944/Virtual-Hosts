package com.github.xfalcon.vhosts.vservice;

import com.github.xfalcon.vhosts.core.RuntimeMetrics;
import com.github.xfalcon.vhosts.util.LogUtils;

import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.concurrent.BlockingQueue;

/**
 * Dedicated blocking TUN reader. It never polls with sleeps; each buffer has a
 * single owner and is released on every drop/error path.
 */
public final class TunReader implements Runnable {
    private static final String TAG = "TunReader";

    private final FileDescriptor descriptor;
    private final BlockingQueue<Packet> udpQueue;
    private final BlockingQueue<Packet> tcpQueue;
    private final RuntimeMetrics metrics;

    public TunReader(FileDescriptor descriptor, BlockingQueue<Packet> udpQueue,
                     BlockingQueue<Packet> tcpQueue, RuntimeMetrics metrics) {
        this.descriptor = descriptor;
        this.udpQueue = udpQueue;
        this.tcpQueue = tcpQueue;
        this.metrics = metrics;
    }

    @Override
    public void run() {
        LogUtils.i(TAG, "Started");
        FileInputStream input = new FileInputStream(descriptor);
        FileChannel channel = input.getChannel();
        try {
            while (!Thread.currentThread().isInterrupted()) {
                ByteBuffer buffer = ByteBufferPool.acquire();
                int read;
                try {
                    read = channel.read(buffer);
                } catch (IOException e) {
                    if (!Thread.currentThread().isInterrupted()) {
                        metrics.increment("tun_read_errors");
                    }
                    ByteBufferPool.release(buffer);
                    break;
                }
                if (read < 0) {
                    ByteBufferPool.release(buffer);
                    break;
                }
                if (read == 0) {
                    ByteBufferPool.release(buffer);
                    metrics.increment("tun_empty_reads");
                    continue;
                }
                buffer.flip();
                Packet packet;
                try {
                    packet = new Packet(buffer);
                } catch (Exception e) {
                    metrics.increment("tun_invalid_packets");
                    ByteBufferPool.release(buffer);
                    continue;
                }
                if (packet.isUDP()) {
                    metrics.increment("tun_udp_packets");
                    if (!QueueUtils.offer(udpQueue, packet, metrics,
                            "device_to_network_udp", 0)) {
                        ByteBufferPool.release(packet.backingBuffer);
                        packet.backingBuffer = null;
                    }
                } else if (packet.isTCP()) {
                    metrics.increment("tun_tcp_packets");
                    if (!QueueUtils.offer(tcpQueue, packet, metrics,
                            "device_to_network_tcp", 250)) {
                        // TCP will not silently lose a middle segment; the packet
                        // is counted as an explicit overload failure. Connection
                        // level recovery closes stalled sessions by timeout.
                        metrics.increment("tcp_overload_drops");
                        if (packet.backingBuffer != null) {
                            ByteBufferPool.release(packet.backingBuffer);
                            packet.backingBuffer = null;
                        }
                    }
                } else {
                    metrics.increment("tun_unknown_packets");
                    if (packet.backingBuffer != null) {
                        ByteBufferPool.release(packet.backingBuffer);
                        packet.backingBuffer = null;
                    }
                }
            }
        } finally {
            try {
                input.close();
            } catch (IOException ignored) {
                // Ignore.
            }
            LogUtils.i(TAG, "Stopped");
        }
    }
}
