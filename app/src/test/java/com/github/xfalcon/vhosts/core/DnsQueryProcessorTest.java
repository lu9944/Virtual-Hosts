package com.github.xfalcon.vhosts.core;

import org.junit.Test;
import org.xbill.DNS.AAAARecord;
import org.xbill.DNS.ARecord;
import org.xbill.DNS.DClass;
import org.xbill.DNS.Flags;
import org.xbill.DNS.Message;
import org.xbill.DNS.Name;
import org.xbill.DNS.Rcode;
import org.xbill.DNS.Record;
import org.xbill.DNS.Section;
import org.xbill.DNS.Type;

import java.net.InetAddress;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class DnsQueryProcessorTest {
    private static byte[] query(String name, int type, boolean edns) throws Exception {
        Message message = new Message(0x1234);
        message.getHeader().setFlag(Flags.RD);
        message.addRecord(Record.newRecord(Name.fromString(name.endsWith(".") ? name : name + "."), type, DClass.IN),
                Section.QUESTION);
        if (edns) {
            message.addRecord(new org.xbill.DNS.OPTRecord(1232, 0, 0), Section.ADDITIONAL);
        }
        return message.toWire();
    }

    private static com.github.xfalcon.vhosts.core.DnsQueryProcessor.Upstream fakeUpstream(
            final AtomicInteger calls, final int ttl) {
        return new DnsQueryProcessor.Upstream() {
            @Override
            public byte[] resolve(byte[] rawQuery, DnsWireCodec.ParsedQuery parsed, boolean tcp)
                    throws Exception {
                calls.incrementAndGet();
                Message response = new Message(parsed.id);
                response.getHeader().setFlag(Flags.QR);
                response.getHeader().setFlag(Flags.RD);
                response.addRecord(Record.newRecord(
                                Name.fromString(parsed.name + "."), parsed.type, parsed.dclass),
                        Section.QUESTION);
                if (parsed.type == Type.A) {
                    response.addRecord(new ARecord(
                            Name.fromString(parsed.name + "."), DClass.IN, ttl,
                            InetAddress.getByName("203.0.113.9")), Section.ANSWER);
                } else if (parsed.type == Type.AAAA) {
                    response.addRecord(new AAAARecord(
                            Name.fromString(parsed.name + "."), DClass.IN, ttl,
                            InetAddress.getByName("2001:db8::99")), Section.ANSWER);
                }
                return response.toWire();
            }
        };
    }

    private static RuleSnapshot snapshot(boolean includeRule6) {
        return RuleResolverTest.snapshot(includeRule6);
    }

    @Test
    public void t01toT14UdpAndTcpProduceSameDecisionsAndUpstreamCounts() throws Exception {
        int[][] cases = {
                // query name, type, rule id, outcome ordinal (0 answer,1 forward,2 nodata), upstream expected
                {0, 1, 1, 0, 0},
                {1, 1, 1, 0, 0},
                {2, 1, 2, 0, 0},
                {3, 1, 3, 0, 0},
                {4, 28, 3, 0, 0},
                {5, 1, 2, 0, 0},
                {6, 1, -1, 1, 1},
                {7, 28, 2, 1, 1},
                {8, 28, 4, 2, 0},
                {9, 65, 4, 2, 0},
                {10, 64, 4, 2, 0},
                {11, 1, 4, 0, 0},
                {12, 1, 6, 0, 0},
                {13, 1, 2, 0, 0}
        };
        String[] names = {
                "example.test", "lab.example.test", "a.b.lab.example.test",
                "NAS.LAB.Example.Test.", "nas.lab.example.test", "off.lab.example.test",
                "otherexample.test", "a.lab.example.test", "git.lab.example.test",
                "git.lab.example.test", "git.lab.example.test", "git.lab.example.test",
                "lab.example.test", "a.lab.example.test"
        };
        int[] types = {1, 1, 1, 1, 28, 1, 1, 28, 28, 65, 64, 1, 1, 1};

        for (int i = 0; i < cases.length; i++) {
            boolean include6 = i >= 12;
            for (DnsQueryProcessor.Transport transport : DnsQueryProcessor.Transport.values()) {
                AtomicInteger calls = new AtomicInteger();
                byte[] q = query(names[i], types[i], false);
                DnsQueryProcessor.Result result = DnsQueryProcessor.process(
                        q, snapshot(include6), transport, fakeUpstream(calls, 30));
                assertFalse("case " + (i + 1) + " should not drop", result.shouldDrop());
                assertNotNull(result.decision);
                RuleResolver.Outcome expectedOutcome = cases[i][3] == 0
                        ? RuleResolver.Outcome.ANSWER
                        : cases[i][3] == 1 ? RuleResolver.Outcome.FORWARD
                        : RuleResolver.Outcome.LOCAL_NODATA;
                assertEquals("case " + (i + 1) + " " + transport,
                        expectedOutcome, result.decision.getOutcome());
                assertEquals("case " + (i + 1), cases[i][4], calls.get());
                if (cases[i][2] >= 0) {
                    assertEquals("case " + (i + 1), cases[i][2], result.decision.targetRuleId());
                }
                Message response = new Message(result.wire);
                assertEquals(Rcode.NOERROR, response.getRcode());
                Record question = response.getQuestion();
                assertNotNull(question);
                assertEquals(types[i], question.getType());
                if (expectedOutcome == RuleResolver.Outcome.ANSWER) {
                    assertEquals(60, response.getSectionArray(Section.ANSWER)[0].getTTL());
                    if (types[i] == 1) {
                        assertEquals(normalizedTypeCount(response, Section.ANSWER, Type.A),
                                cases[i][0] == 3 || cases[i][0] == 4 ? 2 : 1);
                    } else {
                        assertEquals(1, response.getSectionArray(Section.ANSWER).length);
                    }
                } else if (expectedOutcome == RuleResolver.Outcome.LOCAL_NODATA) {
                    assertEquals(0, response.getSectionArray(Section.ANSWER).length);
                } else {
                    // Forwarded fake answer with TTL 30 is passed through unchanged.
                    assertEquals(30, response.getSectionArray(Section.ANSWER)[0].getTTL());
                }
                assertFalse(response.getHeader().getFlag(Flags.AD));
            }
        }
    }

    private static int normalizedTypeCount(Message message, int section, int type) {
        int count = 0;
        for (Record record : message.getSectionArray(section)) {
            if (record.getType() == type) {
                count++;
            }
        }
        return count;
    }

    @Test
    public void t04ReturnsTwoAddressesInOrder() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        byte[] q = query("nas.lab.example.test", Type.A, false);
        DnsQueryProcessor.Result result = DnsQueryProcessor.process(
                q, snapshot(false), DnsQueryProcessor.Transport.UDP, fakeUpstream(calls, 30));
        Message message = new Message(result.wire);
        Record[] answers = message.getSectionArray(Section.ANSWER);
        assertEquals(2, answers.length);
        assertEquals("192.0.2.10", ((ARecord) answers[0]).getAddress().getHostAddress());
        assertEquals("192.0.2.11", ((ARecord) answers[1]).getAddress().getHostAddress());
        assertEquals(60, answers[0].getTTL());
        assertEquals(60, answers[1].getTTL());
        assertEquals(0, calls.get());
    }

    @Test
    public void malformedQueryGetsFormerrWhenHeaderPresent() {
        byte[] bad = new byte[12];
        bad[0] = 0x12;
        bad[1] = 0x34;
        bad[2] = 0x01; // RD
        ResultHolder holder = new ResultHolder();
        DnsQueryProcessor.Result result = DnsQueryProcessor.process(bad, snapshot(false),
                DnsQueryProcessor.Transport.UDP, fakeUpstream(new AtomicInteger(), 30));
        assertTrue(result.malformed);
        assertNotNull(result.wire);
        assertEquals(Rcode.FORMERR, DnsWireCodec.responseRcode(result.wire));
        assertTrue(result.wire.length >= 12);
        assertEquals(0x12, result.wire[0] & 0xFF);
        assertEquals(0x34, result.wire[1] & 0xFF);
        // Too short packet cannot be answered safely and should drop.
        DnsQueryProcessor.Result shortResult = DnsQueryProcessor.process(new byte[4],
                snapshot(false), DnsQueryProcessor.Transport.UDP, fakeUpstream(new AtomicInteger(), 30));
        assertTrue(shortResult.shouldDrop());
        holder.unused();
    }

    private static final class ResultHolder {
        void unused() {
        }
    }

    @Test
    public void upstreamFailureReturnsServfailWithoutPublicFallback() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        DnsQueryProcessor.Upstream failing = new DnsQueryProcessor.Upstream() {
            @Override
            public byte[] resolve(byte[] rawQuery, DnsWireCodec.ParsedQuery parsed, boolean tcp)
                    throws Exception {
                calls.incrementAndGet();
                throw new java.io.IOException("timeout");
            }
        };
        byte[] q = query("otherexample.test", Type.A, false);
        DnsQueryProcessor.Result result = DnsQueryProcessor.process(q, snapshot(false),
                DnsQueryProcessor.Transport.UDP, failing);
        assertEquals(1, calls.get());
        Message response = new Message(result.wire);
        assertEquals(Rcode.SERVFAIL, response.getRcode());
        assertEquals(0, response.getSectionArray(Section.ANSWER).length);
        assertEquals(0, RuleResolver.resolve(snapshot(false), "otherexample.test", Type.A)
                .getAddresses().size());
    }

    @Test
    public void largeLocalAnswerTruncatesUdpButNotTcp() throws Exception {
        java.util.List<com.github.xfalcon.vhosts.data.RuleAddress> addresses =
                new java.util.ArrayList<>();
        for (int i = 1; i <= 80; i++) {
            addresses.add(new com.github.xfalcon.vhosts.data.RuleAddress(
                    "A", "192.0.2." + i));
        }
        com.github.xfalcon.vhosts.data.HostRule bigRule =
                new com.github.xfalcon.vhosts.data.HostRule(9L, 1L, "big.test",
                        com.github.xfalcon.vhosts.data.RuleKind.EXACT, true, 60,
                        com.github.xfalcon.vhosts.data.MissingPolicy.FORWARD,
                        1L, 1L, addresses);
        RuleSnapshot bigSnapshot = RuleSnapshot.fromRules(1L, 1L,
                java.util.Collections.singletonList(bigRule));
        byte[] q = query("big.test", Type.A, true);
        DnsQueryProcessor.Result udp = DnsQueryProcessor.process(q, bigSnapshot,
                DnsQueryProcessor.Transport.UDP, null);
        assertTrue(udp.wire.length <= 1232);
        Message udpMessage = new Message(udp.wire);
        assertTrue(udpMessage.getHeader().getFlag(Flags.TC));
        DnsQueryProcessor.Result tcp = DnsQueryProcessor.process(q, bigSnapshot,
                DnsQueryProcessor.Transport.TCP, null);
        Message tcpMessage = new Message(tcp.wire);
        assertFalse(tcpMessage.getHeader().getFlag(Flags.TC));
        assertEquals(80, tcpMessage.getSectionArray(Section.ANSWER).length);
    }

    @Test
    public void forwardedResponseKeepsOriginalTtlAndId() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        byte[] q = query("other.test", Type.A, false);
        DnsQueryProcessor.Result result = DnsQueryProcessor.process(q, snapshot(false),
                DnsQueryProcessor.Transport.UDP, fakeUpstream(calls, 321));
        Message response = new Message(result.wire);
        assertEquals(0x1234, response.getHeader().getID());
        assertEquals(321, response.getSectionArray(Section.ANSWER)[0].getTTL());
    }
}
