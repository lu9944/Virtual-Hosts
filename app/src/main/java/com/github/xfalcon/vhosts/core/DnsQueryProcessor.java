package com.github.xfalcon.vhosts.core;

/**
 * Pure DNS request pipeline shared by UDP and TCP transports. The same
 * decision, rule ID, address set and TTL are produced regardless of transport.
 */
public final class DnsQueryProcessor {
    public enum Transport {
        UDP,
        TCP
    }

    public interface Upstream {
        /**
         * Sends the original query bytes to the selected upstream transport and
         * returns the validated raw upstream response. Throws on timeout/failure.
         */
        byte[] resolve(byte[] rawQuery, DnsWireCodec.ParsedQuery parsed, boolean tcp)
                throws Exception;
    }

    public static final class Result {
        public final byte[] wire;
        public final RuleResolver.Decision decision;
        public final boolean upstreamCalled;
        public final boolean malformed;
        public final int rcode;

        Result(byte[] wire, RuleResolver.Decision decision, boolean upstreamCalled,
               boolean malformed, int rcode) {
            this.wire = wire;
            this.decision = decision;
            this.upstreamCalled = upstreamCalled;
            this.malformed = malformed;
            this.rcode = rcode;
        }

        public boolean shouldDrop() {
            return wire == null;
        }
    }

    private DnsQueryProcessor() {
    }

    public static Result process(byte[] rawQuery, RuleSnapshot snapshot, Transport transport,
                                 Upstream upstream) {
        boolean tcp = transport == Transport.TCP;
        DnsWireCodec.ParsedQuery parsed;
        try {
            parsed = DnsWireCodec.parseQuery(rawQuery);
        } catch (DnsFormatException e) {
            byte[] formerr = DnsWireCodec.buildFormerr(rawQuery);
            return new Result(formerr, null, false, true,
                    formerr == null ? -1 : org.xbill.DNS.Rcode.FORMERR);
        }

        RuleResolver.Decision decision = RuleResolver.resolve(snapshot, parsed.name, parsed.type);
        if (decision.getOutcome() == RuleResolver.Outcome.ANSWER
                || decision.getOutcome() == RuleResolver.Outcome.LOCAL_NODATA) {
            byte[] response = DnsWireCodec.buildLocalResponse(parsed, decision, tcp);
            return new Result(response, decision, false, false, 0);
        }

        // FORWARD: never silently fall back to a public resolver.
        if (upstream == null) {
            byte[] failure = DnsWireCodec.buildErrorResponse(parsed,
                    org.xbill.DNS.Rcode.SERVFAIL, tcp);
            return new Result(failure, decision, false, false, org.xbill.DNS.Rcode.SERVFAIL);
        }
        try {
            byte[] upstreamResponse = upstream.resolve(rawQuery, parsed, tcp);
            DnsWireCodec.validateUpstreamResponse(upstreamResponse, parsed);
            if (!tcp && upstreamResponse.length > parsed.maxUdpSize()) {
                byte[] truncated = truncateForwarded(upstreamResponse, parsed.maxUdpSize());
                return new Result(truncated, decision, true, false,
                        DnsWireCodec.responseRcode(truncated));
            }
            return new Result(upstreamResponse, decision, true, false,
                    DnsWireCodec.responseRcode(upstreamResponse));
        } catch (Exception e) {
            byte[] failure = DnsWireCodec.buildErrorResponse(parsed,
                    org.xbill.DNS.Rcode.SERVFAIL, tcp);
            return new Result(failure, decision, true, false, org.xbill.DNS.Rcode.SERVFAIL);
        }
    }

    private static byte[] truncateForwarded(byte[] response, int maxSize) {
        try {
            org.xbill.DNS.Message message = new org.xbill.DNS.Message(response);
            message.getHeader().setFlag(org.xbill.DNS.Flags.TC);
            byte[] wire = message.toWire(maxSize);
            if (wire != null && wire.length > 0) {
                return wire;
            }
        } catch (Exception ignored) {
            // Fall through to an empty TC response below.
        }
        byte[] headerOnly = new byte[DnsWireCodec.HEADER_SIZE];
        System.arraycopy(response, 0, headerOnly, 0, Math.min(headerOnly.length, response.length));
        headerOnly[2] = (byte) (headerOnly[2] | 0x02); // TC bit
        return headerOnly;
    }
}
