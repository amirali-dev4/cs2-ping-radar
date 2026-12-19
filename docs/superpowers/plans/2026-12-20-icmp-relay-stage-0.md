# Android ICMP Stage 0 Transport Proof Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build an isolated, user-runnable Android diagnostic that proves whether the app UID can send and validate real ICMP Echo traffic through the captured Android default network, without changing the production Radar measurement path.

**Architecture:** Add a small ICMP package under `core/network/icmp` with pure packet/IPv4 logic, a testable socket-platform boundary, an Android `SOCK_DGRAM/IPPROTO_ICMP` implementation, and a diagnostic runner. Expose that runner through a temporary Stage 0 screen reachable from Settings. The screen reads existing SDR POP metadata but does not write measurement history, add Room schema, or route results through the current `PingEngine`.

**Tech Stack:** Kotlin, Android `android.system.Os`, `ConnectivityManager` / `Network`, Kotlin coroutines, Jetpack Compose, existing JUnit/Robolectric test dependencies.

**Spec:** `docs/superpowers/specs/2026-12-20-icmp-relay-rtt-design.md`

## Global Constraints

- Android is the only active target; preserve the existing `minSdk = 24`.
- Use `AF_INET + SOCK_DGRAM + IPPROTO_ICMP`; do not use `SOCK_RAW`, NDK/JNI, shell `ping` inside the app, `InetAddress.isReachable()`, A2S, TCP timing, or protocol fallback.
- Parse received data as an ICMP header plus payload; do not skip an IPv4 header.
- Do not depend on a caller-selected Echo Identifier or checksum; the kernel manages those for ping sockets.
- Match replies by exact source IPv4, Echo Reply type/code, sequence number, and per-request random nonce.
- Measure RTT with `System.nanoTime()`; do not use wall-clock time for durations.
- Use `Os.poll()` and `StructPollfd` in poll slices no longer than 100 ms. Do not use `Os.setsockoptTimeval()`.
- One worker owns each file descriptor from open through bind/send/poll/receive/close. Close once in that worker's `finally`; never close from a cancellation callback or another thread.
- Bind each socket to the exact `Network` captured at diagnostic start. Do not call `bindProcessToNetwork()` and do not reject an active VPN.
- Record `NET_CAPABILITY_INTERNET` and `NET_CAPABILITY_VALIDATED` separately. Lack of validation is diagnostic context, not proof of socket failure.
- If the default network is lost or replaced mid-run, terminate unfinished work as `NETWORK_CHANGED`; do not report those targets as `NO_ECHO_REPLY`.
- Loopback `127.0.0.1` is allowed only by calling the low-level Stage 0 client directly. Production Relay target validation must continue to reject loopback.
- Add no manifest permissions and no new dependencies.
- Do not modify `PingEngine`, `PopMeasurementProvider`, `ValveSdrMeasurementProvider`, the production scan path in `RadarViewModel`, `SdrRepository.scanPops()`, Room entities/DAOs/migrations, or `SmartServerAdvisor`.
- Do not add Internet-dependent ICMP tests to GitHub Actions/CI. CI tests must use fakes; actual external/Valve Relay tests run on the user's Android device.

## Review Focus

1. **Unrelated or malformed Echo replies:** short packets, wrong sender, wrong type/code, wrong sequence, or wrong nonce must never produce an RTT. Test each rejection.
2. **OS/kernel denial:** `Os.socket` permission/protocol errors must be reported with operation and errno; no alternate protocol may be attempted. Test permission-denied and protocol-unavailable outcomes.
3. **Network changes and VPN:** a lost/replaced default network must cancel the scan as `NETWORK_CHANGED`; an active VPN must remain eligible. Test both.
4. **Internet capability without validation:** retain both capability flags and allow the diagnostic report to disclose the unvalidated state instead of collapsing it into a socket error. Test it.
5. **Cancellation during polling:** cancellation/deadline must be observed within a bounded poll slice and the owning worker must close the descriptor exactly once. Test close count and poll bounds.

