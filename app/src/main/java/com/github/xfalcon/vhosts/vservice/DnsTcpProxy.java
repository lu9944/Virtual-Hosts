package com.github.xfalcon.vhosts.vservice;

import com.github.xfalcon.vhosts.core.DnsFormatException;
import com.github.xfalcon.vhosts.core.DnsQueryProcessor;
import com.github.xfalcon.vhosts.core.DnsTcpFramer;
import com.github.xfalcon.vhosts.core.RuntimeMetrics;
import com.github.xfalcon.vhosts.util.LogUtils;

import java.nio.ByteBuffer;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.BlockingQueue;

/**
 * Minimal application-level TCP DNS handler for port 53. Reassembles TCP byte
 * streams with {@link DnsTcpFramer}, applies the same decision pipeline as UDP
 * and wraps responses as TCP segments. Keeps bounded per-connection state.
 */
public final class DnsTcpProxy {
    private static final int MAX_SESSIONS = 64;

    private static final class Session {
        final String key;
        final Packet referencePacket;
        final DnsTcpFramer framer = new DnsTcpFramer();
        long serverSeq;
        long clientNextSeq;

        Session(String key, Packet referencePacket, long serverSeq, long clientNextSeq) {
            this.key = key;
            this.referencePacket = referencePacket;
            this.serverSeq = serverSeq;
            this.clientNextSeq = clientNextSeq;
        }
    }

    private final LinkedHashMap<String, Session> sessions =
            new LinkedHashMap<>(16, 0.75f, true);
    private final Random random = new Random();

    /**
     * Handles a packet destined for TCP/53. Returns true when the packet was
     * consumed by the DNS TCP proxy (the caller must not pass it to TCB).
     */
    public synchronized boolean handle(Packet packet, DnsEngine engine,
                                       BlockingQueue<ByteBuffer> outputQueue,
                                       RuntimeMetrics metrics) {
        if (packet == null || packet.tcpHeader == null) {
            return false;
        }
        if (packet.tcpHeader.destinationPort != 53) {
            return false;
        }
        String key = packet.ipHeader.destinationAddress.getHostAddress() + ":"
                + packet.tcpHeader.destinationPort + ":" + packet.tcpHeader.sourcePort;
        if (packet.tcpHeader.isSYN() && !packet.tcpHeader.isACK()) {
            return handleSyn(packet, key, engine, outputQueue, metrics);
        }
        Session session = sessions.get(key);
        if (session == null) {
            sendReset(packet, outputQueue, metrics);
            metrics.increment("dns_tcp_unmatched");
            return true;
        }
        if (packet.tcpHeader.isRST()) {
            releasePacket(packet);
            removeSession(key);
            return true;
        }
        if (packet.tcpHeader.isFIN()) {
            long seq = session.serverSeq;
            session.serverSeq = (session.serverSeq + 1) & 0xFFFFFFFFL;
            ByteBuffer response = buildSegment(session.referencePacket,
                    (byte) (Packet.TCPHeader.FIN | Packet.TCPHeader.ACK),
                    seq, session.clientNextSeq, new byte[0]);
            enqueue(response, outputQueue, metrics);
            releasePacket(packet);
            removeSession(key);
            return true;
        }
        // Data/ACK: extract payload before releasing the incoming buffer.
        ByteBuffer incoming = packet.backingBuffer;
        byte[] payload = new byte[0];
        if (incoming != null) {
            int length = incoming.remaining();
            if (length > 0) {
                payload = new byte[length];
                incoming.get(payload);
            }
            ByteBufferPool.release(incoming);
            packet.backingBuffer = null;
        }
        long clientSeq = packet.tcpHeader.sequenceNumber;
        session.clientNextSeq = (clientSeq + payload.length) & 0xFFFFFFFFL;
        if (payload.length == 0) {
            return true;
        }
        List<byte[]> frames;
        try {
            frames = session.framer.append(payload);
        } catch (DnsFormatException e) {
            metrics.increment("dns_tcp_invalid_frame");
            sendRstForSession(session, outputQueue, metrics);
            removeSession(key);
            return true;
        }
        boolean sentResponse = false;
        for (byte[] frame : frames) {
            DnsQueryProcessor.Result result = engine.process(frame,
                    DnsQueryProcessor.Transport.TCP);
            if (result.shouldDrop() || result.wire == null || result.wire.length == 0) {
                continue;
            }
            try {
                byte[] framed = DnsTcpFramer.frame(result.wire);
                long seq = session.serverSeq;
                session.serverSeq = (session.serverSeq + framed.length) & 0xFFFFFFFFL;
                ByteBuffer response = buildSegment(session.referencePacket,
                        (byte) (Packet.TCPHeader.PSH | Packet.TCPHeader.ACK),
                        seq, session.clientNextSeq, framed);
                if (!enqueue(response, outputQueue, metrics)) {
                    removeSession(key);
                    return true;
                }
                sentResponse = true;
            } catch (DnsFormatException e) {
                metrics.increment("dns_tcp_encode_error");
            }
        }
        if (!sentResponse) {
            ByteBuffer ack = buildSegment(session.referencePacket,
                    (byte) Packet.TCPHeader.ACK, session.serverSeq,
                    session.clientNextSeq, new byte[0]);
            enqueue(ack, outputQueue, metrics);
        }
        return true;
    }

