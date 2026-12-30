# Virtual Hosts

Local DNS/hosts resolution for Android implemented as an on-device VPN service (no
Root). The app maps hostnames to IPv4/IPv6 addresses, supports multiple addresses
per rule, subdomain/subtree matching, per-rule TTL and explicit missing-record
policy.

## Rule semantics

| Stored kind | UI input | Matches apex | Matches proper subdomains |
|---|---|---|---|
| `EXACT` | `example.test` | yes | no |
| `SUBDOMAINS` | `*.example.test` | no | yes (all levels) |
| `SUFFIX` | `.example.test` or "include apex" | yes | yes (all levels) |

- Legacy database version 1 wildcard rows (`*.example.com`) are migrated to
  `SUFFIX`, preserving their previous root-inclusive behaviour.
- Rules are normalized (trim, lowercase `Locale.ROOT`, one trailing root dot
  accepted, IDN converted to ASCII punycode). Empty labels, consecutive dots,
  embedded wildcards, IP literals used as domains and oversized labels are rejected.
  Legacy underscore labels remain supported.
- Validation, storage, import, preview and runtime matching share
  `HostRuleValidator`, `RuleSnapshot` and `RuleResolver`.
- Matching order: enabled exact match first, then longest suffix on a label
  boundary; at the same suffix `SUBDOMAINS` wins for proper subdomains and
  `SUFFIX` is the only match for the apex. Once a domain rule is selected, a
  missing address family never falls back to a parent wildcard rule.
- Each rule has TTL 0–86400 seconds (default 60) and a missing policy:
  - `FORWARD`: send unmatched address families/record types to the configured
    upstream DNS;
  - `LOCAL_ONLY`: answer `NOERROR` with empty answer (NODATA) locally and never
    send that matched name (including HTTPS/SVCB) upstream.
- A rule must have at least one valid address. Addresses are normalized and
  deduplicated per RR type; equivalent IPv6 spellings collapse to one entry.
  The database enforces primary keys and foreign keys; deleting a rule cascades
  to its addresses.

## DNS path, UDP/TCP and upstream selection

- The VPN only routes two dedicated virtual DNS ingress addresses into the TUN:
  `10.111.222.53/32` and `fd00:111:222::53/128`. Real upstream DNS IPs are not
  injected into VPN routes, so non-DNS services on those IPs are not captured.
- UDP/53 and TCP/53 use the same `DnsQueryProcessor` / `RuleResolver` path.
  TCP/53 handles two-byte length framing, partial/coalesced frames, bounded
  connection state and serialized responses. UDP answers are truncated with TC
  when needed; TCP retry receives the full answer.
- Synthesized answers preserve query ID, question and RD/CD flags, set QR and
  RCODE explicitly, never set AD, keep one TTL per record set and support EDNS
  response sizing. Upstream answers keep their original TTL.
- Upstream modes:
  - **Follow current network** (default): choose the best non-VPN underlying
    network (prefer validated, then Wi-Fi/Ethernet, then cellular), use its DNS
    servers and exclude VPN's own DNS. No hard-coded public DNS fallback.
  - **Specify DNS servers**: separate numeric IPv4/IPv6 fields, validated at
    both settings and runtime. Ports, hostnames, brackets, zone IDs, unspecified,
    loopback, link-local, multicast and broadcast addresses are rejected.
- Upstream sockets check `VpnService.protect()` and bind to the selected
  underlying network before connect/send; failures are closed and reported.
  Strict private DNS is detected on API 28+:
  - follow-network mode uses `DnsResolver.rawQuery` on API 29+ and preserves
    encrypted DNS semantics;
  - custom plain DNS under strict private DNS is reported as incompatible and
    is not silently downgraded to another server; API 28 strict mode is also
    reported as incompatible for raw follow-network queries.
- `NetworkEpochTracker` increments a network/configuration epoch on route, DNS,
  transport or upstream changes. Old sockets are closed and late answers from
  an old epoch are discarded.

