# CS2 Ping Radar — ICMP Stage 2 Design

**Date:** 2026-12-25  
**Status:** Proposed for user approval  
**Base:** `main` at `9766c0f5479936febdb85880784c0937b631a07a`  
**Scope:** Room persistence and separate Quick POP / Full Relay UI integration

## 1. Intent

Stage 2 turns the validated Stage 1 ICMP scan engine and its Quick POP / Full Relay policies into user-visible, persistent product features.

The user must be able to run Quick POP Scan manually from the primary POP comparison surface, inspect its explicitly one-shot per-POP measurements, run Full Relay Scan manually on a separate screen, and inspect every Relay IP and its detailed attempt outcomes. Results must remain distinguishable from official Valve SDR measurements and the legacy A2S data.

The goal is not to claim actual in-match CS2 ping. ICMP Relay RTT is a network diagnostic measurement against a Relay IPv4 address.

## 2. Current codebase facts

- `RadarDatabase` is Room version 6. It currently registers `SdrPopEntity`, `CachedPingEntity`, `PingHistoryEntity`, and `RouteSnapshotEntity`.
- `cached_pings` has `popId` as its primary key and therefore stores one scalar result per POP. It cannot safely represent multiple Relay IP results for one POP.
- `ping_history` is the established history path for Valve/game measurement records. The official history DAO queries explicitly whitelist `DIRECT_POP_RTT`, `RELAYED_DATACENTER_RTT`, and `GAME_SERVER_RTT`.
- `MeasurementType.isValidForRecommendations` is an explicit allowlist. It currently excludes ICMP and must continue to do so during Stage 2.
- `SdrRepository` and `RadarViewModel` own the existing Valve-native measurement pipeline. The home button `Start Ping Test` invokes that existing pipeline; it is not the Stage 2 Quick ICMP action.
- The auto-refresh loop in `RadarViewModel.observeAutoRefresh()` invokes only the existing Valve scan. Stage 2 ICMP scans must remain manual-only.
- Stage 1 is present on `main`, with shared `RelayIcmpScanEngine`, `QuickPopScanPolicy`, `FullRelayScanPolicy`, `RelayTargetCatalog`, and the cooperative cancellation fix.
- Stage 1 already defines per-IP target results, per-attempt outcomes, Quick samples, Full POP summaries, network metadata, and the scan status vocabulary. Stage 2 should persist and present these models rather than reimplementing scan semantics.

## 3. Goals

1. Upgrade Room non-destructively from version 6 to version 7.
2. Persist each Quick and Full scan as a distinct run, with per-IP results and per-attempt evidence.
3. Preserve all POP and relay-port associations for globally deduplicated IPs.
4. Persist Full POP median and coverage summaries separately from individual IP results.
5. Preserve rejected metadata entries so Full details can explain which Relay entries were not probed.
6. Show the latest Quick one-shot result as a clearly secondary ICMP value on the primary POP comparison surface.
7. Provide a separate Full Relay screen for manual execution, progress, stop, summary, IP-level details, and previous Full runs.
8. Add a dedicated ICMP section to POP detail, separate from Valve-native metrics and official history.
9. Reuse shared measurement type/source/provenance vocabulary without allowing ICMP into the Advisor or official SDR history.
10. Keep Quick and Full scans bound to the exact same engine and in-memory last-responsive store instance so Stage 1 single-flight and target preference behavior remain valid.

## 4. Non-goals

- No Stage 3 Advisor ranking, recommendation, sorting, route comparison, or confidence changes.
- No replacement or modification of the existing Valve-native `PingEngine`, `PopMeasurementProvider`, or existing `Start Ping Test` action.
- No conversion of ICMP samples into `DIRECT_POP_RTT`, `RELAYED_DATACENTER_RTT`, `GAME_SERVER_RTT`, `PingHistoryEntity`, or existing `CachedPingEntity`.
- No automatic, periodic, background, boot-restored, or scheduled Quick/Full scan.
- No foreground service, WorkManager, backend, cloud service, or new networking protocol.
- No raw socket, TCP timing, A2S, DNS, NDK/JNI, shell ping, or fallback transport.
- No IPv6 implementation.
- No new third-party dependencies unless a concrete blocker is discovered and reported before scope expansion.
- No broad redesign of the existing Radar, Map, Settings, or Valve scan experience.