---

### Task 1: Pure ICMP packet and IPv4 target rules

**Files:**
- Create: `app/src/main/java/com/example/core/network/icmp/IcmpProbeModels.kt`
- Create: `app/src/main/java/com/example/core/network/icmp/IcmpEchoPacketCodec.kt`
- Create: `app/src/main/java/com/example/core/network/icmp/Ipv4TargetPolicy.kt`
- Test: `app/src/test/java/com/example/core/network/icmp/IcmpEchoPacketCodecTest.kt`
- Test: `app/src/test/java/com/example/core/network/icmp/Ipv4TargetPolicyTest.kt`

**Interfaces:**
- Produces `IcmpEchoPacketCodec.buildEchoRequest(sequence: Int, nonce: ByteArray): ByteArray`.
- Produces `IcmpEchoPacketCodec.parseEchoReply(packet: ByteArray, expectedSequence: Int, expectedNonce: ByteArray): ParsedIcmpEchoReply?`.
- Produces `Ipv4TargetPolicy.parseNumericIpv4(value: String): Inet4Address?` and `Ipv4TargetPolicy.isEligibleRelayTarget(value: String): Boolean`.
- `ParsedIcmpEchoReply` contains only validated packet fields needed by the probe client; source address is validated by the client against the socket's sender address.

- [ ] **Step 1: Write packet codec tests first.** Cover request type/code, sequence and nonce placement; successful Echo Reply parsing; and rejection of truncated packets, non-Reply type, non-zero code, wrong sequence, and wrong nonce. Assert the ICMP header starts at byte offset zero (no IPv4-header offset).
- [ ] **Step 2: Run the focused tests and verify they fail for the missing codec.**

  Run: `./gradlew :app:testDebugUnitTest --tests "com.example.core.network.icmp.IcmpEchoPacketCodecTest" --console=plain`

  Expected: FAIL because the codec is not implemented.
- [ ] **Step 3: Implement the packet codec.** Write only the ICMP header and payload; leave identifier/checksum behavior to the ping-socket kernel. Generate a cryptographically random nonce at the caller, not from a fixed constant.
- [ ] **Step 4: Add IPv4 target-policy tests.** Cover strict four-octet numeric parsing, malformed values, private/CGNAT/loopback/link-local/documentation/benchmarking/multicast/reserved ranges, and a globally reachable address. Verify loopback parses as IPv4 but is rejected by the production Relay policy.
- [ ] **Step 5: Implement `Ipv4TargetPolicy`.** Never use hostname resolution. Apply the spec's explicit denylist and IANA globally-reachable semantics; keep the Stage 0 loopback bypass outside this production policy.
- [ ] **Step 6: Run both focused test classes and commit.**

  Run: `./gradlew :app:testDebugUnitTest --tests "com.example.core.network.icmp.IcmpEchoPacketCodecTest" --tests "com.example.core.network.icmp.Ipv4TargetPolicyTest" --console=plain`

  Expected: PASS.

### Task 2: Android datagram ping-socket client

**Files:**
- Create: `app/src/main/java/com/example/core/network/icmp/IcmpSocketPlatform.kt`
- Create: `app/src/main/java/com/example/core/network/icmp/AndroidIcmpSocketPlatform.kt`
- Create: `app/src/main/java/com/example/core/network/icmp/AndroidIcmpEchoClient.kt`
- Test: `app/src/test/java/com/example/core/network/icmp/AndroidIcmpEchoClientTest.kt`

**Interfaces:**
- `IcmpSocketPlatform` isolates open, network-bind, send, poll, receive, and close operations so JVM tests can supply a fake.
- `ReceivedIcmpDatagram` contains raw ICMP bytes and the numeric sender IPv4 address returned by `recvfrom`.
- `AndroidIcmpEchoClient.probe(target: Inet4Address, network: Network, timeoutMs: Long): IcmpAttemptResult` performs one Echo attempt.
- `IcmpAttemptResult` distinguishes a validated response, timeout, network change/cancellation, socket unavailable, and socket error. Failures retain the operation and errno when available.