### What is outside the VPN DNS path

Only queries actually entering the VPN are handled. Apps using their own DoH,
DoT, DoQ, direct IP connections, cached answers, existing connections, excluded
apps, or system paths outside the routed virtual DNS addresses are not covered.
The app does not change system Private DNS settings or decrypt third-party
encrypted DNS. HTTPS/SVCB hints returned by upstream can also influence client
address selection.

## Lifecycle, hot reload and reliability

- `VpnStateMachine` / `VpnStatus` publish a single queryable state
  (`STOPPED`, `PREPARING`, `STARTING`, `RUNNING`, `STOPPING`, `ERROR`) with
  session ID, saved/applied revisions, upstream/network/scope and retry info.
  Activities, notification, quick tile and widget subscribe/read the same state.
- Rule writes and `revision + 1` happen in one SQLite transaction. A single
  `ReloadCoordinator` serializes reloads, coalesces requests, validates
  session/profile/revision and never lets a late old snapshot overwrite a newer
  one. Failed reloads keep the previous snapshot and expose retry.
- UI shows saved vs applied revision; while the service is stopped it shows
  "saved, applies on next start".
- Turning off/deleting the last enabled rule in manual mode asks for
  confirmation, stops the VPN, and offers undo/restart. Worker failures,
  establish failures, revoke and database failures transition to visible error
  states; old sessions cannot clean up or publish over a newer session.
- Boot start is silent when permission or rules are missing. Quick tile and
  widget use the non-exported `VpnControlActivity`; external launches of the
  exported launcher activity cannot toggle the VPN through extras or data URIs.

## Performance bounds

- Blocking TUN reader and writer tasks plus blocking bounded queues and selector
  waits replaced the three 11 ms polling loops. A single answer is written as
  soon as it is queued.
- Device-to-network UDP/TCP queues and network-to-device queue are bounded
  (`256` entries each); the direct buffer pool is capped (`128` buffers of
  `16 KiB`). Drops/peaks/timeouts/worker exits are aggregated in
  `RuntimeMetrics`; dropping is counted, and TCP overload is explicit rather
  than silently corrupting a stream.
- See `docs/PERFORMANCE.md` for the exact counters and how to collect
  same-device before/after data. No unmeasured battery percentage claims are made.

## Backup, restore, hosts text and subscriptions

- **Local JSON backup** uses the Android system document picker (no storage
  permission). `formatVersion: 1` stores profiles, canonical names, match kind,
  enabled flag, address array, TTL, missing policy and timestamps. Export takes
  a consistent snapshot, validates serialization, writes, then reads back and
  verifies bytes/parsing before reporting success. Import previews
  add/merge/conflict/invalid/removal counts, refuses stale previews, and applies
  in one transaction. Unknown higher format versions are rejected.
- **Hosts text / clipboard**: UTF-8 BOM, CRLF, blank lines, tabs, trailing `#`
  comments, multiple hostnames per line and IPv6 are supported; errors report
  exact line numbers. Clipboard is read only when the user taps import.
  Standard hosts export writes only enabled exact mappings and warns about
  every field that would be lost; use JSON for lossless round-trips.
- **Subscriptions**: HTTPS only (no credentials in URL), default hostname
  verification, bounded response size/lines/redirects/timeouts, ETag and
  Last-Modified conditional requests, manual and ~12-hour JobScheduler refresh
  with network constraint, bounded deletion protection, previous valid version
  rollback and separate subscription-owned rules (manual edits detach a rule
  from its subscription; deleting a subscription leaves manual rules intact).
  Failed/empty/malformed/abnormally shrinking updates keep the last valid
  version. NAS/WebDAV authenticated sync is not implemented; a direct HTTPS
  URL works only as a read-only subscription.

## Application scope

- Explicit modes: all apps, only selected apps, or all apps except selected.
  The previous hard-coded five-app exclusion list is exposed as an editable
  preset so upgrades keep their existing behaviour; it is visible and
  removable.
