package com.github.xfalcon.vhosts.core;

import com.github.xfalcon.vhosts.data.HostRuleValidator;
import com.github.xfalcon.vhosts.data.RuleAddress;

import org.xbill.DNS.AAAARecord;
import org.xbill.DNS.ARecord;
import org.xbill.DNS.DClass;
import org.xbill.DNS.Flags;
import org.xbill.DNS.Header;
import org.xbill.DNS.Message;
import org.xbill.DNS.Name;
import org.xbill.DNS.OPTRecord;
import org.xbill.DNS.Opcode;
import org.xbill.DNS.Rcode;
import org.xbill.DNS.Record;
import org.xbill.DNS.Section;
import org.xbill.DNS.Type;

import java.net.InetAddress;
import java.util.List;
import java.util.Locale;

/**
 * DNS wire parsing and response construction. Uses the bundled dnsjava codec
 * but has no Android dependencies.
 */
public final class DnsWireCodec {
    public static final int HEADER_SIZE = 12;
    public static final int DEFAULT_UDP_SIZE = 512;
    public static final int MAX_UDP_SIZE = 4096;

    private DnsWireCodec() {
    }

    public static final class ParsedQuery {
        public final int id;
        public final String name;
        public final int type;
        public final int dclass;
        public final boolean rd;
        public final boolean cd;
        public final boolean edns;
        public final int ednsPayloadSize;
        public final boolean dnssecOk;
        private final Name questionName;

        ParsedQuery(int id, String name, int type, int dclass, boolean rd, boolean cd,
                    boolean edns, int ednsPayloadSize, boolean dnssecOk, Name questionName) {
            this.id = id;
            this.name = name;
            this.type = type;
            this.dclass = dclass;
            this.rd = rd;
            this.cd = cd;
            this.edns = edns;
            this.ednsPayloadSize = ednsPayloadSize;
            this.dnssecOk = dnssecOk;
            this.questionName = questionName;
        }

        public int maxUdpSize() {
            if (!edns) {
                return DEFAULT_UDP_SIZE;
            }
            int size = ednsPayloadSize;
            if (size < DEFAULT_UDP_SIZE) {
                size = DEFAULT_UDP_SIZE;
            }
            if (size > MAX_UDP_SIZE) {
                size = MAX_UDP_SIZE;
            }
            return size;
        }
    }

    public static ParsedQuery parseQuery(byte[] wire) throws DnsFormatException {
        if (wire == null || wire.length < HEADER_SIZE) {
            throw new DnsFormatException("DNS packet shorter than header");
        }
        try {
            Message message = new Message(wire);
            Header header = message.getHeader();
            if (header.getFlag(Flags.QR)) {
                throw new DnsFormatException("Expected a query, got a response");
            }
            if (header.getOpcode() != Opcode.QUERY) {
                throw new DnsFormatException("Unsupported opcode");
            }
            if (header.getCount(Section.QUESTION) != 1) {
                throw new DnsFormatException("Expected exactly one question");
            }
            Record question = message.getQuestion();
            if (question == null) {
                throw new DnsFormatException("Missing question");
            }
            Name name = question.getName();
            if (name == null) {
                throw new DnsFormatException("Missing question name");
            }
            String text = name.toString();
            boolean rd = header.getFlag(Flags.RD);
            boolean cd = header.getFlag(Flags.CD);
            OPTRecord opt = message.getOPT();
            boolean edns = opt != null;
            int payload = edns ? opt.getPayloadSize() : DEFAULT_UDP_SIZE;
            boolean dnssecOk = edns && (opt.getFlags() & 0x8000) != 0;
            return new ParsedQuery(header.getID(), RuleResolver.normalizeQueryName(text),
                    question.getType(), question.getDClass(), rd, cd, edns, payload,
                    dnssecOk, name);
        } catch (DnsFormatException e) {
            throw e;
        } catch (Exception e) {
            throw new DnsFormatException("Malformed DNS query", e);
        }
    }

    public static byte[] buildLocalResponse(ParsedQuery query, RuleResolver.Decision decision,
                                            boolean tcp) {
        return buildResponse(query, decision, 0, tcp);
    }

    public static byte[] buildErrorResponse(ParsedQuery query, int rcode, boolean tcp) {
        return buildResponse(query, null, rcode, tcp);
    }