- [ ] **Step 1: Write fake-platform client tests.** Verify successful RTT uses an injected monotonic clock; wrong sender is ignored; wrong packet contents are ignored; no reply becomes timeout; socket-open and bind errors preserve their operation/errno; and no fallback operation is invoked.
- [ ] **Step 2: Add cancellation/resource tests.** Simulate repeated 100 ms poll slices, cancel while waiting, and assert the fake descriptor is closed exactly once by the owning worker. Assert no poll call exceeds 100 ms.
- [ ] **Step 3: Run the client tests and confirm they fail before implementation.**

  Run: `./gradlew :app:testDebugUnitTest --tests "com.example.core.network.icmp.AndroidIcmpEchoClientTest" --console=plain`

  Expected: FAIL because the client/platform boundary is not implemented.
- [ ] **Step 4: Implement the Android socket adapter.** Open only `Os.socket(AF_INET, SOCK_DGRAM, IPPROTO_ICMP)`; bind the resulting descriptor with the captured `Network.bindSocket(fd)`; send the ICMP Echo datagram; use `Os.poll()` / `StructPollfd`; receive with `Os.recvfrom()`; and close with `Os.close()`.
- [ ] **Step 5: Implement the single-target client.** Run socket operations on one IO worker, validate exact sender/type/code/sequence/nonce, calculate RTT from `System.nanoTime()`, poll in <=100 ms slices, check cancellation between slices, and close once in the owning worker's `finally` block with an atomic close guard.
- [ ] **Step 6: Run focused client tests and commit.**

  Run: `./gradlew :app:testDebugUnitTest --tests "com.example.core.network.icmp.AndroidIcmpEchoClientTest" --console=plain`

  Expected: PASS.

### Task 3: Captured default-network context and change detection

**Files:**
- Create: `app/src/main/java/com/example/core/network/icmp/IcmpNetworkSnapshot.kt`
- Create: `app/src/main/java/com/example/core/network/icmp/IcmpNetworkMonitor.kt`
- Test: `app/src/test/java/com/example/core/network/icmp/IcmpNetworkMonitorTest.kt`

**Interfaces:**
- `IcmpNetworkSnapshot` records the captured `Network`, transport names, `hasInternetCapability`, `isValidated`, and `isVpn`. It must not contain SSID, BSSID, MAC, subscriber identifiers, or public client IP.
- `IcmpNetworkMonitor.captureDefaultNetwork(): IcmpNetworkSnapshot` captures the active default network exactly once per run.
- `IcmpNetworkMonitor.observeDefaultNetworkChanges(captured: IcmpNetworkSnapshot, onChanged: () -> Unit): AutoCloseable` reports loss/replacement of the captured default network.

- [ ] **Step 1: Write fake-monitor tests.** Cover Wi-Fi, cellular, VPN, no active network, INTERNET without VALIDATED, and a default-network replacement/loss event.
- [ ] **Step 2: Verify tests fail before implementation.**

  Run: `./gradlew :app:testDebugUnitTest --tests "com.example.core.network.icmp.IcmpNetworkMonitorTest" --console=plain`

  Expected: FAIL because the network monitor is not implemented.
- [ ] **Step 3: Implement the snapshot and Android monitor.** Use `ConnectivityManager.activeNetwork`, `getNetworkCapabilities()`, and a default-network callback. Record VPN as a transport flag; do not require `NET_CAPABILITY_NOT_VPN`. Do not rebind the process.
- [ ] **Step 4: Implement network-change termination.** If the captured default network is lost or a different default becomes available, notify the diagnostic runner to stop unfinished work as `NETWORK_CHANGED`.
- [ ] **Step 5: Run focused network-monitor tests and commit.**

  Run: `./gradlew :app:testDebugUnitTest --tests "com.example.core.network.icmp.IcmpNetworkMonitorTest" --console=plain`

  Expected: PASS.

