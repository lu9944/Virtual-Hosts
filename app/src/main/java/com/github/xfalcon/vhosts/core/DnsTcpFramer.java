package com.github.xfalcon.vhosts.core;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * RFC 1035 / RFC 7766 two-byte big-endian length framing for DNS over TCP.
 * Handles arbitrary fragmentation and coalescing of frames in a byte stream.
 */
public final class DnsTcpFramer {
    public static final int MAX_FRAME_SIZE = 65535;
    public static final int MAX_BUFFER_SIZE = 131072;

    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

    public static byte[] frame(byte[] payload) throws DnsFormatException {
        if (payload == null || payload.length == 0 || payload.length > MAX_FRAME_SIZE) {
            throw new DnsFormatException("Invalid DNS TCP frame length");
        }
        byte[] framed = new byte[payload.length + 2];
        framed[0] = (byte) ((payload.length >>> 8) & 0xFF);
        framed[1] = (byte) (payload.length & 0xFF);
        System.arraycopy(payload, 0, framed, 2, payload.length);
        return framed;
    }

    public List<byte[]> append(byte[] data) throws DnsFormatException {
        if (data == null) {
            return new ArrayList<>();
        }
        return append(data, 0, data.length);
    }

    public List<byte[]> append(byte[] data, int offset, int length) throws DnsFormatException {
        List<byte[]> frames = new ArrayList<>();
        if (data == null || length <= 0) {
            return frames;
        }
        if (offset < 0 || length < 0 || offset + length > data.length) {
            throw new DnsFormatException("Invalid buffer range");
        }
        if (buffer.size() + length > MAX_BUFFER_SIZE) {
            throw new DnsFormatException("DNS TCP buffer limit exceeded");
        }
        buffer.write(data, offset, length);
        byte[] all = buffer.toByteArray();
        int pos = 0;
        while (all.length - pos >= 2) {
            int frameLength = ((all[pos] & 0xFF) << 8) | (all[pos + 1] & 0xFF);
            if (frameLength == 0) {
                throw new DnsFormatException("Zero-length DNS TCP frame");
            }
            if (all.length - pos - 2 < frameLength) {
                break;
            }
            byte[] frame = new byte[frameLength];
            System.arraycopy(all, pos + 2, frame, 0, frameLength);
            frames.add(frame);
            pos += 2 + frameLength;
        }
        buffer.reset();
        if (pos < all.length) {
            buffer.write(all, pos, all.length - pos);
        }
        return frames;
    }

    public int bufferedBytes() {
        return buffer.size();
    }

    public void reset() {
        buffer.reset();
    }
}
