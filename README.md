# CS2 Ping Radar

**CS2 Ping Radar** is a bilingual (Persian RTL & English LTR) Android application built with Kotlin and Jetpack Compose that loads official **Valve Steam Datagram Relay (SDR)** Point of Presence (POP) metadata from Steam's `GetSDRConfig` endpoint and presents latency through a strictly typed measurement architecture.

## Metadata vs. Runtime RTT (Important Limitation)

- **What `GetSDRConfig` provides (Metadata Only):**
  The app fetches POP identifiers, geographic coordinates, descriptions, and relay IP:Port endpoints from:
  `https://api.steampowered.com/ISteamApps/GetSDRConfig/v1/?appid=730`
  and caches them locally in Room. This API **does not** measure network latency (RTT).
- **Standalone Android Limitation:**
  Official Valve SDR latency measurements (`GetDirectPingToPOP` / `GetPingToDataCenter`) require Valve's **Steamworks SDK `ISteamNetworkingUtils`** runtime and Valve partner access. Open-source standalone `GameNetworkingSockets` on Android cannot query Valve's production SDR backbone.
- **No Fabricated Measurements:**
  In standalone Android builds without an authorized Steamworks bridge, the app uses `UnavailableValveSdrNativeBridge` and honestly displays `UNAVAILABLE` states rather than fabricating RTT, jitter, packet loss, sample counts, or stability scores. Previous invalid `A2S_INFO` / ICMP probing against SDR relays has been removed from the active measurement pipeline (kept isolated only as deprecated `LegacyExperimentalUdpProber` for reference).

