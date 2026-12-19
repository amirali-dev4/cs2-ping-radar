# Android ICMP Relay RTT — Design Specification

**Date:** 2026-12-20  
**Repository baseline:** `main` at `a5a602fe7f7603087de30db08d978b01f7763c38`  
**Design branch:** `design/icmp-relay-rtt`

## 1. Intent

Provide two user-triggered ICMP measurement experiences using the IPv4 Relay endpoints supplied by Valve's CS2 Steam Datagram Relay (SDR) configuration:

- **Quick POP Scan:** a fast, bounded view that probes a deliberately limited Relay selection per POP and returns an indicative, single-sample Relay RTT for quickly comparing POPs.
- **Full Relay Scan:** a deeper diagnostic scan that probes every distinct eligible Relay IPv4 address, retains per-IP attempt details, and calculates carefully labelled per-POP summaries.

Both modes use one shared, validated Android ICMP Echo transport and result semantics. They differ in target-selection and scan-budget policies. Full Relay Scan never starts automatically and does not block navigation or display of cached Quick results. Because the transport is single-flight, a new scan cannot overlap an active scan; the UI must show an explicit busy state or require the active scan to be stopped.

The metric means **Android client → specific Valve Relay IP ICMP RTT**. It is not the actual CS2 in-match latency, not a Steamworks SDR estimate, and not proof that CS2 will route a match through that exact relay.

## 2. Why this change is needed

The current repository already separates POP metadata and measurement providers:

- `SdrPopMapper` parses the Valve relay list into `SdrRelay(ip, port)`. Its current parser accepts `ipv4` fields only.
- `PingEngine` and `PopMeasurementProvider` are designed around one scalar result per POP.
- The default `ValveSdrMeasurementProvider` uses `UnavailableValveSdrNativeBridge` in a standalone Android build.
- `SocketProber.kt` contains only the deprecated experimental A2S game-server query path and is not the primary radar engine.
- The manifest already declares `INTERNET` and `ACCESS_NETWORK_STATE`; the app has `minSdk = 24`.

A multi-Relay scan must not be forced into the current one-value-per-POP interface. One IP can also appear in more than one POP/Relay metadata record, and ICMP has no destination port.

## 3. Goals

1. Provide separate, clearly named **Quick POP Scan** and **Full Relay Scan** experiences.
2. Use one shared Android ICMP Echo transport, target catalog, packet validation, and per-IP result model for both modes.
3. In Full Relay Scan, send actual ICMP Echo Requests to every distinct valid IPv4 Relay IP in the current Valve metadata.
4. In Quick POP Scan, probe a deliberately limited, deterministic Relay selection per POP; clearly label the result as a quick Relay sample, not a full POP median.
5. Measure RTT only after receiving a matching ICMP Echo Reply from the target IP.
6. Preserve per-IP attempt/reply/RTT details for Full Relay Scan and expose explicit target/coverage information in both modes.
7. Avoid duplicate probes when the same IP appears in multiple relay records or POPs.
8. Bind probes to the Android `Network` selected at the beginning of a scan; do not globally rebind the process.
9. Keep ICMP Relay RTT separate from official Valve SDR readings and legacy A2S data.
10. Bound concurrency, timeouts, resource lifetime, and cancellation independently for each scan policy.

## 4. Non-goals

- Claiming to measure actual in-match CS2 ping or the full Steam SDR relayed path.
- Recreating Steamworks `GetDirectPingToPOP` or `GetPingToDataCenter`.
- Treating A2S responses, UDP port errors, TCP connection times, or timeouts as ICMP RTT.
- Probing arbitrary user-entered IPs; version 1 targets only Valve relay metadata.
- IPv6 support in version 1. The current app parser only reads Valve `ipv4` relay fields; expand only after the source schema is verified and the domain model is deliberately extended.
- Adding a backend or desktop companion.
- Rewriting the existing map, Room database, or Advisor before the ICMP transport has been validated on a real Android device.

## 5. Approaches considered

### A. `InetAddress.isReachable()` — rejected

Android documents that `isReachable()` returns a Boolean and attempts ICMP first, then may fall back to TCP. It does not expose a measured RTT. It therefore cannot guarantee that a successful result is ICMP.

Reference: https://developer.android.com/reference/java/net/InetAddress#isReachable(int)

### B. Adopt an existing ICMP library unchanged — not selected