## 5. Approaches considered

### A. Reuse `cached_pings` and `ping_history`

This appears to reduce the number of tables, but it is structurally incorrect. The scalar `popId` primary key cannot preserve multiple Relay IPs per POP. Reusing the existing history would also mix ICMP with Valve-native measurement history and risk accidental Advisor/chart consumption.

**Rejected:** violates target cardinality and measurement separation.

### B. Add dedicated ICMP tables to the existing Room database

Use one scan-run table and dedicated child tables for per-IP targets, attempts, POP/port associations, POP summaries, and rejected metadata entries. Keep the existing Valve and legacy tables intact.

**Recommended:** preserves the existing database and migration chain while supporting the real per-IP cardinality, exact scan identity, and auditable attempt data.

### C. Create a second Room database for ICMP

This would isolate schema and queries, but adds database lifecycle, backup, clearing, and cross-feature coordination complexity without a real isolation requirement. Quick and Full already share one engine and need to appear beside existing POP metadata.

**Rejected:** unnecessary split of one Android feature and its lifecycle.

## 6. Architecture

### 6.1 Shared runtime

Create one application-scoped `RelayIcmpRuntime` (or equivalently named provider) that owns:

- one `AndroidIcmpNetworkMonitor`;
- one `AndroidIcmpEchoClient`;
- one `RelayIcmpScanEngine`;
- one `RelayTargetCatalog`;
- one `InMemoryLastResponsiveRelayStore`;
- one `QuickPopScanPolicy` and one `FullRelayScanPolicy`, both injected with the exact same engine and store instances.

Do not construct a separate engine per screen or per ViewModel. The runtime must be shared for the lifetime of the application process so Quick and Full cannot overlap. The store remains process-memory-only as defined by Stage 1; after process restart Quick falls back to the existing deterministic selection until a Full scan repopulates the store.

A dedicated `RelayIcmpViewModel` owns Stage 2 UI state and scan jobs. The Home surface and Full Relay screen must use the same ViewModel/runtime instance. It may be created from the application context with a `ViewModelProvider.Factory`, following the existing diagnostics ViewModel factory pattern.

The ViewModel must retain the active Job until cleanup completes. User Stop calls `RelayIcmpScanEngine.stopActiveScan()`; it must not cancel the collection Job. ViewModel destruction or external coroutine cancellation remains ordinary cancellation and must not be persisted as a normal Completed report.

### 6.2 Repository boundary

Add a dedicated `RelayIcmpRepository` (or equivalent focused data component) over `RadarDao`. It owns:

- mapping Stage 1 reports to Room entities;
- atomic persistence of one completed report;
- latest Quick and Full run observation;
- lookup of per-POP and per-IP details;
- historical Full-run listing and selection;
- explicit removal of ICMP scan history when the user invokes the existing Clear Cache & History action.

Do not place ICMP writes inside `SdrRepository.persistResultIfMeasured()`. Do not let the generic official history flows expose these records.

Persist a report only after the Stage 1 flow emits `RelayIcmpScanEvent.Completed`. Controlled Stop is a Completed report and its genuine partial target outcomes are persisted. Ordinary collector cancellation propagates and does not create a fabricated completed run.

### 6.3 Room version 7 schema

Add a non-destructive `MIGRATION_6_7`. Register it with the existing `MIGRATION_4_5` and `MIGRATION_5_6` chain. Increase `RadarDatabase.version` from 6 to 7 and include only the new entities in addition to the existing four. Do not rebuild, rename, delete, or relabel any existing table.

