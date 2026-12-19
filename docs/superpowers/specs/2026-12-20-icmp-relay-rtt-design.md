# Android ICMP Relay RTT — Design Specification

**Date:** 2026-12-20  
**Repository baseline:** `main` at `a5a602fe7f7603087de30db08d978b01f7763c38`  
**Design branch:** `design/icmp-relay-rtt`

## 1. Intent

Measure the real ICMP Echo round-trip time from the Android device's active network to every distinct IPv4 Relay IP currently supplied by Valve's CS2 Steam Datagram Relay (SDR) configuration. Show the result per IP and provide a carefully labelled per-POP summary.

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

1. Send actual ICMP Echo Requests from the Android app to every distinct valid IPv4 Relay IP in the current Valve metadata.
2. Measure RTT only after receiving a matching ICMP Echo Reply from the target IP.
3. Display and retain each target IP's own result, attempts, replies, and RTT statistics.
4. Avoid duplicate probes when the same IP appears in multiple relay records or POPs.
5. Produce a per-POP summary using only valid ICMP results, with explicit coverage (responsive IPs / unique IPs).
6. Bind probes to the Android `Network` selected at the beginning of a scan; do not globally rebind the process.
7. Keep this measurement type separate from official Valve SDR readings and legacy A2S data.
8. Bound concurrency, timeouts, resource lifetime, and cancellation.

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
- Use an ICMP Echo identifier/sequence strategy and validate the sender address, Echo Reply type, and sequence before accepting a response.
- Capture send/receive times with a monotonic clock (`System.nanoTime()`), not wall-clock time.
- Close every file descriptor in `finally`, including timeout, exception, and cancellation paths.
- Bind the unconnected file descriptor to the scan's captured Android `Network` before sending.

Android's own `iputils` ping implementation attempts `SOCK_DGRAM/IPPROTO_ICMP` before its privileged raw-socket fallback. This supports investigating the datagram ping-socket route, but does **not** prove that every Android OEM build permits this app UID to open it. Runtime permission/availability must be verified on actual devices. If the socket is denied, report provider-unavailable; do not silently fall back to raw sockets, TCP, A2S, or a shell command.

References:
- Android AOSP ping implementation: https://android.googlesource.com/platform/external/iputils/+/refs/heads/master/ping.c
- Android `Network.bindSocket(FileDescriptor)` (API 23+): https://developer.android.com/reference/android/net/Network#bindSocket(java.io.FileDescriptor)

## 6. Proposed architecture

Keep the existing Valve SDR provider and scalar `PingEngine` intact. Add a separate, multi-target ICMP path:

```
Valve SDR metadata
      |
      v
RelayTargetCatalog
  - validate IPv4
  - deduplicate by IP (not IP:port)
  - preserve POP/Relay associations
      |
      v
RelayIcmpScanEngine
  - capture active Android Network once
  - bounded parallel workers
  - cancellation and scan deadline
      |
      v
AndroidIcmpEchoClient
  - SOCK_DGRAM / IPPROTO_ICMP
  - validate Echo Reply
  - monotonic RTT
      |
      v
Per-IP RelayIcmpResult
      |
      +----> POP summary (median of per-IP average RTTs + coverage)
      |
      +----> per-Relay-IP detail UI and history
```

### 6.1 Target catalog

Create a deterministic catalog from the current `List<SdrPop>`:

- Validate each candidate as a numeric IPv4 address; do not perform DNS lookups.
- Use canonical IP as the unique probe key.
- Preserve all metadata associations (`popId` and relay port) for display.
- Probe a repeated IP only once per scan, even if it is listed with different ports or in multiple POPs.
- Treat the port as metadata only. ICMP Echo does not target a TCP/UDP port.
- Reject invalid, unspecified, loopback, link-local, multicast, and broadcast targets before opening a socket.

### 6.2 Android transport

Introduce a single-target abstraction (proposed name: `AndroidIcmpEchoClient`) and keep OS socket operations out of the ViewModel and UI.

- Capture `ConnectivityManager.activeNetwork` once at scan start. A missing network or unavailable Internet-capable network produces a typed unavailable result.
- Bind each unconnected ICMP file descriptor to that captured `Network` using `Network.bindSocket(fd)`.
- Do not call `ConnectivityManager.bindProcessToNetwork()`.
- Use numeric Relay IPv4 values directly; no DNS resolution is needed.
- Use an initial default of 3 Echo attempts per IP, a 1,000 ms per-attempt timeout, and a 250 ms spacing between attempts. Keep these values configurable and tune them after device testing.
- Start with at most 4 concurrent target IPs. Cancellation must stop pending work and close active sockets.
- Keep a scan-level deadline so a large or mostly non-responsive Relay list cannot block the UI indefinitely.

If the OS rejects `SOCK_DGRAM/IPPROTO_ICMP` (for example, permission denied or protocol unavailable), expose the exact capability/error state. There is no protocol fallback in this provider.

### 6.3 Result semantics

Each unique IP produces a `RelayIcmpResult` containing at least:

