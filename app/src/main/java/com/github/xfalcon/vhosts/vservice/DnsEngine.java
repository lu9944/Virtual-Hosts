package com.github.xfalcon.vhosts.vservice;

import com.github.xfalcon.vhosts.core.DnsQueryProcessor;
import com.github.xfalcon.vhosts.core.DnsWireCodec;
import com.github.xfalcon.vhosts.core.RuleSnapshot;
import com.github.xfalcon.vhosts.core.RuntimeMetrics;
import com.github.xfalcon.vhosts.network.UpstreamResolver;
import com.github.xfalcon.vhosts.util.LogUtils;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Runtime DNS facade: holds the currently applied immutable snapshot and
 * routes UDP/TCP queries through the shared pure pipeline.
 */
public final class DnsEngine implements DnsQueryProcessor.Upstream {
    private final AtomicReference<RuleSnapshot> snapshot =
            new AtomicReference<>(RuleSnapshot.EMPTY);
    private final UpstreamResolver upstream;
    private final RuntimeMetrics metrics;

    public DnsEngine(UpstreamResolver upstream, RuntimeMetrics metrics) {
        this.upstream = upstream;
        this.metrics = metrics == null ? new RuntimeMetrics() : metrics;
    }

    public boolean installSnapshot(RuleSnapshot newSnapshot) {
        if (newSnapshot == null) {
            return false;
        }
        snapshot.getAndSet(newSnapshot);
        metrics.increment("snapshot_applied");
        LogUtils.i("DnsEngine", "applied revision " + newSnapshot.getRevision());
        return true;
    }

    public RuleSnapshot getSnapshot() {
        return snapshot.get();
    }

    public long getAppliedRevision() {
        return snapshot.get().getRevision();
    }

    public DnsQueryProcessor.Result process(byte[] query, DnsQueryProcessor.Transport transport) {
        metrics.increment("dns_queries");
        if (transport == DnsQueryProcessor.Transport.TCP) {
            metrics.increment("dns_queries_tcp");
        } else {
            metrics.increment("dns_queries_udp");
        }
        RuleSnapshot current = snapshot.get();
        DnsQueryProcessor.Result result = DnsQueryProcessor.process(query, current, transport, this);
        if (result.malformed) {
            metrics.increment(result.shouldDrop() ? "dns_malformed_dropped" : "dns_formerr");
        } else if (result.decision != null) {
            switch (result.decision.getOutcome()) {
                case ANSWER:
                    metrics.increment("dns_local_answer");
                    break;
                case LOCAL_NODATA:
                    metrics.increment("dns_local_nodata");
                    break;
                case FORWARD:
                    metrics.increment(result.upstreamCalled
                            ? "dns_forwarded" : "dns_forward_no_upstream");
                    break;
                default:
                    break;
            }
            if (result.rcode == org.xbill.DNS.Rcode.SERVFAIL) {
                metrics.increment("dns_servfail");
            }
        }
        return result;
    }

    @Override
    public byte[] resolve(byte[] rawQuery, DnsWireCodec.ParsedQuery parsed, boolean tcp)
            throws Exception {
        if (upstream == null) {
            throw new IllegalStateException("No upstream resolver configured");
        }
        return upstream.resolve(rawQuery, parsed, tcp);
    }

    public UpstreamResolver getUpstream() {
        return upstream;
    }

    public RuntimeMetrics getMetrics() {
        return metrics;
    }

    public int currentEpoch() {
        return upstream == null ? 0 : upstream.currentEpoch();
    }
}