- `marsounjan/icmp4a` is Apache-2.0 and implements Android datagram ICMP sockets, IPv4/IPv6, and optional `Network` binding. Its only published release is 1.0.0 (2024-01-29); its issue tracker contains unresolved reports involving hangs and flow termination. The inspected implementation measures with wall-clock time, which is not the desired monotonic RTT clock.
  - https://github.com/marsounjan/icmp4a
  - https://github.com/marsounjan/icmp4a/releases
  - https://github.com/marsounjan/icmp4a/issues
- `compscidr/icmp` has a more active codebase and Android instrumented tests, but is GPL-3.0. The inspected Android/common implementation also contains a socket-close TODO and uses wall-clock timing. It is not suitable to add as an unreviewed production dependency.
  - https://github.com/compscidr/icmp
  - https://github.com/compscidr/icmp/blob/main/LICENSE

These projects are useful technical references, not dependencies approved by this design.

### C. A small internal Android ICMP adapter — recommended

Implement a narrowly scoped ICMP Echo client using Android's `android.system.Os` datagram ping-socket API:

- Open `AF_INET + SOCK_DGRAM + IPPROTO_ICMP`; do not open `SOCK_RAW`.
- Do not execute a shell `ping` process and do not add NDK/JNI code.
- A Linux/Android ping socket carries the **ICMP header and payload**, but not the IPv4 header, in the data returned by receive. Parse the buffer from the ICMP header; do not expect or skip a 20-byte IPv4 header.
- For `SOCK_DGRAM/IPPROTO_ICMP`, the Echo Identifier is associated with the socket's local port. The kernel sanitizes the outgoing Echo header, sets the identifier from that local socket identity, and recomputes the outgoing ICMP checksum. Do not depend on a caller-chosen identifier being preserved, and do not manually construct an IPv4 header or rely on a user-supplied checksum.
- Match a reply using all of: exact sender IPv4 address, ICMP type `ECHO_REPLY (0)`, code `0`, expected sequence number, and a per-request cryptographically random nonce in the payload. Keep at most one outstanding Echo request per socket. The kernel's ping-socket demultiplexing uses the socket identifier; the app-level sequence and nonce prevent stale or unrelated payloads from being accepted as the current sample.
- Capture send/receive times with a monotonic clock (`System.nanoTime()`), not wall-clock time.
- Use `Os.poll()` plus `StructPollfd` for receive readiness and timeout handling. Poll in short bounded slices and check coroutine cancellation between polls. Do **not** rely on `Os.setsockoptTimeval()`: Android added that method in API 29, while this app has `minSdk = 24`. `Os.poll()`, `StructPollfd`, and `Os.close()` are available from API 21.
- The worker that opens a file descriptor owns its full lifecycle: bind, send, poll, receive, and close. A cancellation callback on another thread must never close the descriptor while a native call may be using it. The owning worker closes it exactly once in `finally` using an `AtomicBoolean.compareAndSet(false, true)` close guard. A 100 ms maximum poll slice bounds cancellation-detection latency without cross-thread close races.
- Bind the unconnected file descriptor to the scan's captured Android `Network` before sending.

Android's own `iputils` ping implementation attempts `SOCK_DGRAM/IPPROTO_ICMP` before its privileged raw-socket fallback, and its receive parser uses a zero-length IP-header offset for ping sockets. This supports investigating the datagram ping-socket route, but does **not** prove that every Android OEM build permits this app UID to open it. Runtime permission/availability must be verified on actual devices. If the socket is denied, report provider-unavailable; do not silently fall back to raw sockets, TCP, A2S, or a shell command.

The existing manifest already declares `INTERNET` and `ACCESS_NETWORK_STATE`. This ICMP socket design requires **no new manifest permission**; that does not guarantee that the device kernel permits the app UID to create a ping socket.

