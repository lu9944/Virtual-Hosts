package com.github.xfalcon.vhosts.core;

import com.github.xfalcon.vhosts.data.RuleAddress;

import org.junit.Test;
import org.xbill.DNS.DClass;
import org.xbill.DNS.Flags;
import org.xbill.DNS.Header;
import org.xbill.DNS.Message;
import org.xbill.DNS.Name;
import org.xbill.DNS.OPTRecord;
import org.xbill.DNS.Rcode;
import org.xbill.DNS.Record;
import org.xbill.DNS.Section;
import org.xbill.DNS.Type;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class DnsWireCodecTest {
    private static byte[] query(int id, String name, int type, boolean edns, boolean doBit)
            throws Exception {
        Message message = new Message(id);
        Header header = message.getHeader();
        header.setFlag(Flags.RD);
        header.setFlag(Flags.CD);
        message.addRecord(Record.newRecord(Name.fromString(name), type, DClass.IN),
                Section.QUESTION);
        if (edns) {
            message.addRecord(new OPTRecord(1400, 0, 0, doBit ? 0x8000 : 0),
                    Section.ADDITIONAL);
        }
        return message.toWire();
    }

    @Test
    public void parsesQueryEdnsAndPreservesFlagsInLocalResponse() throws Exception {
        byte[] wire = query(0xABCD, "nas.example.test.", Type.A, true, true);
        DnsWireCodec.ParsedQuery parsed = DnsWireCodec.parseQuery(wire);
        assertEquals(0xABCD, parsed.id);
        assertEquals("nas.example.test", parsed.name);
        assertEquals(Type.A, parsed.type);
        assertTrue(parsed.rd);
        assertTrue(parsed.cd);
        assertTrue(parsed.edns);
        assertTrue(parsed.dnssecOk);
        assertEquals(1400, parsed.maxUdpSize());

        com.github.xfalcon.vhosts.data.HostRule hostRule = new com.github.xfalcon.vhosts.data.HostRule(
                1L, 1L, "nas.example.test", com.github.xfalcon.vhosts.data.RuleKind.EXACT,
                true, 123, com.github.xfalcon.vhosts.data.MissingPolicy.FORWARD,
                1L, 1L, Arrays.asList(new RuleAddress("A", "192.0.2.10")));
        RuleResolver.Decision decision = RuleResolver.resolve(
                RuleSnapshot.fromRules(1L, 1L, java.util.Collections.singletonList(hostRule)),
                "nas.example.test", Type.A);
        byte[] responseWire = DnsWireCodec.buildLocalResponse(parsed, decision, false);
        Message response = new Message(responseWire);
        assertEquals(0xABCD, response.getHeader().getID());
        assertTrue(response.getHeader().getFlag(Flags.QR));
        assertTrue(response.getHeader().getFlag(Flags.RD));
        assertTrue(response.getHeader().getFlag(Flags.CD));
        assertFalse(response.getHeader().getFlag(Flags.AD));
        assertEquals(Rcode.NOERROR, response.getRcode());
        assertEquals(123, response.getSectionArray(Section.ANSWER)[0].getTTL());
        OPTRecord opt = response.getOPT();
        assertNotNull(opt);
        assertTrue((opt.getFlags() & 0x8000) != 0);
    }

    @Test
    public void rejectsNonQueryAndMalformedPackets() throws Exception {
        byte[] response = query(1, "example.test.", Type.A, false, false);
        // Set QR bit to mark it as a response.
        response[2] = (byte) (response[2] | 0x80);
        try {
            DnsWireCodec.parseQuery(response);
            fail("response accepted as query");
        } catch (DnsFormatException expected) {
            // Expected.
        }
        try {
            DnsWireCodec.parseQuery(new byte[5]);
            fail("short packet accepted");
        } catch (DnsFormatException expected) {
            // Expected.
        }
        assertNull(DnsWireCodec.buildFormerr(new byte[4]));
        byte[] formerr = DnsWireCodec.buildFormerr(new byte[]{0x12, 0x34, 0x01, 0, 0, 0, 0, 0, 0, 0, 0, 0});
        assertNotNull(formerr);
        assertEquals(Rcode.FORMERR, DnsWireCodec.responseRcode(formerr));
    }

    @Test
    public void upstreamValidationChecksIdQuestionAndQr() throws Exception {
        DnsWireCodec.ParsedQuery query = DnsWireCodec.parseQuery(
                query(7, "example.test.", Type.A, false, false));
        Message response = new Message(7);
        response.getHeader().setFlag(Flags.QR);
        response.addRecord(Record.newRecord(Name.fromString("example.test."),
                Type.A, DClass.IN), Section.QUESTION);
        byte[] valid = response.toWire();
        DnsWireCodec.validateUpstreamResponse(valid, query);

        response.getHeader().setID(8);
        try {
            DnsWireCodec.validateUpstreamResponse(response.toWire(), query);
            fail("ID mismatch accepted");
        } catch (DnsFormatException expected) {
            // Expected.
        }
        Message wrongQuestion = new Message(7);
        wrongQuestion.getHeader().setFlag(Flags.QR);
        wrongQuestion.addRecord(Record.newRecord(Name.fromString("other.test."),
                Type.A, DClass.IN), Section.QUESTION);
        try {
            DnsWireCodec.validateUpstreamResponse(wrongQuestion.toWire(), query);
            fail("question mismatch accepted");
        } catch (DnsFormatException expected) {
            // Expected.
        }
    }

    @Test
    public void nodataResponseHasNoErrorAndNoAnswers() throws Exception {
        DnsWireCodec.ParsedQuery parsed = DnsWireCodec.parseQuery(
                query(9, "git.example.test.", 65, false, false));
        com.github.xfalcon.vhosts.data.HostRule hostRule = new com.github.xfalcon.vhosts.data.HostRule(
                4L, 1L, "git.example.test", com.github.xfalcon.vhosts.data.RuleKind.EXACT,
                true, 60, com.github.xfalcon.vhosts.data.MissingPolicy.LOCAL_ONLY,
                1L, 1L, Arrays.asList(new RuleAddress("A", "192.0.2.20")));
        RuleResolver.Decision decision = RuleResolver.resolve(
                RuleSnapshot.fromRules(1L, 1L, java.util.Collections.singletonList(hostRule)),
                "git.example.test", 65);
        byte[] wire = DnsWireCodec.buildLocalResponse(parsed, decision, true);
        Message message = new Message(wire);
        assertEquals(Rcode.NOERROR, message.getRcode());
        assertEquals(0, message.getSectionArray(Section.ANSWER).length);
        assertEquals(1, message.getHeader().getCount(Section.QUESTION));
    }
}