Reference: [Valve `ISteamNetworkingUtils` API Documentation](https://partner.steamgames.com/doc/api/ISteamNetworkingUtils)

## Typed Measurement Architecture

All measurements are explicitly typed via `MeasurementType` and never silently mixed in rankings, route comparisons, charts, or recommendations:

| Type | Source | Notes |
| --- | --- | --- |
| `DIRECT_POP_RTT` | `VALVE_SDR_NATIVE` | Direct client-to-POP RTT from `GetDirectPingToPOP` (scalar getter; no jitter/loss/sample count) |
| `RELAYED_DATACENTER_RTT` | `VALVE_SDR_NATIVE` | Relayed end-to-end RTT from `GetPingToDataCenter` with `viaRelayPopId` |
| `GAME_SERVER_RTT` | `DIRECT_GAME_SERVER` | Reserved for valid game-server RTT providers |
| `LEGACY_EXPERIMENTAL_A2S` | `LEGACY_A2S_EXPERIMENTAL` | Pre-refactor migrated records; retained for history visibility only and strictly excluded from official recommendations |
| `UNAVAILABLE` | `NONE` | Default state in standalone Android builds without a valid measurement provider |

### Refresh Lifecycle, Confidence & Stress Test Integrity

- **Scan-Level Ping Refresh Lifecycle:** `ValveSdrMeasurementProvider.ensurePingDataFresh()` performs `CheckPingDataUpToDate()` at most **once** per user-triggered scan (and skips calling it if `IsPingMeasurementInProgress()` is already true), waits with a bounded timeout (~10s documented Valve window), and respects coroutine cancellation. Per-POP reads never trigger refreshes and never return `SUCCESS` on stale/refreshing data.
- **Confidence & Sample Semantics:** Official API origin is not equated with statistical `HIGH` confidence. Scalar getter readings report `sampleCount = null` and `MEDIUM`/`LOW` confidence based on actual freshness; `HIGH` requires `>= 3` fresh independent samples.
- **Live Stress Test Gating:** The 20-second stability & spike stress test is disabled unless the active provider explicitly advertises `supportsTimeSeriesSampling = true`. Scalar RTT getters are never polled every second to derive jitter, P95, packet loss, spikes, or stability scores.
- **Historical Telemetry & Advisor Policy:** `SmartServerAdvisor` enforces separate `liveMaxAgeMs` (10 min) and `historyMaxAgeMs` (24 h) policies and explicitly labels each recommendation's basis: `LIVE_MEASUREMENT`, `LIVE_AND_HISTORY`, or `HISTORICAL_PATTERN` (confidence capped at `LOW`). Custom stability score is an app-defined heuristic requiring both non-null jitter and packet loss.

## Features

- **Official Valve SDR Metadata Sync:** Fetches and caches CS2 POPs and relay endpoints from `GetSDRConfig` via Retrofit + Moshi + Room.
- **Non-Destructive Room v4 → v5 Migration:** Preserves existing user history and route snapshots while tagging pre-refactor rows as `LEGACY_EXPERIMENTAL_A2S` (`isLegacy = true`, `confidence = NONE`).
- **Bilingual RTL/LTR at Runtime:** Instant switching between **English (LTR)** and **فارسی (RTL)** without restarting the app, with bundled `Vazirmatn`, `Space Grotesk`, and `Rajdhani` fonts plus optional Persian numerals (`۰-۹`).
- **Interactive Equal Earth World Map:** Plots SDR POPs with coordinate quality fixes, clustering, and animated origin-to-POP arcs.
- **Cyberpunk Dark & Neon Light Themes:** Material 3 Jetpack Compose UI with glassmorphism cards and clear unavailable/stale/basis badges.

## Project Structure

```
app/src/main/
├── java/com/example/
│   ├── core/
│   │   ├── data/local/              # Room v5 database, MIGRATION_4_5 & DataStore
│   │   ├── data/repository/         # SdrRepository (GetSDRConfig sync + Room + provider orchestration)
│   │   ├── model/                   # MeasurementModels, SdrPop, PingResult, RecommendationBasis
│   │   ├── network/                 # ValveSdrApi, SdrPopMapper, PopMeasurementProvider, ValveSdrMeasurementProvider, PingEngine, SmartServerAdvisor
│   │   └── util/                    # NumberFormatter
│   ├── features/
│   │   ├── splash/                  # SplashScreen & OnboardingScreen
│   │   ├── home/                    # HomeScreen, HomeBentoCards (status & recommendation basis pills)
│   │   ├── map/                     # WorldMapScreen, WorldMapCanvas, MapViewModel
│   │   ├── detail/                  # ServerDetailScreen, LiveStressTestCard (capability-gated)
│   │   ├── compare/                 # RouteCompareScreen (rejects legacy/incompatible snapshots)
│   │   ├── settings/                # SettingsScreen (engine status, language, theme, digits, origin)
│   │   └── radar/                   # RadarViewModel
│   ├── shared/                      # CyberBackground, GlassCard, LocaleWrapper, animations, haptics
│   ├── ui/theme/                    # Color.kt, Type.kt, Theme.kt
│   └── MainActivity.kt              # Edge-to-edge host, Navigation Compose, adaptive rail/bar
└── res/
    ├── font/                        # vazirmatn.ttf, space_grotesk.ttf, rajdhani.ttf
    ├── values/strings.xml           # English (LTR) strings
    └── values-fa/strings.xml        # Persian (RTL) strings
```

## Build & Test

### Run Unit & Robolectric Tests
```bash
./gradlew :app:testDebugUnitTest --console=plain
```

### Build Debug APK
```bash
./gradlew :app:assembleDebug --console=plain
```

## CI & Release Policy

- **CI (`ci` job):** Runs on pushes and pull requests to `main`/`master`. Executes `./gradlew :app:testDebugUnitTest` and `./gradlew :app:assembleDebug`, uploads test reports and the debug APK artifact, and fails on any error.
- **Release (`release` job):** Runs **only** on explicit version tags (`v*`) or manual `workflow_dispatch` runs with `publish_release = true` and an explicit `release_tag`. Pushes to `main` never auto-publish a GitHub Release.

## Refreshing Valve SDR POPs

Open **Settings → Valve SDR Network** and tap **Refresh SDR List** to pull the latest official POP metadata and relay IP:Port endpoints from Steam's `GetSDRConfig` API.
