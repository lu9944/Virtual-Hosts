package com.github.xfalcon.vhosts.vservice;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import com.github.xfalcon.vhosts.core.RuntimeMetrics;
import com.github.xfalcon.vhosts.util.LogUtils;

import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.util.concurrent.BlockingQueue;

/**
 * Dedicated TUN reader. The TUN file descriptor can be non-blocking on some
 * devices (read() returns 0 or EAGAIN when idle), so poll for readability
 * before reading instead of busy-spinning on empty reads. Each buffer has a
 * single owner and is released on every drop/error path.
 */
public final class TunReader implements Runnable {
    private static final String TAG = "TunReader";
    private static final int POLL_TIMEOUT_MS = 1000;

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
        StructPollfd[] pollFds = new StructPollfd[]{new StructPollfd()};
        pollFds[0].fd = descriptor;
        pollFds[0].events = (short) OsConstants.POLLIN;
        try {
            while (!Thread.currentThread().isInterrupted()) {
                pollFds[0].revents = 0;
                int ready;
                try {
                    ready = Os.poll(pollFds, POLL_TIMEOUT_MS);
                } catch (ErrnoException e) {
                    if (e.errno == OsConstants.EINTR) {
                        continue;
                    }
                    if (!Thread.currentThread().isInterrupted()) {
                        metrics.increment("tun_poll_errors");
                    }
                    break;
                }
                if (ready <= 0) {
                    // Timeout: lets the worker notice interruption/closure.
                    continue;
                }
                int revents = pollFds[0].revents;
                if ((revents & OsConstants.POLLIN) == 0) {
                    if ((revents & (OsConstants.POLLERR | OsConstants.POLLHUP
                            | OsConstants.POLLNVAL)) != 0) {
                        if (!Thread.currentThread().isInterrupted()) {
                            metrics.increment("tun_read_errors");
                        }
                        break;
                    }
                    continue;
                }
                ByteBuffer buffer = ByteBufferPool.acquire();
                int read;
                try {
                    read = Os.read(descriptor, buffer);
                } catch (ErrnoException e) {
                    ByteBufferPool.release(buffer);
                    if (e.errno == OsConstants.EINTR || e.errno == OsConstants.EAGAIN) {
                        metrics.increment("tun_empty_reads");
                        continue;
                    }
                    if (!Thread.currentThread().isInterrupted()) {
                        metrics.increment("tun_read_errors");
                    }
                    break;
                } catch (InterruptedIOException e) {
                    ByteBufferPool.release(buffer);
                    Thread.currentThread().interrupt();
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
                buffer.limit(read);
                buffer.position(0);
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
            } catch (Exception ignored) {
                // Ignore: the interface may already be closed by the session.
            }
            LogUtils.i(TAG, "Stopped");
        }
    }
}