    private boolean handleSyn(Packet packet, String key, DnsEngine engine,
                              BlockingQueue<ByteBuffer> outputQueue,
                              RuntimeMetrics metrics) {
        ByteBuffer incoming = packet.backingBuffer;
        packet.backingBuffer = null;
        if (incoming != null) {
            ByteBufferPool.release(incoming);
        }
        removeSession(key);
        packet.swapSourceAndDestination();
        long initialSeq = random.nextInt() & 0xFFFFFFFFL;
        // Swapping addresses/ports does not alter TCP sequence numbers.
        long clientNextSeq = (packet.tcpHeader.sequenceNumber + 1) & 0xFFFFFFFFL;
        Session session = new Session(key, packet, (initialSeq + 1) & 0xFFFFFFFFL,
                clientNextSeq);
        sessions.put(key, session);
        while (sessions.size() > MAX_SESSIONS) {
            Iterator<Map.Entry<String, Session>> iterator = sessions.entrySet().iterator();
            if (iterator.hasNext()) {
                iterator.next();
                iterator.remove();
                metrics.increment("dns_tcp_session_evicted");
            }
        }
        ByteBuffer synAck = buildSegment(packet,
                (byte) (Packet.TCPHeader.SYN | Packet.TCPHeader.ACK),
                initialSeq, clientNextSeq, new byte[0]);
        if (!enqueue(synAck, outputQueue, metrics)) {
            removeSession(key);
        }
        return true;
    }

    private ByteBuffer buildSegment(Packet reference, byte flags, long seq, long ack,
                                    byte[] payload) {
        ByteBuffer buffer = ByteBufferPool.acquire();
        int payloadLength = payload == null ? 0 : payload.length;
        if (payloadLength > 0) {
            buffer.position(reference.IP_TRAN_SIZE);
            buffer.put(payload);
        }
        reference.updateTCPBuffer(buffer, flags, seq, ack, payloadLength);
        buffer.position(reference.IP_TRAN_SIZE + payloadLength);
        return buffer;
    }

    private boolean enqueue(ByteBuffer buffer, BlockingQueue<ByteBuffer> outputQueue,
                            RuntimeMetrics metrics) {
        if (QueueUtils.offer(outputQueue, buffer, metrics, "network_to_device_queue", 100)) {
            return true;
        }
        ByteBufferPool.release(buffer);
        return false;
    }

    private void sendReset(Packet packet, BlockingQueue<ByteBuffer> outputQueue,
                           RuntimeMetrics metrics) {
        ByteBuffer incoming = packet.backingBuffer;
        packet.backingBuffer = null;
        if (incoming != null) {
            ByteBufferPool.release(incoming);
        }
        packet.swapSourceAndDestination();
        ByteBuffer reset = buildSegment(packet, (byte) Packet.TCPHeader.RST, 0,
                packet.tcpHeader.sequenceNumber, new byte[0]);
        if (!enqueue(reset, outputQueue, metrics)) {
            metrics.increment("dns_tcp_reset_dropped");
        }
    }

    private void sendRstForSession(Session session, BlockingQueue<ByteBuffer> outputQueue,
                                   RuntimeMetrics metrics) {
        ByteBuffer reset = buildSegment(session.referencePacket,
                (byte) Packet.TCPHeader.RST, session.serverSeq,
                session.clientNextSeq, new byte[0]);
        if (!enqueue(reset, outputQueue, metrics)) {
            metrics.increment("dns_tcp_reset_dropped");
        }
    }

    private void releasePacket(Packet packet) {
        if (packet.backingBuffer != null) {
            ByteBufferPool.release(packet.backingBuffer);
            packet.backingBuffer = null;
        }
    }

    private void removeSession(String key) {
        Session removed = sessions.remove(key);
        if (removed != null) {
            removed.framer.reset();
        }
    }

    public synchronized void closeAll() {
        sessions.clear();
    }
}