References:
- Android AOSP ping implementation: https://android.googlesource.com/platform/external/iputils/+/refs/heads/master/ping.c
- Linux ping-socket semantics (ICMP identifier maps to the socket's local port; kernel sanitizes ID/checksum): https://openwall.info/wiki/people/segoon/ping
- Android `Os` API (including `poll` and the API-29 `setsockoptTimeval`): https://developer.android.com/reference/android/system/Os
- Android `StructPollfd` (API 21+): https://developer.android.com/reference/android/system/StructPollfd
- Android `Network.bindSocket(FileDescriptor)` (API 23+): https://developer.android.com/reference/android/net/Network#bindSocket(java.io.FileDescriptor)

### D. Scan-mode architecture — one transport, two policies (selected)

- **A. One exhaustive scan for every screen — rejected.** It would make the primary POP comparison wait on every Relay IP and would make a deep diagnostic operation the default user experience.
- **B. Two independent ICMP implementations — rejected.** It would duplicate socket lifecycle, packet validation, network binding, error handling, and RTT semantics, allowing the two screens to disagree or regress independently.
- **C. One shared ICMP transport with separate scan policies — selected.** Quick POP Scan chooses one explicitly disclosed Relay sample per POP; Full Relay Scan checks every distinct eligible Relay IP and computes the detailed summary. Both reuse the same target validation, packet parser, network snapshot, socket lifecycle, and result semantics. This provides a fast default experience without sacrificing a separate exhaustive diagnostic mode.

## 6. Proposed architecture

Keep the existing Valve SDR provider, scalar `PingEngine`, current Radar pipeline, and current measurement history intact. Add a separate ICMP measurement subsystem with two scan policies over one transport:

```
Valve SDR metadata
      |
      v
RelayTargetCatalog
  - validate numeric IPv4
  - deduplicate by IP (not IP:port)
  - preserve POP/Relay associations
      |
      +-----------------------------+
      |                             |
      v                             v
QuickPopScanPolicy            FullRelayScanPolicy
  - limited targets/POP         - all distinct valid IPs
  - quick deadline              - 3 attempts/IP
  - one-shot result             - 30s scan deadline
      |                             |
      +--------------+--------------+
                     v
             RelayIcmpScanEngine
              - captured Network
              - bounded concurrency
              - cancellation/deadline
                     |
                     v
            AndroidIcmpEchoClient
              - SOCK_DGRAM/IPPROTO_ICMP
              - validated Echo Reply
              - monotonic RTT
                     |
                     v
              Per-IP ICMP results
                     |
          +----------+-----------+
          |                      |
          v                      v
   Quick POP display      Full Relay detail +
   single-sample RTT      qualified POP median,
                          coverage, and attempts
```

Do not route these results through `PingEngine` or `SdrRepository.scanPops()`. The existing Valve provider and scalar pipeline remain independent. Both ICMP modes are user-triggered and share one single-flight transport. A Quick scan must never trigger a Full scan, and a Full scan must never trigger a Quick scan. If either mode is active, the other mode must show an explicit busy state rather than overlap or silently queue.

### 6.0 Scan modes

#### Quick POP Scan

- This is the fast comparison surface, intended to return an indicative result for each POP without testing every Relay IP.
- Select one eligible Relay IPv4 target per POP. Prefer the most recently responsive IP from a prior Full Relay Scan when such a result exists; otherwise use a deterministic eligible Relay from the current metadata. The exact deterministic fallback ordering must be implemented and unit-tested; it must not depend on map/UI order.
- A selected IP shared by multiple POPs is probed once globally and the result is associated with each selected POP.
- Use one Echo attempt per selected IP in the initial Quick policy. Do not derive jitter, packet loss, stability, or a POP median from this one-shot sample.
- Display the actual selected Relay IP and label the value **Quick ICMP Relay RTT** (or equivalent). Show that only one Relay was tested for that POP; do not imply that all Relay IPs were tested or that the sample is Valve's official POP ping or actual in-match CS2 ping.
- Rank POPs only by their valid quick samples. A no-reply result remains “No ICMP reply”; it does not mean that the POP or game server is offline.
- If a cached Quick result is shown before a refresh, display its age and stale/current state. A fresh Quick scan replaces it; cached data must never be presented as a newly measured result.
- Quick scan is manual user-triggered only in version 1. Its target count, concurrency, per-target timeout, and scan-wide deadline are separate from Full Relay Scan and must be tuned after Stage 0 transport proof and inspection of the current Relay catalogue. Do not reuse the Full scan's 30-second budget by default.

#### Full Relay Scan

- This is a separate, explicitly opened diagnostic section for users who want per-Relay detail.
- Probe every distinct eligible IPv4 address in the current Valve metadata, deduplicating by canonical IP globally while preserving all POP associations.
- Use the existing full-scan defaults: 3 Echo attempts per IP, 1,000 ms per attempt, 250 ms spacing, at most 4 concurrent target IPs, and a 30-second scan-wide deadline.
- Retain each IP's individual attempts, replies, RTT statistics, jitter, status, and POP associations.
- Produce the qualified per-POP median and coverage rules defined below; explicitly disclose targets skipped or stopped by the deadline.
- Full Relay Scan is manual user-triggered only and is never started by automatic refresh or background work.

#### Shared scan behavior

- The two policies share `RelayTargetCatalog`, `RelayIcmpScanEngine`, `AndroidIcmpEchoClient`, ICMP packet validation, and the per-IP result vocabulary.
- Only one ICMP scan of either mode may run at a time; starting one mode while the other is active is rejected or requires an explicit stop first. The modes must never overlap and compete for the same socket resources or network capacity.
- Scan mode and attempt policy are recorded with every result so Quick samples cannot be mistaken for Full-scan results or included in the Full POP median.

### 6.1 Target catalog

Create a deterministic catalog from the current `List<SdrPop>`:

- Parse each candidate as a numeric IPv4 literal only; never perform DNS lookup or accept a hostname in this pipeline.
- Canonicalize the numeric IPv4 address before deduplication. Use canonical IP as the unique probe key, not IP:port.
- Preserve every metadata association (`popId` and relay port) for display. If the same IP occurs under multiple POPs or multiple relay ports, probe it once globally per scan.
- ICMP Echo has no TCP/UDP destination port. Relay port remains metadata only and must not create another ICMP target.
- For production Relay catalog entries, accept only globally reachable unicast IPv4 destinations. Reject invalid, unspecified, private-use, shared CGNAT, loopback, link-local, multicast, broadcast, benchmarking, documentation, and other IANA special-purpose ranges whose registry entry is not globally reachable. The initial explicit denylist must include:
  - `0.0.0.0/8`;
  - RFC1918: `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`;
  - shared/CGNAT: `100.64.0.0/10`;
  - loopback: `127.0.0.0/8`;
  - link-local: `169.254.0.0/16`;
  - documentation: `192.0.2.0/24`, `198.51.100.0/24`, `203.0.113.0/24`;
  - benchmarking: `198.18.0.0/15`;
  - multicast: `224.0.0.0/4`;
  - reserved: `240.0.0.0/4`;
  - limited broadcast: `255.255.255.255/32`.
- Apply the current IANA IPv4 Special-Purpose Address Registry's **Globally Reachable** field for remaining special-purpose ranges, respecting any more-specific exceptions instead of blindly rejecting an entire aggregate block that has globally reachable sub-allocations.
- The Stage 0 loopback test deliberately bypasses `RelayTargetCatalog` and calls the low-level ICMP client directly with `127.0.0.1`. Production catalog filtering remains strict.

Reference: https://www.iana.org/assignments/iana-ipv4-special-registry

### 6.2 Android transport

Introduce a single-target abstraction (proposed name: `AndroidIcmpEchoClient`) and keep OS socket operations out of the ViewModel and UI.

**Network selection and lifecycle**

- Capture `ConnectivityManager.activeNetwork` once at scan start and retain that exact `Network` object for the entire scan.
- Require an active network with `NET_CAPABILITY_INTERNET` to start a production Relay scan. Capture `NET_CAPABILITY_VALIDATED` as diagnostic metadata, but do not use lack of validation by itself to mislabel an ICMP result as a socket failure. A captive portal or restricted network can still be tested; the diagnostic report must disclose the unvalidated state.
- Do **not** require `NET_CAPABILITY_NOT_VPN`. When a VPN is the active default network, it is part of the user's chosen route and the app should attempt the probe through that captured network. Record whether the active network is a VPN; do not bypass it or globally rebind the process.
- Bind each unconnected ICMP file descriptor to the captured `Network` using `Network.bindSocket(fd)`. Do not call `ConnectivityManager.bindProcessToNetwork()`.
- Register a default-network callback for the scan lifetime. If the captured default network is lost or replaced, stop the scan and mark unfinished targets `NETWORK_CHANGED`; do not relabel them `NO_ECHO_REPLY` and do not continue the same scan over a different network. A subsequent run must capture a new network and receive a new scan ID.
- Stage 0 must test Wi-Fi, mobile data, VPN active, and a Wi-Fi ↔ mobile network switch while a scan is in progress.

**Socket operation and cancellation**

- Use numeric Relay IPv4 values directly; no DNS resolution is needed.
- Use `Os.poll()` with a maximum 100 ms wait slice for receive readiness. After each poll, check coroutine cancellation and the monotonic scan deadline before receiving or sending another request.
- All operations on a file descriptor, including close, remain on its owning worker. Do not close a descriptor from a cancellation handler or another thread. Close exactly once in the owning worker's `finally` block using an `AtomicBoolean.compareAndSet(false, true)` close guard.
- If the OS rejects `SOCK_DGRAM/IPPROTO_ICMP` (for example, permission denied or protocol unavailable), expose the operation and exact errno. There is no protocol fallback in this provider.

**Initial scan budget**

- The full all-Relay scan is **manual user-triggered only** in version 1. It must not be invoked by the existing `autoRefreshEnabled` flow (currently enabled by default with a 60-second interval), a background worker, or a periodic refresh.
- Permit only one full ICMP scan at a time; do not overlap duplicate scans.
- Use an initial default of 3 Echo attempts per IP, a 1,000 ms per-attempt timeout, and 250 ms spacing between attempts. Keep these values configurable and tune only after device testing.
- Start with at most 4 concurrent target IPs.
- Enforce a **30-second scan-wide deadline**, measured monotonically from scan start. This is a hard budget, not 30 seconds per worker or per target.
- At the deadline, mark a target that has started but whose three-attempt cycle is incomplete as `DEADLINE_EXCEEDED`; mark targets that have not started as `SKIPPED_DEADLINE`. A user-initiated stop is `CANCELLED`, and a default-network change is `NETWORK_CHANGED`. These states are not interchangeable.

References:
- Android network-state guidance: https://developer.android.com/develop/connectivity/network-ops/reading-network-state
- Android `NetworkCapabilities`: https://developer.android.com/reference/android/net/NetworkCapabilities
- Android `Network.bindSocket(FileDescriptor)`: https://developer.android.com/reference/android/net/Network#bindSocket(java.io.FileDescriptor)

### 6.3 Result semantics

Each unique IP produces a `RelayIcmpResult` containing at least:

- canonical `relayIp` and all associated POP IDs;
- scan ID and measurement timestamp;
- per-attempt sequence, nonce correlation outcome, sent/completed state, and optional RTT;
- status: `RESPONDED` (at least one valid Echo Reply), `NO_ECHO_REPLY` (all attempts configured for the current scan policy completed without a valid Echo Reply), `INVALID_TARGET`, `NETWORK_UNAVAILABLE`, `SOCKET_UNAVAILABLE`, `SOCKET_ERROR`, `NETWORK_CHANGED`, `DEADLINE_EXCEEDED` (started but incomplete), `SKIPPED_DEADLINE` (never started), or `CANCELLED`;
- attempts sent, attempts completed, valid Echo Replies received, and timeout/error counts;
- individual RTT samples and min/average/max RTT when at least one valid reply exists;
- per-IP jitter under the rule below.

Only a matching Echo Reply yields an RTT sample. A timeout, an ICMP error, or an OS socket error is not a successful ping. A target that does not answer ICMP must be labelled “No ICMP reply”, not “server offline”.

**Jitter definition:** use the mean absolute RTT difference only between adjacent request indices when both adjacent requests received valid replies. For example, if attempts 1 and 3 reply but attempt 2 times out, do **not** calculate `abs(rtt3 - rtt1)`; those samples are not adjacent observations. Jitter remains `null` unless at least one adjacent successful pair exists. Do not pass a compressed list of successful RTTs to the existing `PingEngine.calculateJitter()` because that helper bridges gaps after failed attempts.

### 6.4 POP summary

For each POP in **Full Relay Scan**, calculate:

- **Per-IP average:** arithmetic mean of that IP's valid RTT samples.
- **Summary-eligible IP:** the target's full three-attempt cycle completed and at least 2 of its 3 Echo attempts received valid replies. A 1/3 IP remains visible in per-IP details and counts as a responding IP, but is not eligible for the POP median.
- **Median Relay RTT:** median of the per-IP averages for all summary-eligible, distinct IPs associated with that POP. Every eligible IP receives equal weight, whether it has 2/3 or 3/3 replies; do not weight one IP more heavily merely because it returned more packets. If no IP qualifies, the POP median is `null`.
- **Reply coverage:** number of distinct associated IPs with at least one valid Echo Reply divided by **all distinct metadata IPs associated with the POP**, including unprobed or deadline-skipped IPs.
- **Probe-completion coverage:** number of associated IPs whose full three-attempt cycle completed divided by all distinct metadata IPs associated with the POP.
- Display the qualified count as well, for example `Median 48 ms · 3/8 IPs qualified`, so partial scan coverage cannot be mistaken for complete POP coverage.
- Do not use the minimum as the POP score; it can make a POP look artificially good because of one unusually fast endpoint.
- Do not combine jitter values from different IPs. Keep jitter at the per-IP level.
- A shared IP is probed once globally, included once in each POP summary to which Valve metadata associates it, and counted once in scan-wide distinct-IP totals.
- Do not treat the number of Relay IPs as repeated time samples or use it to manufacture `HIGH` confidence.

The UI and Advisor must label the result as **ICMP Relay RTT** (or equivalent), not simply “CS2 in-game ping”. It must never be compared or averaged with Valve-native SDR metrics unless a later, explicit same-basis comparison is designed.

### 6.5 Persistence and presentation

After the transport spike passes:

- Keep `RelayIcmpResult` as the per-IP domain model and add dedicated Room entities for scan runs and per-IP Relay results; use a non-destructive migration from the current database version 6.
- Do not force a many-IP-per-POP result into the existing scalar `PingResult` row or the current one-row-per-POP cache.
- Reuse the repository's existing shared measurement vocabulary rather than creating duplicate type/source/provenance enums: add `MeasurementType.ICMP_RELAY_RTT`, `MeasurementSource.ANDROID_ICMP`, and a provenance value identifying a validated live ICMP Echo Reply. The per-IP Room entity remains separate to preserve target cardinality; POP summaries carry the shared measurement type/source/provenance.
- Add a dedicated Relay result status enum for states such as `NETWORK_CHANGED`, `DEADLINE_EXCEEDED`, `SKIPPED_DEADLINE`, and `CANCELLED`; do not overload the current `MeasurementState` to represent scan orchestration states.
- Keep the existing per-POP Valve SDR history and legacy A2S history separate. ICMP data must never be silently converted into `DIRECT_POP_RTT`, `RELAYED_DATACENTER_RTT`, or `GAME_SERVER_RTT`.
- On the separate Full Relay screen and POP detail, show every associated Relay IP, its port as metadata, RTT stats, attempts/replies, and status.
- On the primary Quick POP surface, show the one-shot quick RTT, chosen Relay IP, and explicit quick/single-sample label; do not show a median or claim Full coverage.
- On the Full Relay view, show the per-POP median, reply coverage, probe-completion coverage, and the number of summary-eligible IPs, with an explicit ICMP label.
- Keep the raw per-IP result available so an aggregate never hides a failed, partial, skipped, or unusually slow Relay.
- Quick POP and Full Relay scans are both manual-only in version 1 and must not be triggered by the existing automatic refresh timer.
- The Quick screen and Full Relay screen remain separate user experiences. Full Relay detail must not clutter or delay the primary Quick POP list.

## 7. Implementation stages and gates

### Stage 0 — transport proof (first deliverable)

Build an isolated diagnostic path that does not replace the production scan engine, mutate the existing measurement history, or change the Advisor.

Prove on an actual Android device:

1. The app UID can open and use `SOCK_DGRAM/IPPROTO_ICMP`; record the exact `Os.socket` outcome and errno if it fails.
2. Loopback Echo works by calling `AndroidIcmpEchoClient` directly with `127.0.0.1`, bypassing `RelayTargetCatalog` (which must reject loopback).
3. A known external IPv4 control target returns valid Echo Replies when ICMP is allowed.
4. At least one real Valve Relay IPv4 IP returns a matching Echo Reply, or is reported honestly as no ICMP response. No A2S or TCP fallback is permitted.
5. RTT is calculated from `System.nanoTime()` and agrees with an independent ICMP ping baseline performed against the same numeric target on the same device and same active connection. Compare at least 10 samples per method; on a stable Wi-Fi connection, require:
   `abs(appMedianMs - baselineMedianMs) <= max(10 ms, 20% of baselineMedianMs)`.
   Record variance/jitter as context; repeat the comparison if the connection changes or is visibly unstable.
6. Run the tests on Wi-Fi, mobile data, and with a VPN active. Record transport and whether the active default network is a VPN. Do not require `NET_CAPABILITY_NOT_VPN`.
7. Switch Wi-Fi ↔ mobile data while a scan is active; confirm the run terminates with `NETWORK_CHANGED`, not `NO_ECHO_REPLY`, and that a later scan captures the new network.
8. Test both a validated network and a network state with `NET_CAPABILITY_INTERNET` but without `NET_CAPABILITY_VALIDATED`; the latter must be disclosed in diagnostics rather than silently treated as a verified Internet path.
9. Verify deadline expiration, user cancellation, timeout, and cleanup. All active descriptors must be closed by their owning worker's `finally` path; no cross-thread close is allowed.

**Diagnostic report:** Stage 0 must include a copyable report in the diagnostic UI. Include app version, Android API level, device manufacturer/model, scan ID, target IPv4, active network transport(s), VPN-present flag, `INTERNET`/`VALIDATED` capability flags, poll/timeout settings, per-attempt sequence/result/RTT, aggregate RTT statistics, and the failing operation plus errno number/symbol when available. Do not include SSID, MAC address, subscriber identifiers, public client IP, or other unnecessary personal/network identifiers.

Stage 0 must not include Internet-dependent tests in GitHub Actions. CI should test pure packet/result logic using fakes; device-only tests run manually on the phone because hosted CI networks may block ICMP.

**Gate:** do not integrate the provider into the production Radar until the app can open the ping socket on the target device, validate actual Echo Reply packets, pass the numeric RTT comparison above, bind correctly across the tested network types, and demonstrate bounded cancellation/cleanup.

### Stage 1 — shared ICMP engine and scan policies

Implement the validated transport, shared result/domain layer, and two independent policies: Quick POP Scan (one selected Relay target per POP, one Echo attempt, explicitly single-sample) and Full Relay Scan (all distinct eligible Relay IPs with three attempts and the existing 30-second deadline). Keep the existing Valve provider and `PingEngine` untouched. Tune Quick's target selection and time budget using Stage 0 evidence and the actual metadata catalogue.

### Stage 2 — Room and separate UI integration

Persist Quick and Full results without conflating their scan modes; add a non-destructive Room migration for per-IP Relay results. Keep Quick POP Scan on the primary POP comparison surface and expose Full Relay Scan as a separate detail/diagnostics section. Show all Relay IPs, attempt details, the qualified Full-scan POP median, coverage, and stale/current provenance. Quick one-shot samples must never be included in the Full-scan median or Advisor history.

### Stage 3 — Advisor integration

Only after real-device measurements are validated, allow the Advisor to rank POPs using same-scan ICMP Relay medians. Keep recommendation basis explicit and never call the number actual in-match CS2 ping.

## 8. Acceptance criteria

- The target catalog accepts numeric IPv4 literals only and performs no DNS lookup.
- Production Relay targets are globally reachable unicast IPv4 addresses; the explicit special-purpose denylist and current IANA registry semantics are applied before socket creation.
- Stage 0 can call the low-level client directly for loopback without weakening production catalog filtering.
- The target catalog returns exactly one probe target per canonical Relay IPv4, while preserving all POP associations.
- A repeated IP with multiple relay ports or POP associations is probed once globally.
- Datagram ping-socket receive parsing expects an ICMP header plus payload and no IPv4 header.
- The implementation does not validate a caller-selected Echo Identifier; it validates sender IP, Echo Reply type/code, sequence, and random payload nonce. The kernel-managed ping-socket identifier and checksum behavior is respected.
- RTT is measured with a monotonic clock and is based only on a validated Echo Reply.
- Timeout handling uses `Os.poll()`/ `StructPollfd`, compatible with `minSdk = 24`; `Os.setsockoptTimeval()` is not used.
- File descriptor operations have a single worker owner and close exactly once in that owner's `finally`; no other thread closes a descriptor during poll/send/receive.
- Socket denial is visible and never hidden by a different protocol. No new manifest permission is added.
- No Echo Reply is not displayed as 0 ms or as proof that the Relay is offline.
- Quick results are one-attempt samples and expose no jitter, packet loss, stability score, or statistical POP median.
- `NO_ECHO_REPLY` is emitted only after all attempts configured for that scan mode completed without a valid reply.
- Per-IP min/average/max remain null without valid replies; jitter requires at least one adjacent pair of successful attempts and does not bridge failed attempts.
- Full Relay POP median includes only fully completed three-attempt IP probes with at least 2/3 replies; every eligible IP has equal weight.
- Reply coverage and probe-completion coverage both use the full distinct metadata-IP denominator; deadline-skipped targets are not silently removed from coverage.
- Shared IPs are probed once globally and included once per associated POP.
- A global 30-second scan deadline is enforced; deadline-exceeded, skipped-deadline, user-cancelled, and network-changed states remain distinct.
- VPN is not excluded by a `NOT_VPN` requirement; validation state is recorded, and default-network changes abort the scan with `NETWORK_CHANGED`.
- Quick POP and Full Relay scans are both manual-only and never run from the current auto-refresh timer or background periodic work.
- Quick POP probes at most one selected Relay IP per POP and records a one-shot sample; the UI does not claim jitter, loss, a statistical POP median, or full Relay coverage from it.
- Full Relay probes all distinct eligible metadata IPs once per scan, with three attempts per IP under the 30-second global deadline.
- Quick and Full use the same validated ICMP transport but distinct scan policies and separately labelled results; they cannot overlap.
- A Quick result is never included in the Full Relay POP median, historical Full result set, or Advisor inputs.
- Stage 0 produces a copyable diagnostic report without unnecessary personal/network identifiers.
- On a stable Wi-Fi baseline with at least 10 samples, app median RTT satisfies `abs(appMedian - baselineMedian) <= max(10 ms, 20% of baselineMedian)` against an independent ICMP ping to the same IP on the same device and connection.
- CI never relies on external ICMP availability.
- Shared measurement enums identify ICMP RTT consistently, while per-IP storage remains separate from scalar POP rows.
- Official Valve measurements, legacy A2S records, and new ICMP results remain distinguishable in code, storage, and UI.

## 9. Risks and explicit limitations

1. Some Relay IPs may filter or rate-limit ICMP. The result then describes ICMP reachability only, not whether CS2 can use the Relay.
2. Quick POP Scan uses only one selected Relay sample per POP. It is intentionally an indicative quick comparison, not a statistically robust POP median; the chosen IP and one-shot basis must remain visible.
3. Some Android OEM/kernel builds may deny unprivileged ping sockets to ordinary app UIDs. Stage 0 is a hard feasibility gate.
2. Some Android OEM/kernel builds may deny unprivileged ping sockets to ordinary app UIDs. Stage 0 is a hard feasibility gate.
3. ICMP may be deprioritized differently from UDP game traffic; ICMP RTT is a network diagnostic signal, not a guarantee of game latency.
4. A POP may expose multiple distinct Relay IPs, and one Relay IP may be shared by multiple POP metadata entries. Deduplication and coverage must remain visible.
5. A 30-second full-scan deadline intentionally means some of a large Relay catalogue may remain unprobed in a single run. The report and UI must expose skipped targets and the full catalogue denominator rather than implying full coverage.
6. A VPN, split-tunnel policy, captive portal, or network transition can change whether ICMP traffic reaches its destination. Network transport, VPN state, validation state, and network-change status must remain visible in diagnostics.
7. IPv6 is intentionally excluded until Valve's current metadata format and the app's parser/model support it.
8. The 2-of-3 reply threshold for POP-median eligibility is a first-version policy. It must remain explicit and testable; it can be revisited only with observed Stage 0/Stage 1 data, not silently changed.

## 10. Review items resolved

The 2026-12-20 review items are reflected in this revision:

1. **Android API compatibility:** no `Os.setsockoptTimeval`; timeout/cancellation uses API-21 `Os.poll` and `StructPollfd`.
2. **Ping-socket packet format:** ICMP header + payload only; no IPv4 header. Kernel-managed Identifier/local-port mapping and checksum are respected. Reply matching uses sender, type/code, sequence, and random payload nonce.
3. **Descriptor race:** short poll slices, one worker owns the descriptor lifecycle, cancellation is checked between polls, and only that worker closes in `finally`.
4. **Address filtering:** loopback test bypasses the production catalog; catalog validates numeric IPv4 and rejects non-globally reachable special-purpose ranges, including RFC1918 and CGNAT.
5. **Scan budget:** explicit 30-second global deadline; `DEADLINE_EXCEEDED`, `SKIPPED_DEADLINE`, `CANCELLED`, and `NETWORK_CHANGED` are distinct. Coverage denominators use the full metadata catalogue.
6. **Statistics:** POP median uses per-IP averages from fully completed 3-attempt probes with at least 2 replies; all eligible IPs have equal weight. Jitter only uses adjacent successful attempts. Shared IP handling is explicit.
7. **Network state:** VPN is allowed as the active default route; `VALIDATED` is diagnostic, not a hard gate. A network change terminates the scan distinctly.
8. **Automatic refresh:** the full Relay scan is manual-only and single-flight.
9. **Stage 0 evidence:** numeric baseline tolerance and copyable diagnostic report are specified.
10. **Existing type system:** extend shared measurement enums for ICMP; keep the per-IP Room model separate because the current `PingResult` is scalar per POP.

## 11. Implementation decision

The product will expose both **Quick POP Scan** and a separate **Full Relay Scan**. They share the validated ICMP transport and per-IP measurement semantics, but have different target-selection and scheduling policies. Quick is a single-sample indicative comparison; Full is the exhaustive diagnostic mode with per-IP details and qualified POP aggregation.

The first implementation plan covers **Stage 0 only**: an isolated transport diagnostic path. It must not integrate ICMP into the production Radar pipeline, add Room entities/migrations, change the Advisor, or implement either production scan UI. Stage 0 must pass its real-device gate before Stage 1 is planned.