### Task 4: Stage 0 diagnostic runner and privacy-safe report

**Files:**
- Create: `app/src/main/java/com/example/core/network/icmp/IcmpDiagnosticRunner.kt`
- Create: `app/src/main/java/com/example/core/network/icmp/IcmpDiagnosticReport.kt`
- Test: `app/src/test/java/com/example/core/network/icmp/IcmpDiagnosticRunnerTest.kt`

**Interfaces:**
- `IcmpDiagnosticRunner.run(pops: List<SdrPop>): Flow<IcmpDiagnosticEvent>` emits phase/progress/result events for loopback, external control, and one eligible Valve Relay target.
- `IcmpDiagnosticReport.toCopyableText(): String` serializes the required diagnostic fields without personally identifying network data.
- The runner consumes the shared `AndroidIcmpEchoClient`, `IcmpNetworkMonitor`, and `Ipv4TargetPolicy`; it does not depend on `PingEngine` or persist to Room.

- [ ] **Step 1: Write runner tests with fake client/network.** Verify loopback is sent directly to the low-level client even though the production Relay validator rejects it; external and Valve targets must pass numeric/global target validation; missing eligible Valve Relay is reported clearly; and no TCP/A2S fallback can be emitted.
- [ ] **Step 2: Write report tests.** Assert inclusion of app version, Android API, manufacturer/model, scan ID, target IP, transports, VPN/INTERNET/VALIDATED flags, poll/timeout settings, per-attempt sequence/result/RTT, aggregate statistics, and failing operation/errno. Assert exclusion of SSID, BSSID/MAC, subscriber identifiers, and public client IP.
- [ ] **Step 3: Implement the diagnostic runner.** Run a loopback test directly, then a known external IPv4 control target (initial default `1.1.1.1`), then one eligible Valve Relay IPv4 found in the already cached `SdrPop` metadata. Collect at least 10 app attempts for a target used in the independent baseline comparison. Never resolve hostnames or change protocols.
- [ ] **Step 4: Implement bounded run control.** Support manual cancellation, per-attempt timeout, network-change termination, and proper monitor/coroutine cleanup. Loopback may still run without Internet capability; external and Valve phases must disclose/skip when no active INTERNET-capable network exists.
- [ ] **Step 5: Run focused runner/report tests and commit.**

  Run: `./gradlew :app:testDebugUnitTest --tests "com.example.core.network.icmp.IcmpDiagnosticRunnerTest" --console=plain`

  Expected: PASS.

### Task 5: Isolated Stage 0 screen and Settings entry point

**Files:**
- Create: `app/src/main/java/com/example/features/diagnostics/icmp/IcmpDiagnosticsViewModel.kt`
- Create: `app/src/main/java/com/example/features/diagnostics/icmp/IcmpDiagnosticsScreen.kt`
- Modify: `app/src/main/java/com/example/MainActivity.kt`
- Modify: `app/src/main/java/com/example/features/settings/SettingsScreen.kt`
- Modify: `app/src/main/res/values/strings.xml`
- Modify: `app/src/main/res/values-fa/strings.xml`
- Test: `app/src/test/java/com/example/features/diagnostics/icmp/IcmpDiagnosticsScreenTest.kt` (only if the existing Compose/Robolectric test setup supports the required host APIs; otherwise cover the ViewModel state transitions with a unit test).

**Interfaces:**
- Add `RadarRoutes.ICMP_DIAGNOSTICS` and a Settings entry callback `onOpenIcmpDiagnostics: () -> Unit`.
- `IcmpDiagnosticsScreen` receives the already loaded `List<SdrPop>`, a back callback, and its dedicated Stage 0 ViewModel.
- The diagnostic screen exposes a manual Run/Stop action, per-phase status/results, a copy-report action, and a visible explanation that the screen is experimental and not the production Radar measurement.

