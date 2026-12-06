# CS2 Ping Radar

**CS2 Ping Radar** is a bilingual (Persian RTL & English LTR) Android application built with Kotlin and Jetpack Compose that fetches the official **Valve Steam Datagram Relay (SDR)** configuration and measures real-time UDP latency to CS2 matchmaking routing POPs worldwide.

## Features
- **Official Valve SDR Integration**: Fetches live CS2 routing POPs and relay IP:Port endpoints directly from `https://api.steampowered.com/ISteamApps/GetSDRConfig/v1/?appid=730` via Retrofit + Moshi and caches them in Room for instant startup.
- **UDP Relay Ping Engine**: Sends 3 empty UDP datagrams (`DatagramSocket`, 2-second timeout) to each POP's relay IP:Port to measure average RTT, jitter, packet loss, and stability score.
- **Bilingual RTL/LTR at Runtime**: Instant switching between **English (LTR)** and **فارسی (RTL)** without restarting the app, with auto-detection of device locale on first launch.
- **Typography & Numerals**: Locally bundled `Vazirmatn` (Persian), `Space Grotesk` (English UI), and `Rajdhani` (display ping numbers), with an optional toggle for Persian numerals (`۰-۹`).
- **Neon Cyberpunk UI & Theme Modes**: Cyberpunk Dark (default) and Neon Light modes with glassmorphism cards, shimmering best-POP hero card, animated ping counters, and staggered list entrances.
- **Interactive World Map**: Vector world map plotting SDR POPs with ping-colored neon markers and animated origin-to-POP routing arcs.
- **24-Hour Telemetry**: Room database persistence for cached ping results and 24h history curves with touch scrubbing.

## Project Structure
```
app/src/main/
├── java/com/example/
│   ├── core/
│   │   ├── data/local/              # Room database (SdrPopEntity, CachedPingEntity, PingHistoryEntity) & DataStore
│   │   ├── data/repository/         # SdrRepository (Steam API sync + Room cache + UDP scan)
│   │   ├── model/                   # SdrPop, SdrRelay, SdrPopWithPing, PingResult, UserPreferences
│   │   ├── network/                 # ValveSdrApi (Retrofit), SdrPopMapper, PingEngine, RealUdpProber
│   │   └── util/                    # NumberFormatter
│   ├── features/
│   │   ├── splash/                  # SplashScreen & 3-page OnboardingScreen
│   │   ├── home/                    # HomeScreen (Best POP hero, Valve SDR banner, filters, sorted POP list)
│   │   ├── map/                     # WorldMapScreen (Vector map, POP pins, animated arc)
│   │   ├── detail/                  # ServerDetailScreen (Tested IP:Port, 24h chart, stability gauge, Copy IP)
│   │   ├── settings/                # SettingsScreen (Language, Theme, Digits, Refresh SDR List)
│   │   └── radar/                   # RadarViewModel
│   ├── shared/                      # CyberBackground, GlassCard, LocaleWrapper, animations
│   ├── ui/theme/                    # Color.kt, Type.kt, Theme.kt
│   └── MainActivity.kt              # Edge-to-edge host, Navigation Compose, adaptive rail/bar
└── res/
    ├── font/                        # vazirmatn.ttf, space_grotesk.ttf, rajdhani.ttf
    ├── values/strings.xml           # English (LTR) strings
    └── values-fa/strings.xml        # Persian (RTL) strings
```

## Build & Test

### Build Debug APK
```bash
gradle assembleDebug
```

### Run Unit & Robolectric Tests
```bash
gradle :app:testDebugUnitTest
```

## Refreshing Valve SDR POPs
Open **Settings → Valve SDR Network** and tap **Refresh SDR List** to pull the latest official POPs and relay IP:Port ranges from Steam's `GetSDRConfig` API.

## How to Add a New Language
1. Create `app/src/main/res/values-<iso_code>/strings.xml` and translate all keys from `values/strings.xml`.
2. Add the new enum entry to `AppLanguage` in `core/model/Models.kt`.
3. Update `resolveLocaleInfo()` in `shared/LocaleWrapper.kt` and add an option chip in `SettingsScreen.kt`.