Create these dedicated tables (final Kotlin entity names may follow the project's conventions, but the cardinality and keys are fixed):

1. **`relay_scan_runs`** — one row per scan ID.
   - Primary key: `scanId`.
   - Store mode (`QUICK_POP` / `FULL_RELAY`), start and completion timestamps, captured network transports, active-network/INTERNET/VALIDATED/VPN flags, scan budget configuration, total distinct metadata IP count, eligible target count, rejected-entry count, and the deadline/network-change/user-stop flags.
   - Do not store SSID, MAC, subscriber identifiers, public client IP, or other unnecessary network identifiers.

2. **`relay_scan_targets`** — one row per unique canonical Relay IPv4 target in a run.
   - Composite primary key: (`scanId`, `relayIp`).
   - Store target status, attempts sent/completed, valid replies, timeout/error counts, min/average/max RTT, adjacent jitter, start/completion timestamps, and full-cycle completion flag.
   - Keep nullable RTT statistics null when there are no validated replies. Never write zero as a placeholder.

3. **`relay_scan_attempts`** — one row per returned attempt outcome.
   - Composite primary key: (`scanId`, `relayIp`, `attemptIndex`).
   - Store sequence, attempt status, `requestSent`, optional RTT, sender IP, kernel identifier, ignored-packet count, failing operation, errno number/name, and error message when present.
   - Persist only attempt outcomes actually returned by the Stage 1 engine. Never invent an attempt row for a probe that never returned.
   - Do not persist the random Echo nonce.

4. **`relay_scan_target_associations`** — one row per target-to-POP/port association.
   - Composite primary key: (`scanId`, `relayIp`, `popId`, `relayPort`).
   - For Full scans preserve every metadata association. For Quick scans preserve only the POP/port associations that actually selected that IP, as defined by the Stage 1 Quick policy.
   - A globally shared IP is stored once in `relay_scan_targets`, then linked to each applicable POP.

5. **`relay_scan_pop_summaries`** — one row per POP in a Full scan.
   - Composite primary key: (`scanId`, `popId`).
   - Store median Relay RTT, qualified IP count, responding IP count, completed IP-cycle count, full metadata denominator, reply coverage, and probe-completion coverage.
   - Never store Quick samples in this table.

6. **`relay_scan_rejected_entries`** — rejected metadata entries associated with a run.
   - Primary key: (`scanId`, `entryIndex`) or an equally deterministic key.
   - Store POP ID, original/canonical raw IP text, relay port, and rejection reason.
   - This preserves non-global numeric IPs in the Full view and keeps them in the Stage 1 metadata coverage denominator. Syntactically invalid strings remain visible as rejected metadata but are not added to the numeric-IP denominator.

Use foreign keys with cascading deletion from a scan run to its child rows, and from a target to its attempts and associations, where compatible with Room's composite-key mapping. Add indexes for latest runs by mode, target lookup by scan/IP, associations by scan/POP, and run-history ordering.

Quick POP samples do not need a duplicate standalone table: derive each per-POP sample by joining the Quick run's target rows to its selected target associations. This ensures a shared target is stored and probed once while each selecting POP displays its own association/port.

Persist one scan report inside a single Room transaction. The transaction inserts the run first, then target rows, attempts, associations, summaries, and rejected entries. A failed write must roll back the entire report.

No automatic time-based pruning is introduced in Stage 2. The existing user-facing Clear Cache & History action must also remove Relay scan runs and all dependent ICMP rows transactionally. This keeps retention behavior explicit and avoids silently deleting scan history.

### 6.4 Shared measurement vocabulary and isolation

Extend existing enums with:

- `MeasurementType.ICMP_RELAY_RTT`;
- `MeasurementSource.ANDROID_ICMP`;
- `MeasurementProvenance.VALIDATED_LIVE_ICMP_ECHO_REPLY` (or an equally explicit name with the same meaning).

Do not add ICMP to `MeasurementType.isValidForRecommendations`. Do not change `MeasurementProvenance.isCountableIndependentObservation` to treat ICMP as a Valve refresh generation. Keep the current official history query allowlists unchanged. Keep scan orchestration outcomes in `RelayIcmpTargetStatus`, not `MeasurementState`.

Quick samples and Full summaries must display an explicit **ICMP Relay RTT** label. Never label them simply as CS2 ping or in-game ping. Do not give them a fabricated confidence score.

### 6.5 Quick POP on the primary POP surface

- Add a dedicated manual **Quick POP Scan** action to the Home/primary POP comparison surface.
- Keep the existing **Start Ping Test** action and its Valve-native behavior unchanged. The two actions must have visibly distinct labels and state.
- Display the latest Quick result as a secondary value on each POP card/row when that POP has a sample: RTT (or an honest no-reply/status label), selected Relay IPv4, relay port as metadata, single-sample basis, and measurement time/age.
- If the most recent Quick scan did not produce an eligible selection for a POP, show an honest no-sample state rather than reusing an older POP sample as if it came from the latest run.
- A single reply yields a one-shot RTT. No median, jitter, packet loss, stability, confidence, or coverage claim is allowed.
- Keep Quick result state separate from `PingResult`, `CachedPingEntity`, Valve-native sorting, official history, and Advisor data.
- Displaying the latest Quick result must not alter the current sort order or best Valve POP.
- Quick scan progress and stop behavior must be distinct from the existing Valve scan progress.

### 6.6 Separate Full Relay screen

Add a separate navigation route and screen, named **Full Relay Scan** or equivalent. It must not be embedded wholesale into the primary POP card list.

The screen must support:

- manual Start and controlled Stop;
- live scan progress and a clear indication of the global 30-second budget;
- scan-level mode, timestamp, captured network transport/VPN/INTERNET/VALIDATED facts, and final outcome flags;
- one POP summary row/card per POP with median Relay RTT, qualified count, reply coverage, and probe-completion coverage;
- expandable POP details listing every associated eligible Relay IP, relay port metadata, status, attempts sent/completed, replies, timeout/error counts, min/average/max RTT, and per-IP jitter;
- rejected metadata entries with their reason, visibly separate from probed IPs;
- deadline-exceeded, skipped-deadline, cancelled, network-changed, socket-error, and no-echo outcomes without collapsing them into offline or zero-ms states;
- access to previous Full scan runs, clearly identifying each run's date/time and outcome.

The Full view must show the full metadata denominator and must not imply all targets were reached when deadline or stop prevented completion. A target that filters ICMP must be described as having no ICMP reply, not as an offline game server.

### 6.7 POP detail

Extend the existing POP detail with a clearly separate **ICMP Relay Details** section:

- latest Quick one-shot sample for the POP, if present;
- its selected Relay IP and port;
- the POP's results from the latest Full scan, including every associated Relay IP, status, attempt counts, and RTT statistics;
- the Full-scan median and both coverage values, if available;
- timestamps/age and explicit ICMP provenance.

Do not place ICMP samples on the existing Valve 24-hour history chart. Do not mix types on the same chart, use the existing official history flow, or change the current Valve metric panels. A future ICMP-specific chart is out of Stage 2 unless it is required to present the stored attempts clearly; a tabular/per-IP detail is sufficient.

### 6.8 Freshness and latest-result semantics

- "Latest Quick" means the most recently completed Quick run, not the most recently successful sample per POP from any older run.
- "Latest Full" means the most recently completed Full run.
- Keep separate latest-run queries by scan mode.
- Show the stored scan timestamp and relative age. Do not invent a fixed stale threshold in Stage 2. Older runs are historical and must not silently replace a missing sample in the latest run.
- Label the measurement provenance as a validated live ICMP Echo Reply where a valid reply exists; show non-response and partial states using the separate Relay status model.
- If a run ended by controlled Stop, network change, or deadline, show that partial outcome next to coverage and status. Do not present it as a complete catalogue scan.

### 6.9 Manual-only and lifecycle behavior

- Quick and Full scans start only from explicit user actions.
- Do not call either policy from `observeAutoRefresh()`, the onboarding flow, splash startup, or existing automatic Valve scan paths.
- Both policies use the same runtime and engine instance, preserving Stage 1 single-flight behavior.
- When a user taps Stop, call the engine's controlled stop API and continue collecting until the Completed report arrives; persist the resulting partial report.
- When the ViewModel is destroyed or the collection is externally cancelled, cancel normally, allow Stage 1 cleanup to finish, do not persist a fabricated Completed run, and release the runtime scan gate only after cleanup.
- If Room persistence fails after a valid Completed report, retain an in-memory error state and surface the write failure; do not claim the result was saved.
- The existing Clear Cache & History action must include the new ICMP rows. Clearing is transactional.

## 7. Files and code areas expected to change

The implementation plan will finalize exact names, but the likely change surface is:

**Modify**
- `app/src/main/java/com/example/core/data/local/RadarDatabase.kt` — add six Room entities/relations as needed, DAO methods, version 7, and `MIGRATION_6_7`.
- `app/src/main/java/com/example/core/model/MeasurementModels.kt` — extend type/source/provenance enums; leave recommendation eligibility behavior unchanged.
- `app/src/main/java/com/example/features/radar/RadarViewModel.kt` only if a minimal integration point is needed; do not move or alter the existing Valve scan/auto-refresh pipeline.
- `app/src/main/java/com/example/MainActivity.kt` — create/share the Stage 2 ViewModel, add the Full Relay route, and pass distinct actions/data to surfaces.
- `app/src/main/java/com/example/features/home/HomeScreen.kt` — add a separate Quick ICMP entry/value without replacing the existing Valve scan action.
- `app/src/main/java/com/example/features/detail/ServerDetailScreen.kt` — add isolated ICMP Relay details.
- `app/src/test/java/com/example/RadarDatabaseMigrationTest.kt` — extend real Room migration-chain coverage.
- English and Persian `strings.xml` resources — add localized labels/statuses.

**Create**
- `app/src/main/java/com/example/core/data/local/RelayIcmpEntities.kt` or focused entity files for scan runs, targets, attempts, associations, summaries, and rejected entries.
- `app/src/main/java/com/example/core/data/repository/RelayIcmpRepository.kt` — persistence/query boundary, transactional report writes, latest-run and detail flows.
- `app/src/main/java/com/example/core/network/icmp/RelayIcmpRuntime.kt` — one process-scoped shared transport/policy runtime.
- `app/src/main/java/com/example/features/relayicmp/RelayIcmpViewModel.kt` — shared feature state, manual scan actions, controlled stop, and persistence coordination.
- `app/src/main/java/com/example/features/relayicmp/FullRelayScanScreen.kt` — separate Full Relay experience.
- Focused DAO/repository, migration, ViewModel, and Robolectric/Compose UI tests.

Do not split existing large files or reorganize unrelated architecture as part of this stage.

## 8. Constraints

- Android-only Kotlin/Jetpack Compose; preserve the current app architecture and theme components.
- `minSdk = 24`; no API-floor increase.
- No new dependencies.
- Keep the existing Stage 0 and Stage 1 ICMP transport/policy implementations unchanged unless an independently demonstrated Stage 2 integration defect requires a narrowly scoped fix.
- No edits to existing Valve-native probe semantics, legacy A2S semantics, network transport, target selection, budgets, or aggregation rules.
- No external ICMP or Internet-dependent CI tests. All CI tests use fakes or local Room/Robolectric.
- Use English and Persian localization for every user-visible new string.
- Do not expose unnecessary device or network identifiers.

## 9. Review focus and required tests

1. **Database upgrade from real user versions:** a genuine version 6 database must migrate to v7 with every existing POP, cached Valve row, history row, and route snapshot intact; the existing v4→v5→v6 path must also continue through v7. Test both direct v6→v7 and full v4→v7 migration.
2. **Cardinality and shared targets:** two POPs referencing one Relay IP must persist one target row and the correct multiple associations/ports; attempts must remain attached to that one target and each POP must display its own association.
3. **Partial/rejected coverage:** preserve metadata denominators, rejected rows, deadline-skipped targets, controlled Stop, network-changed and socket outcomes without manufacturing RTT or attempts.
4. **Measurement isolation:** new type/source/provenance must remain excluded from Advisor eligibility and official history; existing Valve and legacy rows/queries must not change.
5. **Latest-run and lifecycle correctness:** latest Quick and latest Full queries must be independent; a partial latest run must not fall back to older POP samples; Stop persists partial Completed results, external cancellation does not.
6. **Manual-only wiring and presentation:** no Quick/Full trigger from splash, onboarding, or auto-refresh; Home labels one-shot ICMP explicitly and preserves the existing Valve button; Full screen shows qualified median and both coverage metrics.

## 10. Acceptance criteria

- Room version 7 is reached by a tested, non-destructive migration from v6 and from the existing v4 chain.
- All existing database rows and current Valve/A2S behavior remain intact.
- Dedicated tables preserve scan ID, mode, timestamps, network metadata, per-IP results, actual returned attempts, all relevant associations, Full POP summaries, and rejected metadata.
- Report persistence is atomic.
- Quick and Full results cannot overwrite each other or be queried as the same scan mode.
- Latest Quick result per POP comes only from the latest completed Quick run.
- Latest Full summary/details come only from the latest completed Full run.
- Quick is displayed as a one-shot secondary ICMP measurement with selected Relay IP/port and measurement time; it exposes no statistical median or jitter/loss/stability/confidence claim.
- Full Relay screen exposes the qualified per-POP median, qualified IP count, reply coverage, probe-completion coverage, and all per-IP detail, including rejected/unprobed entries.
- POP detail shows separate ICMP Relay Details without polluting official Valve charts/history.
- The current `Start Ping Test` action continues to run the existing Valve-native flow and is not relabeled as Quick ICMP.
- Both Quick and Full actions are manual-only. No background, automatic, startup, or periodic ICMP scan is triggered.
- Quick and Full share exactly one engine and one `LastResponsiveRelayStore` instance and retain single-flight semantics.
- `MeasurementType.ICMP_RELAY_RTT`, `MeasurementSource.ANDROID_ICMP`, and validated ICMP provenance are present, but ICMP remains excluded from Advisor eligibility and official Valve history queries.
- Missing RTT values remain null; ICMP silence is never shown as 0 ms or proof of game-server offline status.
- English and Persian UI strings exist for all new screens, labels, and result states.
- CI tests do not depend on external ICMP/network availability.
- No Stage 3 work is included.

## 11. Risks and explicit limitations

1. A Relay IP may filter or rate-limit ICMP. The UI can describe ICMP response behavior only, not the availability of CS2 game traffic.
2. A Full scan can exceed its 30-second budget before probing the entire metadata catalogue. The denominator and skipped targets must remain visible.
3. Persisting attempts and scans without automatic pruning means local database size grows with manual use. Stage 2 uses the existing explicit Clear Cache & History action rather than silently pruning records; this trade-off should be revisited only with actual usage data.
4. The last-responsive preference store is memory-only. After process restart, Quick uses deterministic fallback until a subsequent completed Full scan updates the shared store.
5. Android device/kernel policy may change ping-socket behavior across networks or OS updates; this stage does not relax the Stage 0 transport gate or add fallbacks.
6. Stage 2 results are not yet Advisor inputs and must not be advertised as actual in-match ping.

## 12. Implementation stages

- **Stage 0:** transport proof — accepted with bounded device-test coverage.
- **Stage 1:** shared engine and Quick/Full scan policies — implemented on the current `main`.
- **Stage 2 (this design):** Room version 7 persistence, separate manual-only UI, latest-run/detail presentation, and measurement-isolation tests.
- **Stage 3:** Advisor integration only after further real-device validation and a separate design/approval gate.
