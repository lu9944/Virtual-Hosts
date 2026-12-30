# Virtual Hosts Privacy Policy

This app is a local DNS/hosts utility. This policy describes the data flows in
the current source tree (no analytics SDK is bundled).

## Data stored on the device

- User-created rules: canonical domain name, match kind, IPv4/IPv6 addresses,
  enabled flag, TTL, missing-record policy, profile/group and timestamps.
- Subscription metadata: name, user-entered HTTPS URL, ETag/Last-Modified,
  timestamps, last error and last/previous valid response payloads for rollback.
  Subscription credentials are not supported or stored.
- Optional diagnostics: when the user explicitly enables them, an in-process
  ring buffer keeps at most 200 aggregated entries and turns off automatically
  after 10 minutes. Entries are redacted on export (IP addresses and hostnames
  are replaced); the buffer can be cleared at any time. Per-query logging is off
  by default and release builds do not log query names or addresses.

The app does not store query history, Wi-Fi SSIDs, accounts, subscription
credentials, signing private keys or device identifiers for analytics.

## Network activity

- The local VPN intercepts DNS queries that enter the app's virtual DNS
  addresses and returns configured local answers on-device.
- Queries that are not answered locally (unmatched names, or a rule with
  missing policy `FORWARD`) are sent to the DNS server selected by the user:
  either the current underlying network's DNS servers or the numeric IPv4/IPv6
  servers the user entered. Those DNS servers, like any network service, may
  log or process queries under their own policies. There is no automatic
  fallback to a public DNS server.
- Subscriptions contact the HTTPS URL the user configured, only when the user
  manually refreshes or when the optional periodic refresh runs (about every
  12 hours with a network constraint). The request carries standard HTTP
  headers (including optional ETag/Last-Modified) and the response is limited in
  size/lines/redirects. No rule contents or query history are sent.
- Strict private DNS is respected where supported; otherwise the app reports an
  incompatibility instead of silently downgrading encrypted DNS.

## Backups and exports

Exports are written only to the destination chosen through the Android system
document picker or shared/copied only when the user taps the action. JSON
backups contain rules and metadata (profiles, names, kinds, enabled state,
addresses, TTL, missing policy, timestamps) and subscription metadata is not
included. Backups do not include query history, Wi-Fi identifiers, accounts,
subscription credentials, signing keys or device identifiers. Standard hosts
export and diagnostics export are previewed/warned before writing/sharing.

## Analytics and third parties

There is no Firebase Analytics, Google Services plugin, advertising SDK or
other third-party telemetry in this repository. No personal data is sold or
shared by the app. The app only communicates with endpoints needed for the
features described above (upstream DNS servers and user-configured subscription
URLs).

## Data retention and deletion

All app data stays in the app's private storage until the user deletes rules,
clears diagnostics, or clears app data/uninstalls the app. Subscription
previous-version payloads are retained on-device only for manual rollback and
are replaced when a newer valid version is stored.

## Contact

Questions or privacy requests can be filed at
<https://github.com/lu9944/Virtual-Hosts/issues>.