- Only one of `addAllowedApplication` / `addDisallowedApplication` is used.
  A selected-only list that is empty or all uninstalled refuses to establish
  instead of silently becoming global. Emptying an exclusion list warns in the
  UI and is described in status. Package visibility uses a `<queries>` launcher
  intent and entries for the legacy preset packages.
- Scope changes rebuild the VPN; failure is shown as service error with retry.

## Privacy and diagnostics

- No Firebase/Analytics/Google Services plugin or dependency remains.
- Query/domain/IP/SSID/URL logging is off by default; release builds do not
  write per-query Logcat. Optional diagnostics keep at most 200 aggregated
  entries in an in-process ring buffer, auto-disable after 10 minutes, can be
  cleared, and export is redacted with a preview.
- See [privacy.md](privacy.md) for the data-flow summary and contact channel.

## Release and installation

- Ordinary pushes/PRs run unit tests, lint and `assembleGithubDebug`, uploading a
  debug artifact only. They never receive signing secrets or publish a Release.
- Formal releases are created by the separate protected workflow on tags
  `v<versionName>` (matching `app/build.gradle`), with `contents: write` only in
  the release job/environment and persistent signing secrets
  (`ANDROID_KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`,
  optional `RELEASE_CERT_SHA256`). Temporary signing files are deleted in an
  always-run step.
- Release tasks require a local `keystore.properties` (ignored by git). A
  signed `githubRelease` APK is verified with `scripts/verify-release.sh`
  (`apksigner verify`, package/version/ABI/minSdk/debuggable checks and cert
  digest output); the same tag refuses to overwrite an existing release asset.
- Existing releases from this repository were debug-signed. Android will not
  cover-upgrade between different certificates. Before changing signing keys,
  users must export/record rules from the old installation; a migration build
  signed with the old key is needed for automatic coverage, otherwise a separate
  package/clean install is required and private app data cannot be read across
  packages. Never uninstall before the backup/record path is verified.

## Build and test

```bash
# Use the system Gradle if the local wrapper distribution is incomplete.
./gradlew --no-daemon :app:testGithubDebugUnitTest :app:lintGithubDebug :app:assembleGithubDebug
./gradlew --no-daemon :app:testGithubDebugUnitTest :app:lintGithubRelease :app:assembleGithubRelease
./gradlew --no-daemon :app:compileGithubDebugAndroidTestJavaWithJavac
scripts/verify-release.sh app/build/outputs/apk/github/release/app-github-arm64-v8a-release.apk
```

Requires JDK 17, Android SDK platform 36.1 and build-tools. On this workspace the
system `gradle` (9.9.4) was used because the cached wrapper zip was incomplete;
see `docs/PROGRESS.md` for the exact commands and verified results.

## Known limitations and pending device validation

- Real Android migration, VPN lifecycle/revoke, Wi-Fi↔cellular switching,
  private DNS strict mode, system file picker, JobScheduler, widget/tile and
  battery measurements need a physical device/emulator and are not claimed as
  passed by JVM or compile-only checks.
- Private DNS strict mode + custom plain DNS and API 28 strict follow-network
  are intentionally reported as incompatible rather than downgraded.
- Queries bypassing the VPN DNS path are not observable or fixable by this app.
- F01 (per-network profiles), F03 (Root/KernelSU), F04 (Kotlin/Room/Rust
  evaluation) and F02's full diagnostic history UI are independent follow-up
  items not implemented in this batch.

## Open source licenses

- LocalVPN: [APL 2.0](https://github.com/hexene/LocalVPN/blob/master/README.md)
- dnsjava (bundled under `org.xbill.DNS`)

## License

Copyright (C) 2017 xfalcon

This program is free software: you can redistribute it and/or modify it under
the terms of the GNU General Public License as published by the Free Software
Foundation, either version 3 of the License, or (at your option) any later
version.