- canonical `relayIp` and associated POP IDs;
- scan ID and measurement timestamp;
- status: success, no Echo Reply, invalid target, network unavailable, socket unavailable/error, or cancelled;
- attempts sent and valid Echo Replies received;
- individual RTT samples and min/average/max RTT;
- jitter only when at least two valid samples exist;
- reply rate / timeout count, without calling an ICMP-filtered target “offline”.

Only a matching Echo Reply yields an RTT sample. An ICMP error or timeout is not a successful ping. A target that refuses ICMP must be labelled “No ICMP reply”, not “server offline”.

### 6.4 POP summary

For each POP, calculate:

- **Median Relay RTT:** median of the per-IP average RTT values for successful, distinct Relay IPs associated with that POP.
- **Coverage:** successful unique Relay IPs / total unique Relay IPs associated with that POP.
- Do not use the minimum as the POP score; it can make a POP look artificially good because of one unusually fast endpoint.
- Do not combine jitter values from different IPs. Keep jitter at the per-IP level.
- Do not treat the number of Relay IPs as repeated time samples or use it to manufacture HIGH confidence.

The UI and Advisor must label the result as **ICMP Relay RTT** (or equivalent), not simply “CS2 in-game ping”. It must never be compared or averaged with Valve-native SDR metrics unless a later, explicit same-basis comparison is designed.

### 6.5 Persistence and presentation

After the transport spike passes:

- Add dedicated Room entities for scan runs and per-IP Relay results; use a non-destructive migration from the current database version 6.
- Store each scan's unique IP result once and preserve its POP associations for historical display.
- Keep the existing per-POP Valve SDR history and legacy A2S history separate.
- On the POP detail screen, show every associated Relay IP, its port as metadata, RTT stats, attempts/replies, and status.
- On the world map/home summary, show the per-POP median and coverage, with an explicit ICMP label.
- Keep the raw per-IP result available so an aggregate never hides a failed or unusually slow Relay.

## 7. Implementation stages and gates

### Stage 0 — transport proof (first deliverable)

Build an isolated diagnostic path that does not replace the production scan engine, mutate the existing measurement history, or change the Advisor.

Prove on an actual Android device:
1. the app UID can open and use the datagram ICMP socket;
2. loopback Echo works;
3. a known external IPv4 target returns correctly when ICMP is allowed;
4. a Valve Relay IP produces a real Echo Reply or an honest no-reply result;
5. the measured RTT agrees reasonably with another ICMP ping performed on the same connection;
6. Wi-Fi/mobile network binding is correct;
7. timeout, cancellation, and socket cleanup work.

Stage 0 must not include internet-dependent tests in GitHub Actions. CI should test pure packet/result logic using fakes; device-only tests run manually on the phone because hosted CI networks may block ICMP.

**Gate:** do not integrate the provider into the production Radar until the device evidence confirms valid replies and stable RTT timing.

### Stage 1 — all-Relay scan

Implement target deduplication, bounded scanning of all distinct IPv4 Relay IPs, per-IP result models, and deterministic POP summaries. Keep the existing Valve provider untouched.

### Stage 2 — Room and UI integration

Persist per-IP results with a schema migration; display all Relay IPs in POP detail and median/coverage in map/home. Add explicit measurement provenance and stale/current status.

### Stage 3 — Advisor integration

Only after real-device measurements are validated, allow the Advisor to rank POPs using same-scan ICMP Relay medians. Keep recommendation basis explicit and never call the number actual in-match CS2 ping.

## 8. Acceptance criteria

- The target catalog returns exactly one probe target per canonical Relay IPv4, while preserving all POP associations.
- A repeated IP with multiple relay ports is probed once.
- Invalid/non-public address classes are rejected before socket creation.
- Every RTT is based on a validated Echo Reply and monotonic elapsed time.
- Socket denial is visible and never hidden by a different protocol.
- No Echo Reply is not displayed as 0 ms or as proof that the Relay is offline.
- Per-IP min/average/max and jitter are null when there are not enough valid samples.
- POP median and coverage are deterministic and tested, including duplicate/shared IP cases.
- Scans are bounded, cancellable, and leak no file descriptors.
- Wi-Fi/mobile route binding uses the captured Android `Network`.
- CI never relies on external ICMP availability.
- Official Valve measurements, legacy A2S records, and new ICMP results remain distinguishable in code, storage, and UI.

## 9. Risks and explicit limitations

1. Some Relay IPs may filter or rate-limit ICMP. The result then describes ICMP reachability only, not whether CS2 can use the Relay.
2. Some Android OEM/kernel builds may deny unprivileged ping sockets to ordinary app UIDs. Stage 0 is a hard feasibility gate.
3. ICMP may be deprioritized differently from UDP game traffic; ICMP RTT is a network diagnostic signal, not a guarantee of game latency.
4. A POP may expose multiple distinct Relay IPs, and one Relay IP may be shared by multiple POP metadata entries. Deduplication and coverage must remain visible.
5. IPv6 is intentionally excluded until Valve's current metadata format and the app's parser/model support it.

## 10. Decision requested

Approve or amend this design before implementation. The first implementation plan will cover **Stage 0 only**. Production integration will remain gated on successful real-device evidence.