    private static byte[] buildResponse(ParsedQuery query, RuleResolver.Decision decision,
                                        int rcode, boolean tcp) {
        Message message = new Message(query.id);
        Header header = message.getHeader();
        header.setFlag(Flags.QR);
        if (query.rd) {
            header.setFlag(Flags.RD);
        }
        if (query.cd) {
            header.setFlag(Flags.CD);
        }
        header.setRcode(rcode);
        message.addRecord(Record.newRecord(query.questionName, query.type, query.dclass),
                Section.QUESTION);

        if (decision != null && decision.getOutcome() == RuleResolver.Outcome.ANSWER) {
            int ttl = decision.getTtlSeconds();
            List<RuleAddress> addresses = decision.getAddresses();
            for (RuleAddress address : addresses) {
                try {
                    byte[] bytes = HostRuleValidator.parseIpBytes(address.getAddress());
                    if (bytes == null) {
                        continue;
                    }
                    InetAddress inetAddress = InetAddress.getByAddress(bytes);
                    Record record;
                    if (RuleAddress.TYPE_A.equals(address.getRrtype()) && bytes.length == 4) {
                        record = new ARecord(query.questionName, DClass.IN, ttl, inetAddress);
                    } else if (RuleAddress.TYPE_AAAA.equals(address.getRrtype()) && bytes.length == 16) {
                        record = new AAAARecord(query.questionName, DClass.IN, ttl, inetAddress);
                    } else {
                        continue;
                    }
                    message.addRecord(record, Section.ANSWER);
                } catch (Exception ignored) {
                    // Invalid address should not have entered the snapshot.
                }
            }
        }
        if (query.edns) {
            int flags = query.dnssecOk ? 0x8000 : 0;
            message.addRecord(new OPTRecord(1232, 0, 0, flags), Section.ADDITIONAL);
        }

        byte[] wire = message.toWire();
        if (!tcp) {
            int max = query.maxUdpSize();
            if (wire.length > max) {
                wire = truncate(message, max);
            }
        }
        return wire;
    }

    private static byte[] truncate(Message message, int maxSize) {
        // Rebuild a short response with the TC bit and no answer records.
        Message truncated = new Message(message.getHeader().getID());
        Header header = truncated.getHeader();
        header.setFlag(Flags.QR);
        header.setFlag(Flags.TC);
        if (message.getHeader().getFlag(Flags.RD)) {
            header.setFlag(Flags.RD);
        }
        if (message.getHeader().getFlag(Flags.CD)) {
            header.setFlag(Flags.CD);
        }
        header.setRcode(message.getHeader().getRcode());
        Record question = message.getQuestion();
        if (question != null) {
            truncated.addRecord(Record.newRecord(question.getName(), question.getType(),
                    question.getDClass()), Section.QUESTION);
        }
        OPTRecord opt = message.getOPT();
        if (opt != null) {
            truncated.addRecord(new OPTRecord(1232, 0, 0, opt.getFlags()), Section.ADDITIONAL);
        }
        byte[] wire = truncated.toWire(maxSize);
        return wire == null ? new byte[0] : wire;
    }

    /**
     * Builds a FORMERR reply when at least the DNS header is present. Returns
     * null when the packet is too short to safely answer.
     */
    public static byte[] buildFormerr(byte[] query) {
        if (query == null || query.length < HEADER_SIZE) {
            return null;
        }
        int id = ((query[0] & 0xFF) << 8) | (query[1] & 0xFF);
        boolean rd = (query[2] & 0x01) != 0;
        Message message = new Message(id);
        Header header = message.getHeader();
        header.setFlag(Flags.QR);
        if (rd) {
            header.setFlag(Flags.RD);
        }
        header.setRcode(Rcode.FORMERR);
        return message.toWire();
    }

    /** Validates that an upstream response matches the request and is well formed. */
    public static void validateUpstreamResponse(byte[] response, ParsedQuery query)
            throws DnsFormatException {
        if (response == null || response.length < HEADER_SIZE) {
            throw new DnsFormatException("Upstream response too short");
        }
        try {
            Message message = new Message(response);
            Header header = message.getHeader();
            if (!header.getFlag(Flags.QR)) {
                throw new DnsFormatException("Upstream packet is not a response");
            }
            if (header.getID() != query.id) {
                throw new DnsFormatException("Upstream response ID mismatch");
            }
            if (header.getCount(Section.QUESTION) != 1) {
                throw new DnsFormatException("Upstream response missing question");
            }
            Record question = message.getQuestion();
            if (question == null || question.getType() != query.type
                    || question.getDClass() != query.dclass
                    || question.getName() == null
                    || !RuleResolver.normalizeQueryName(question.getName().toString())
                    .equals(query.name)) {
                throw new DnsFormatException("Upstream response question mismatch");
            }
        } catch (DnsFormatException e) {
            throw e;
        } catch (Exception e) {
            throw new DnsFormatException("Malformed upstream response", e);
        }
    }

    public static boolean isTruncated(byte[] response) {
        if (response == null || response.length < HEADER_SIZE) {
            return false;
        }
        try {
            return new Message(response).getHeader().getFlag(Flags.TC);
        } catch (Exception e) {
            return false;
        }
    }

    public static int responseRcode(byte[] response) {
        if (response == null || response.length < HEADER_SIZE) {
            return -1;
        }
        try {
            return new Message(response).getRcode();
        } catch (Exception e) {
            return -1;
        }
    }

    public static String typeName(int type) {
        return Type.string(type).toUpperCase(Locale.ROOT);
    }
}
