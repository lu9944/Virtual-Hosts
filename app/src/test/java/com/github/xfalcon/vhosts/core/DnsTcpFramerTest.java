package com.github.xfalcon.vhosts.core;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class DnsTcpFramerTest {
    @Test
    public void framesAndReassemblesSplitAndCoalescedStreams() throws Exception {
        byte[] first = new byte[]{1, 2, 3, 4};
        byte[] second = new byte[]{5, 6, 7};
        byte[] f1 = DnsTcpFramer.frame(first);
        byte[] f2 = DnsTcpFramer.frame(second);
        byte[] combined = new byte[f1.length + f2.length];
        System.arraycopy(f1, 0, combined, 0, f1.length);
        System.arraycopy(f2, 0, combined, f1.length, f2.length);

        DnsTcpFramer framer = new DnsTcpFramer();
        List<byte[]> frames = framer.append(Arrays.copyOfRange(combined, 0, 1));
        assertTrue(frames.isEmpty());
        frames = framer.append(Arrays.copyOfRange(combined, 1, f1.length + 1));
        assertEquals(1, frames.size());
        assertArrayEquals(first, frames.get(0));
        frames = framer.append(Arrays.copyOfRange(combined, f1.length + 1, combined.length));
        assertEquals(1, frames.size());
        assertArrayEquals(second, frames.get(0));
        assertEquals(0, framer.bufferedBytes());
    }

    @Test
    public void rejectsZeroLengthAndOversizedFrames() throws Exception {
        DnsTcpFramer framer = new DnsTcpFramer();
        try {
            framer.append(new byte[]{0, 0});
            fail("zero frame accepted");
        } catch (DnsFormatException expected) {
            // Expected.
        }
        try {
            DnsTcpFramer.frame(new byte[0]);
            fail("empty payload accepted");
        } catch (DnsFormatException expected) {
            // Expected.
        }
        try {
            DnsTcpFramer.frame(new byte[DnsTcpFramer.MAX_FRAME_SIZE + 1]);
            fail("oversized payload accepted");
        } catch (DnsFormatException expected) {
            // Expected.
        }
    }

    @Test
    public void enforcesBoundedBuffer() throws Exception {
        DnsTcpFramer framer = new DnsTcpFramer();
        byte[] huge = new byte[DnsTcpFramer.MAX_BUFFER_SIZE + 1];
        huge[0] = (byte) 0xFF;
        huge[1] = (byte) 0xFF;
        try {
            framer.append(huge);
            fail("buffer limit not enforced");
        } catch (DnsFormatException expected) {
            // Expected.
        }
    }
}
