package com.github.xfalcon.vhosts.vservice;

import com.github.xfalcon.vhosts.core.DnsQueryProcessor;
import com.github.xfalcon.vhosts.util.LogUtils;

import java.nio.ByteBuffer;

/** Applies the shared DNS decision pipeline to a UDP/53 packet. */
public final class DnsUdpHandler {
    private DnsUdpHandler() {
    }

    /**
     * Returns the response buffer (the packet's own backing buffer with swapped
     * headers and payload), or null when the packet should be dropped.
     */
    public static ByteBuffer handle(Packet packet, DnsEngine engine) {
        if (packet == null || packet.udpHeader == null || packet.backingBuffer == null) {
            return null;
        }
        if (packet.udpHeader.destinationPort != 53) {
            return null;
        }
        ByteBuffer backing = packet.backingBuffer;
        int payloadStart = backing.position();
        int length = backing.remaining();
        if (length <= 0) {
            release(packet);
            engine.getMetrics().increment("dns_empty_udp");
            return null;
        }
        byte[] query = new byte[length];
        backing.get(query);
        DnsQueryProcessor.Result result = engine.process(query,
                DnsQueryProcessor.Transport.UDP);
        if (result.shouldDrop() || result.wire == null || result.wire.length == 0) {
            release(packet);
            return null;
        }
        byte[] response = result.wire;
        if (response.length > backing.capacity() - packet.IP_TRAN_SIZE) {
            engine.getMetrics().increment("dns_udp_response_too_large");
            release(packet);
            return null;
        }
        backing.clear();
        backing.position(packet.IP_TRAN_SIZE);
        backing.put(response);
        int end = backing.position();
        backing.limit(end);
        packet.swapSourceAndDestination();
        try {
            packet.updateUDPBuffer(backing, response.length);
            backing.position(end);
            engine.getMetrics().increment("dns_udp_responses");
            return backing;
        } catch (RuntimeException e) {
            LogUtils.w("DnsUdpHandler", "failed to encode UDP response");
            release(packet);
            return null;
        }
    }

    private static void release(Packet packet) {
        if (packet != null && packet.backingBuffer != null) {
            ByteBufferPool.release(packet.backingBuffer);
            packet.backingBuffer = null;
        }
    }
}
