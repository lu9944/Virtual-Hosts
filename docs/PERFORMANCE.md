# Performance and resource bounds (R10)

## What changed

- Removed all three `Thread.sleep(11)` idle loops from the TUN worker, UDP
  output and TCP input/output paths. Search the tree:

  ```bash
  grep -R "Thread.sleep(11)" app/src/main/java/com/github/xfalcon/vhosts || true
  grep -R "ConcurrentLinkedQueue" app/src/main/java/com/github/xfalcon/vhosts/vservice
  ```

  No `Thread.sleep` remains in the app's main sources; generic non-blocking TCP
  write backpressure closes the connection explicitly instead of busy-waiting
  (DNS TCP uses `DnsTcpProxy`).
- TUN traffic is split into a blocking `TunReader` and a blocking `TunWriter`.
  The writer blocks on `BlockingQueue.take()` and writes a response as soon as
  one is queued, without waiting for another query.
- UDP input/output and TCP input/output use blocking `Selector.select()` and
  blocking queue `take()`; wakeups are issued under the selector lock.
- Bounded queues: `deviceToNetworkUDPQueue`, `deviceToNetworkTCPQueue` and
  `networkToDeviceQueue` each have capacity 256 (`ArrayBlockingQueue`).
  `ByteBufferPool` caps its direct-buffer cache at 128 × 16 KiB. Worst-case
  queued/cached direct-buffer memory is therefore bounded (about 14 MiB of
  direct buffers before accounting for shared ownership), instead of unbounded
  `ConcurrentLinkedQueue` growth.
- Every buffer has an owner: reader, worker, queue and writer release paths are
  explicit, including exception/overflow branches. Queue-full events increment
  drop counters; TCP overload is counted explicitly (`tcp_overload_drops`) and
  is not silently treated as stream data loss inside a frame.
- IP literals are normalized and addresses are pre-parsed when the snapshot is
  built (`RuleSnapshot` immutable maps / suffix lookup on label boundaries).
  Per-query domain/IP Logcat is disabled.

## Counters available in Diagnostics

`RuntimeMetrics` (shown in Diagnostics) records aggregate counters only, no
domains or IPs:

- queues: `*_peak`, `*_drops`
- TUN: `tun_udp_packets`, `tun_tcp_packets`, `tun_invalid_packets`,
  `tun_unknown_packets`, `tun_read_errors`, `tun_write_errors`,
  `tun_written_packets`, `tun_empty_reads`
- DNS decisions: `dns_queries`, `dns_queries_udp`, `dns_queries_tcp`,
  `dns_local_answer`, `dns_local_nodata`, `dns_forwarded`, `dns_servfail`,
  `dns_formerr`, `dns_malformed_dropped`, `dns_udp_responses`
- workers/upstream: `udp_selector_errors`, `tcp_selector_errors`,
  `upstream_requests`, `upstream_timeout`, `upstream_error`,
  `upstream_private_dns_query`, `upstream_stale_dropped`,
  `network_epoch_changes`

## How to collect before/after data

1. Use the same build type, log configuration, device and network conditions
   for baseline and candidate builds.
2. Capture Perfetto traces for idle screen-off (30 minutes per run, at least
   three interleaved runs per group) and for 1,000 local hits plus 1,000
   controlled misses on 100-rule and 10,000-rule profiles. Record p50/p95/p99,
   peak memory, drop/timeout/queue-peak counters and thread counts.
3. Report median CPU time, wakeups, memory and temperature; do not claim a
   saving when the difference is within measurement noise.

No device or battery measurement was available in this workspace, so no
percentage or battery-saving claim is made here; see `docs/PROGRESS.md`.