- [ ] **Step 1: Add localized string resources.** Include screen title, experimental warning, Run/Stop, Loopback, External control, Valve Relay, network capability labels, copy-report label, and report-copied feedback in English and Persian.
- [ ] **Step 2: Add a Settings navigation entry and dedicated route.** Link from Settings to the Stage 0 diagnostics route; pass existing loaded POP metadata to the screen. Do not modify `RadarViewModel`'s current scan or auto-refresh behavior.
- [ ] **Step 3: Implement the dedicated ViewModel.** Own only the diagnostic runner job/state; prevent duplicate runs; expose stop/cancel; release callback registrations on completion and clearing.
- [ ] **Step 4: Implement the diagnostic screen.** Display captured network attributes, each target's per-attempt results and summary, socket errors with operation/errno, and a copyable privacy-safe report. Do not add the Quick POP or Full Relay production UI in Stage 0.
- [ ] **Step 5: Add a screen/ViewModel test for idle, running, completed, failed, and cancelled states, then run it.**
- [ ] **Step 6: Commit the isolated diagnostic UI.**

### Task 6: Build verification and real-device acceptance

**Files:**
- No new production files. Update the Stage 0 diagnostic implementation only if a preceding acceptance test fails.

- [ ] **Step 1: Run the full local test suite.**

  Run: `./gradlew :app:testDebugUnitTest --console=plain`

  Expected: PASS. No test may require a public host to answer ICMP.
- [ ] **Step 2: Build the debug APK.**

  Run: `./gradlew :app:assembleDebug --console=plain`

  Expected: BUILD SUCCESSFUL.
- [ ] **Step 3: Install the APK on the target Android phone and run Loopback, External control, and at least one Valve Relay diagnostic.** Confirm the app reports socket denial/no reply honestly and never substitutes another protocol.
- [ ] **Step 4: Compare at least 10 app samples with at least 10 independent ICMP ping samples to the exact same numeric target on the same phone and same active network.** Use a separate terminal/ADB ping for the baseline, not the app's own result. On stable Wi-Fi, verify `abs(appMedianMs - baselineMedianMs) <= max(10 ms, 20% of baselineMedianMs)`.
- [ ] **Step 5: Repeat the diagnostic on Wi-Fi, mobile data, and with VPN active.** Record transport, VPN, INTERNET, and VALIDATED flags. Also verify the INTERNET-but-not-VALIDATED state when available.
- [ ] **Step 6: Change Wi-Fi ↔ mobile data while a diagnostic is active.** Verify unfinished attempts become `NETWORK_CHANGED`, not `NO_ECHO_REPLY`; then start a new run and confirm it captures the new network.
- [ ] **Step 7: Exercise stop/cancellation and timeout while polling.** Confirm the run stops promptly and each socket descriptor is closed once by its owning worker. Check Logcat for descriptor leaks or uncaught native exceptions.
- [ ] **Step 8: Review the copyable report for completeness and privacy.** Ensure it contains the fields in the spec and contains no SSID, BSSID/MAC, subscriber identifier, or public client IP.
- [ ] **Step 9: Stop at the Stage 0 gate.** Do not integrate into Radar, add Room schema, or implement Quick POP / Full Relay production screens until the real-device acceptance results are reviewed and Stage 1 is planned separately.

---

## Stage 0 Exit Gate

Stage 0 passes only when all of the following are true on the target phone:

- The app UID can open and use `SOCK_DGRAM/IPPROTO_ICMP`, or the report establishes a reproducible OS denial that rules out this transport on that device.
- Loopback Echo Reply is validated using the direct low-level path.
- External control and at least one Valve Relay target produce honest results; any no-reply state is not treated as offline.
- The app median agrees with an independent same-device ICMP baseline within the spec's stable-Wi-Fi tolerance.
- Network binding and `NETWORK_CHANGED` behavior are correct for the tested Wi-Fi, mobile, and VPN cases.
- Cancellation and timeout are bounded, and descriptors are closed exactly once.
- The diagnostic report is complete and privacy-safe.

A failed gate means stop and reassess the transport before production integration. It does not authorize restoring the deprecated A2S path or silently switching to TCP.
