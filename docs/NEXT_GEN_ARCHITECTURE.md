# TV Power v2 — Next-Generation Architecture & Design Document

> **Document Status:** Living Document (`v0.11 — Companion Quirks & Core Contract Added`)  
> **Last Updated:** 2026-12-29  
> **Target Platforms:** Android (Compose), iOS (SwiftUI), Web Server / PWA (`tvpower-hub`), PC Companion Agent (Windows, Linux, macOS)  
> **Companion Specs:** [PROTOCOL_QUIRKS.md](PROTOCOL_QUIRKS.md) · [CORE_CONTRACT.md](CORE_CONTRACT.md)  
> **Scope:** Architectural blueprint for the next-generation rewrite of TV Power, grounded directly in lessons learned from TV Power v1.

---

## 1. Vision & Design Goals

TV Power v1 grew organically into a fast, zero-tracking, 100% local LAN/Bluetooth remote supporting 15 device ecosystems plus a Rust PC Server. However, that organic growth exposed structural limits: Android UI coupling, duplicated protocol/crypto implementations across Kotlin and Rust, monolithic files (`server.rs`, `MainActivity`), flat `SharedPreferences` drift, ad-hoc threading, and no clean path to iOS or a browser-based web remote.

**TV Power v2** is designed around seven non-negotiable goals:

1. **Simplicity, Code Readability & Effortless Long-Term Maintenance:** Code is read 10× more often than it is written. Prefer clear, direct, idiomatic code over clever abstractions; enforce small, focused files; standardize every driver on one predictable blueprint so any bug fix or feature takes minutes to locate and understand.
2. **Write Protocol & Core Logic Once, Run Everywhere:** A single headless core engine powers the **Android app**, **iOS app**, and **Local Web Server App**, and shares wire-protocol/crypto code directly with the **PC Companion Agent**.
3. **Strict Core / UI Separation (Unidirectional Data Flow):** UI layers are thin, declarative shells that render immutable state streams and dispatch typed intents. UI code never opens sockets, parses device JSON/XML, or switches on brand strings.
4. **Composable Capability Model:** Replace sprawling boolean capability flags and brand-specific UI branches with typed **Capability Facets** so adding a new TV, streamer, or smart-home device requires zero UI edits.
5. **Eliminate Recurring v1 Bug Classes Structurally:** Fix concurrency leaks, preference drift, discovery storms, DNS rebinding, and cross-platform divergence by architecture—not by developer vigilance.
6. **100% Local-First Security & Battery Discipline:** Zero accounts, zero cloud relays, private-LAN enforcement before and after DNS resolution, cooperative async cancellation, and aggressive idle power-down.
7. **Automated Contract Verification:** Every driver, transport, and storage boundary is isolated, mockable, and verified by an automated conformance suite in CI so refactors stay safe.

---

## 2. Lessons Learned from TV Power v1 (Root-Cause Audit)

Every major architectural choice in v2 directly eliminates a recurring pain point observed in v1:

| v1 Recurring Pain Point | Root Cause in v1 | Structural Fix in v2 |
|---|---|---|
| **Protocol & crypto duplication** (`WifiPcProto.kt` + `WifiPcCrypto.kt` vs `protocol.rs` + `crypto.rs`) | Separate Kotlin and Rust implementations of the same binary wire protocol | Shared **`tvpower-wire`** Rust crate consumed by both `tvpower-core` (Android/iOS/Web) and `tvpower-agent` (PC Server) |
| **Brand leakage into UI** (`MainActivity`, `MainDeviceModes`, 30+ booleans in `DeviceCapabilities`) | Flat boolean capability bag + monolithic `RemoteDriver` + mutable Activity state | Typed **Capability Facets** + driver-emitted `DeviceUiState` snapshots; UI renders facets, never brand IDs |
| **Preference, backup & cleanup drift** (`DevicePrefKeys` vs `SettingsBackup` vs `TvStore` live mirrors) | Untyped flat `SharedPreferences` keys + duplicated active-device mirror keys | **Schema-first SQLite** inside `tvpower-core` with foreign-key `ON DELETE CASCADE` + typed secret vault adapter |
| **Thread-pool starvation, uninterruptible sockets & battery heat** (`AppExecutors.runParallel` nesting, blocking `Socket.connect()`, poll loops) | Blocking Java sockets on fixed thread pools + scattered timers + manual `CountDownLatch` | Single **`tokio` async runtime** + per-device **Session Actor** + cooperative `CancellationToken` dropping sockets immediately |
| **Discovery storms, missed devices & dual-NIC duplicates** (9 simultaneous `/24` scans, `.169` vs `.170` races, Shield `6466` vs Fire TV `5555`) | Each brand owned its own independent scan, naming, and deduplication logic | Unified **3-Stage Discovery Engine** with declarative `PortSignature` precedence table and canonical entity resolver |
| **SSRF / DNS-rebinding & unbounded I/O gaps** (raw `HttpURLConnection`, missing post-DNS IP checks, unbounded subprocess output) | Every driver constructed its own HTTP client, sockets, or subprocess wrapper | Single **`LanTransport`** (enforcing pre+post DNS private-LAN policy + byte caps) and shared **`process`** runner |
| **PC Server bloat & UI clutter** (`server.rs` 3,000+ LOC, OS-divergent tray menus, release-note bleed) | Feature accumulation inside monolithic files + imperative OS menu construction | Modular workspace crates + declarative tray menu model + separated versioning/release pipelines |
| **Audit "whack-a-mole" regressions** | Large multi-subsystem batches without protocol conformance harnesses | Mandatory **Driver Conformance Suite**, in-memory **Fake LAN Simulator**, and small isolated PRs |

---

## 3. High-Level System Architecture

```mermaid
flowchart TB
    subgraph Clients["Thin Declarative UI Shells"]
        Android["Android App\n(Jetpack Compose, Material 3,\nWidgets, QuickPad, BT HID)"]
        iOS["iOS App\n(SwiftUI, WidgetKit,\nApp Intents, Live Activities)"]
        WebUI["Web Remote PWA\n(Lightweight SPA over\nHTTP + WebSocket)"]
    end

    subgraph Bridges["Thin FFI / Network Bridges"]
        UniFFI_K["UniFFI Kotlin Bindings\n(JNI / cargo-ndk)"]
        UniFFI_S["UniFFI Swift Bindings\n(XCFramework)"]
        HubAPI["tvpower-hub\n(Axum HTTP + WS API,\nOrigin/CSRF + Token Auth)"]
    end

    subgraph Core["tvpower-core (Single Shared Rust Engine)"]
        Facade["CoreApp Facade\n(Commands in / State Streams out)"]
        Discovery["Discovery Engine\n(Multicast -> Paced Probe -> Entity Resolver)"]
        Sessions["Session Manager & Device Actors\n(Backoff, Coalescing, Idle Reaper)"]
        Drivers["Driver Registry & Capability Facets\n(TVs, Streamers, PC, Smart Home)"]
        Storage["Schema Storage (SQLite)\n+ Backup/Restore + SecretStore Trait"]
        Net["LanTransport & Security Policy\n(Async TCP/UDP/HTTP/WS/TLS,\nPre+Post DNS Private-LAN Guard)"]
    end

    subgraph Wire["tvpower-wire (Shared Rust Crate)"]
        Proto["Binary Framing, ChaCha20-Poly1305 AEAD,\nHMAC Auth, File/Clipboard Transfer"]
    end

    subgraph Agent["tvpower-agent (PC Companion: Windows / Linux / macOS)"]
        AgentCore["Agent Session, Pairing & Sharing"]
        AgentOS["OS Backends\n(Input, Audio/Media, Gamepad, Tray, Service)"]
    end

    Android --> UniFFI_K --> Facade
    iOS --> UniFFI_S --> Facade
    WebUI --> HubAPI --> Facade

    Facade --> Discovery
    Facade --> Sessions
    Facade --> Storage
    Sessions --> Drivers
    Discovery --> Drivers
    Drivers --> Net
    Drivers --> Wire
    AgentCore --> Wire
    AgentCore --> AgentOS
    HubAPI -. "Optional embedded mode\n(--web flag)" .-> AgentCore
```

---

## 4. Core Technology Choice (ADR-001)

### Decision: Rust Workspace (`tvpower-core` + `tvpower-wire`) with UniFFI + Native UIs

| Criterion | **Rust Core + UniFFI (Recommended)** | Kotlin Multiplatform (KMP) | Flutter / React Native |
|---|---|---|---|
| **Android + iOS support** | First-class via **UniFFI** (idiomatic Kotlin & Swift) | First-class Kotlin/Android; Obj-C/Swift interop friction on iOS | Shared UI, but compromises native widgets, Lock Screen, BT HID, platform polish |
| **Web Server App (`tvpower-hub`)** | **Native single ~5 MB binary** (runs on PC, Pi, NAS, Docker with ~5 MB RAM) | Requires JVM (~150+ MB RAM) or Kotlin/Native server limitations | Cannot serve raw TCP/UDP/mDNS/SSDP from browser anyway |
| **Shared wire protocol with PC Server** | **100% shared crate** (`tvpower-wire`) — zero drift | Must still maintain separate Rust PC Server | Must still maintain separate Rust PC Server |
| **Concurrency, memory & battery** | Deterministic `tokio` async, zero GC pauses, tiny binary | Good on Android; K/N memory/threading caveats on iOS | Extra runtime overhead on mobile |
| **Tradeoff / Cost** | Team maintains Rust core + thin native UIs (Compose, SwiftUI, Web) | Faster initial Android onboarding | Faster single UI, weaker OS integration |

> **UI Layer Decision (`ADR-005`, Accepted):** Use **3 thin native UIs**—Jetpack Compose (Android), SwiftUI (iOS), and a lightweight embedded Web PWA (`tvpower-hub`)—all sitting over the single `tvpower-core` engine. Because the core owns protocol, discovery, session, storage, crypto, and sharing complexity, each native shell stays small while delivering first-class widgets, gestures, haptics, and inline keyboard behavior.

---

## 5. Repository Layout & Simplicity / Maintainability Guardrails

### 5.1 Deliberately Simple 5-Crate Workspace (Avoid Micro-Crate Sprawl)
Splitting a project into 10+ tiny crates creates `Cargo.toml` churn, trait-orphan friction, and navigation overhead without helping readability. TV Power v2 uses **5 purposeful crates** with crisp internal module boundaries (`pub` vs `pub(crate)`):

```text
tvpower-next/
├── Cargo.toml                     # Rust workspace root (5 crates total)
├── crates/
│   ├── tvpower-wire/              # Binary wire protocol, ChaCha20-Poly1305, HMAC, transfer codec (shared by Core & Agent)
│   ├── tvpower-core/              # Single headless engine with clean internal modules:
│   │   └── src/
│   │       ├── types/             # Domain models, Capability Facets, CoreCommand, DeviceState, Errors
│   │       ├── transport/         # Async LanTransport (TCP/UDP/HTTP/WS/TLS), pre+post DNS guard, WoL, bounded reads
│   │       ├── storage/           # SQLite migrations, DeviceRepo, .tvpower v2 backup/restore, SecretStore trait
│   │       ├── discovery/         # Unified 3-stage DiscoveryEngine, PortSignature table, EntityResolver
│   │       ├── session/           # SessionManager, DeviceActor, slider coalescing, idle reaper, TransferManager
│   │       ├── drivers/           # Strictly isolated brand plugins — every brand uses the same 3-file template:
│   │       │   ├── webos/         #   protocol.rs (pure parsing/frames), discovery.rs (spec/probe), driver.rs (actor)
│   │       │   ├── samsung/
│   │       │   ├── sony/
│   │       │   ├── vizio/
│   │       │   ├── roku/
│   │       │   ├── firetv/
│   │       │   ├── androidtv/     # Shield + Android TV / Google TV
│   │       │   ├── appletv/
│   │       │   ├── kodi/
│   │       │   ├── plex/
│   │       │   ├── jellyfin/
│   │       │   ├── wifi_pc/       # Consumes tvpower-wire directly
│   │       │   └── smarthome/     # Home Assistant, Yeelight, future Hue/Matter
│   │       └── demo/              # Deterministic offline DemoMode states for UI previews & tests
│   ├── tvpower-ffi/               # Thin UniFFI bindings crate exporting CoreApp to Kotlin (Android) & Swift (iOS)
│   ├── tvpower-hub/               # Thin local Web Server (Axum HTTP/WS API + embedded static PWA assets)
│   └── tvpower-agent/             # Next-gen PC Companion (Windows / Linux / macOS; optional `--web` hub mode)
├── clients/
│   ├── android/                   # Thin Jetpack Compose (Material 3), Glance Widgets, Lock Screen, BT HID adapter
│   ├── ios/                       # Thin SwiftUI (sideloadable / open-source), Local Network / NWBrowser adapter
│   └── web/                       # Thin Svelte 5 + TypeScript PWA (embedded into tvpower-hub; primary iOS experience)
├── i18n/                          # Single canonical localization catalog (`en.toml`, `fr.toml`, ...) + codegen
├── docs/                          # Living specs, ADRs, wire protocol spec, capability matrix
└── .github/workflows/             # Cross-OS CI: Rust (Win/Lin/Mac), Android, iOS, Web, Contract Suite
```

### 5.2 Enforceable Code Readability & Simplicity Rules
Good architecture only stays maintainable if day-to-day code stays easy to read two years later. Every module in v2 follows these concrete guardrails:

1. **Boring, Obvious Code Over Clever Abstractions:** Prefer flat early returns, explicit data structs, and linear control flow over deep generic type gymnastics, proc-macro magic, or speculative "framework" layers.
2. **Rule of Three Before Abstracting:** Extract a shared helper when 3+ call sites duplicate real logic—or immediately when a **security or wire-protocol invariant** requires a single choke point (`LanTransport`, `tvpower-wire`, `process`, `PrefSchema`/SQLite). Never add an abstraction layer with only one implementation unless it is a genuine OS/FFI boundary (`NetworkAdapter`, `SecretStore`).
3. **Cohesion Over Arbitrary Size Limits:** Split files and functions by **responsibility**, never by arbitrary line counts. A cohesive 600-line protocol parser or command table that reads cleanly top-to-bottom is better than six fragmented 100-line files that force constant jumping. Split only when a file begins mixing unrelated concerns (as v1's `server.rs` mixed TCP listening, auth, file transfers, mDNS beacons, and Windows IPC).
4. **Shallow, Linear Control Flow:** Prefer guard clauses, early returns, and clear naming over deeply nested conditionals so readers can trace the happy path top-to-bottom without juggling mental state.
5. **One Identical Blueprint for Every Device Driver:** Every folder in `drivers/<brand>/` follows the exact same 3-file convention:
   - `protocol.rs` — **100% pure, I/O-free** wire builders & response parsers (trivially unit-tested in milliseconds).
   - `discovery.rs` — declarative `DiscoverySpec` (ports, SSDP/mDNS signatures, precedence) + single-host probe.
   - `driver.rs` — thin `DeviceDriver` wiring `protocol.rs` over `LanTransport` into typed `CapabilitySet` + `DeviceState`.
   - Reading *one* driver teaches a contributor how all 15 drivers work.
6. **No Magic Strings or Duplicated Schemas:** Device types, capability names, error codes, preference keys, and `i18n` keys are strongly typed enums/constants—invalid states fail at compile time rather than runtime.
7. **Minimal, Audited Dependency Footprint:** Prefer standard libraries and small, well-maintained crates over heavy transitive dependency trees so compile times stay fast and upgrades stay painless.
8. **High-Signal Module Docs & Comments:** Every module opens with a 2–4 line doc header stating *what it owns and what it explicitly does NOT own*. Inline comments explain *why* (e.g., a Sony Bravia PSK quirk or LG webOS Wake-on-LAN timing quirk), never *what* obvious code is doing.
9. **Small, Focused Commits & PRs:** Changes stay scoped to one subsystem/concern at a time so diffs remain quick to read, easy to review adversarially, and trivial to bisect or revert.

---

## 6. Clean Capability & Driver Architecture

### 6.1 Problem in v1
In v1, `DeviceCapabilities` had 30+ boolean flags, `RemoteDriver` combined unrelated methods (volume, apps, inputs, numpad, settings, polling), and `MainActivity` still had brand-specific `if (isWebOs) ... else if (isVizio) ...` blocks.

### 6.2 v2 Solution: Composable Capability Facets
Every driver implements a minimal **`DeviceDriver`** core plus an explicit set of **Capability Facets** (traits / descriptor structs). A device advertises *both* static baseline capabilities (known from its type) and **runtime-refined capabilities** (discovered after connecting—e.g. a Roku TV has live HDMI inputs while a Roku Stick does not; a Wi-Fi PC with sharing disabled dims the Share facet dynamically).

> For the full UniFFI- & WebSocket-safe Rust type signatures (`CoreApp`, `CapabilitySet`, `CoreCommand`, `DeviceSessionState`, `PairingStep`, `CoreError`, `NetworkAdapter`, `SecretStore`) and end-to-end pressure-test walkthroughs across LG webOS, Wi-Fi PC, Home Assistant, Volume Passthrough + HDMI Link, and Bluetooth HID, see **[CORE_CONTRACT.md](CORE_CONTRACT.md)**.

```rust
// Conceptual blueprint in `tvpower-core::types`
pub struct CapabilitySet {
    pub power: Option<PowerCap>,                 // Toggle | DiscreteOnOff | ScreenOff | Ambient | WakeOnLan
    pub navigation: Option<NavCap>,              // DPad, SwipePad, BackLong, MenuLong, Home, Guide, Info, Exit
    pub volume: Option<VolumeCap>,               // StepOnly | ExactSlider { min, max } + Mute
    pub channels: Option<ChannelCap>,            // UpDown + NumpadKeys
    pub media: Option<MediaCap>,                 // PlayPause, Seek, Skip, Stop, NowPlayingMetadata
    pub inputs: Option<InputCap>,                // CycleOnly | LivePicker
    pub apps: Option<AppsCap>,                   // Launchable list + local LAN icons + custom deep links
    pub keyboard: Option<KeyboardCap>,           // TypeAndSend | LiveIncremental | AutoPopOnFocus
    pub pointer: Option<PointerCap>,             // Touchpad | AirMouse | ScrollWheel
    pub display_audio: Option<DisplayAudioCap>,  // BrightnessSlider, PictureModes, SoundModes, AudioOutputs
    pub pc: Option<PcCap>,                       // Shortcuts, Gamepad(Xbox/KBM), Clipboard, FileTransfer, OpenUrl
    pub smart_home: Option<SmartHomeCap>,        // Lights, Thermostats, Covers, Fans, Switches, Scenes, Groups
    pub voice: Option<VoiceCap>,                 // PushToTalk LAN mic (e.g. Shield)
}
```

### 6.3 Unidirectional State, Intent & Dual-Path FFI/WebSocket Boundary
- **State & Command Path (Low-Frequency):** UI dispatches typed `CoreCommand` intents (`SendKey`, `SetVolume`, `LaunchApp`, `SendFiles`, etc.) and subscribes to immutable, coalesced `AppState` / `DeviceSessionState` streams (`Flow` in Kotlin, `AsyncStream` in Swift, WebSocket JSON frames in Web). Switching devices is instantaneous and race-free.
- **High-Frequency Input Fast Path (60–120 Hz):** Pointer movement, scroll wheel, Air Mouse deltas, and Gamepad sticks bypass JSON/state serialization completely—exposed as flat primitive FFI calls (`send_pointer_delta(dx: i16, dy: i16)`, `send_scroll(dx: i16, dy: i16)`, `send_gamepad_frame(...)`) over UniFFI and compact binary WebSocket frames (`ArrayBuffer`) in `tvpower-hub`.
- **Non-Blocking UI Thread Rule:** No FFI call ever blocks the Android Main Thread or iOS `MainActor`; all I/O and crypto execute strictly on `tvpower-core`'s `tokio` runtime.

### 6.4 Unified Pairing State Machine (`PairingSession`)
Instead of implementing 10 bespoke pairing dialogs × 3 UI platforms, `tvpower-core` drives every ecosystem's pairing through one typed state machine:

```rust
pub enum PairingStep {
    PromptOnTarget { help_key: I18nKey },                                // LG/Samsung Allow, Fire TV ADB prompt
    EnterPin       { length: u8, alphanumeric: bool, help_key: I18nKey },// Shield (6 hex), Vizio/Apple TV (4), Wi-Fi PC (6)
    EnterToken     { field_key: I18nKey, help_key: I18nKey },            // Sony PSK, Home Assistant Long-Lived Token
    EnterLogin     { allow_blank: bool, allow_api_key: bool },           // Kodi Basic Auth, Jellyfin Login / API Key
    Completed      { device: SavedDevice },
    Failed         { error: CoreError },
}
```
Android Compose, iOS SwiftUI, and the Svelte 5 PWA each implement **one** clean, generic pairing sheet that renders whichever `PairingStep` the core emits.

### 6.5 Structured Error & Recovery Contract (`CoreError`)
Core APIs never leak raw English exception strings or swallow failures into ambiguous booleans. Every error returns a typed `CoreError` carrying a localizable `I18nKey` and an optional `RecoveryAction`:
- **Variants:** `Offline`, `AuthExpired`, `PairingDeclined`, `PermissionRequired(PlatformPermission)`, `Unsupported`, `HostBlocked(PolicyReason)`, `Timeout`, `TransferFailed(TransferErrorCode)`, `StorageError`.
- **Recovery Actions:** `Retry`, `RepairDevice`, `OpenOsSettings(Accessibility | LocalNetwork | Firewall)`, `SwitchToManualIp`—allowing all 3 UIs to present actionable, localized banners and buttons consistently.

### 6.6 Adding a New Device in v2 (Checklist)
1. Create `crates/tvpower-core/src/drivers/<brand>/` (`protocol.rs`, `discovery.rs`, `driver.rs`) implementing `DeviceDriver` + relevant `CapabilityFacet`s + `DiscoverySignature`.
2. Register the driver in `DriverRegistry`.
3. Add a mock server entry in `tvpower-core`'s **Driver Conformance Test Suite**.
4. **Zero edits** required in Android Compose, iOS SwiftUI, Web PWA, Widgets, Pairing UI, Backup/Restore, or Discovery orchestration (unless inventing a genuinely brand-new capability facet).

---

## 7. Concurrency, Session Lifecycle & Battery Architecture

1. **Single-Owner Device Session Actor:**
   - Every active device gets a lightweight `tokio` actor holding its connection state, reconnect backoff state, and write queues.
   - **Zero lock-ordering deadlocks:** State is owned by one task; callers send commands over a bounded channel (`mpsc`) and read state from a lock-free `watch::Receiver<DeviceSessionState>`.
2. **Built-in Coalesced Control Queue (Replaces `LevelWriteQueue`):**
   - Continuous slider drags (Volume, OLED Brightness, Light Dimming, Thermostat) coalesce automatically in the actor: at most one in-flight request plus the latest pending value, with optimistic UI feedback and automatic rollback on failure.
3. **Instant Cooperative Cancellation:**
   - Every network call runs inside `tokio::select!` with a `CancellationToken`. Cancelling a discovery scan, switching devices, or aborting a file transfer immediately drops the underlying async socket—no orphaned blocking threads.
4. **Adaptive Power & Background Policy:**
   - UI sends explicit lifecycle signals (`AppLifecycle::Foreground`, `AppLifecycle::Background`, `AppLifecycle::ScreenOff`).
   - In `Foreground`: persistent sockets stay warm; polling drivers use adaptive intervals (e.g., 2 s while media is playing → 8 s while idle).
   - In `Background`: polling stops immediately; idle sockets close after a grace window (e.g., 20 s) unless an active foreground task (such as a **File Transfer** or Android **Keep-BT-Connected** service) holds a named `SessionLease`.
5. **Non-Blocking Transfer Engine:**
   - File transfers run inside `tvpower-core`'s `TransferManager` on a dedicated high-throughput stream with independent progress snapshots (`TransferState`), so the user can freely switch remotes, adjust TV volume, or minimize the app without blocking the UI or interrupting the transfer.

---

## 8. Unified Discovery, Networking & Security Architecture

### 8.1 Unified 3-Stage Discovery Engine (`tvpower-core::discovery`)
Every brand declares a **pure data `DiscoverySpec`** (SSDP STs, mDNS service types, UDP broadcast probe, TCP port list, precedence rules, and single-host verifier function):

1. **Stage 1 — Multicast & Broadcast (0–2.5 s, zero TCP noise):**
   - Shared SSDP listener (single socket multiplexed across LG, Samsung, Sony, Roku, Kodi, Plex).
   - Shared mDNS/Bonjour listener (uses native `NWBrowser` on iOS, `NsdManager`/multicast on Android, native mDNS on Linux/Win/Mac).
   - Shared UDP broadcast probes (Wi-Fi PC, Jellyfin 7359, Yeelight, Plex GDM).
2. **Stage 2 — Adaptive LAN Probe (Only When Needed / Paced):**
   - Single paced `/24` liveness sweep (configurable concurrency ceiling, strictly private-LAN subnets only, never public cellular).
   - Multi-port targeted verification on confirmed live hosts in deterministic priority order (`live > stage1 > saved`), plus a budgeted stealth-firewall fallback respecting port precedence (e.g., Shield `6466` always takes precedence over ADB `5555`).
3. **Stage 3 — Canonical Entity Resolver:**
   - Deduplicates multi-NIC hosts (e.g., Ethernet `.169` + Wi-Fi `.170` sharing one `serverId` / `UDN` / `MAC`) deterministically by preferring wired/lower-latency/stable interfaces.
   - Applies one universal naming formatter (`Brand (ServerName)` for multi-instance media servers, idempotent across rescans).

### 8.2 Centralized Security Policy (`tvpower-core::transport`)
Security invariants live in **one** transport module—drivers cannot accidentally bypass them:
- **Private-LAN Enforcement (Pre- and Post-DNS):** Every outbound LAN request validates both the target hostname/IP *and* the resolved `IpAddr` against private/link-local/loopback/CGNAT-VPN allowlists (preventing `.local` DNS rebinding and SSRF).
- **Redirects Disabled by Default:** Drivers that allow redirects must re-validate every hop against the private-LAN policy (or trusted GitHub release allowlist for self-updates).
- **Bounded Reads Everywhere:** All HTTP, WebSocket, and subprocess reads require an explicit byte cap and timeout.
- **Explicit TLS Trust Policies:** Self-signed LAN devices use scoped TOFU / cert-pinning or explicit private-LAN-only self-signed trust—never a global trust-all client.
- **Encrypted PC Companion Link (`tvpower-wire`):** ChaCha20-Poly1305 AEAD TCP framing, HMAC-SHA256 challenge-response pairing with lockout + version downgrade pinning, authenticated UDP motion/gamepad packets, and SHA-256 verified atomic `.part` file transfers.
- **Zero External Telemetry / CDN Leaks:** App icons and media artwork are fetched strictly from verified local LAN endpoints and cached locally with bounded disk eviction.

---

## 9. Storage, Credentials & Backup Architecture

Replace flat `SharedPreferences` + JSON strings with **versioned SQLite** inside `tvpower-core::storage` + an injected OS **`SecretStore`** trait:

```sql
-- Core normalized schema (illustrative)
devices (
  id              TEXT PRIMARY KEY,
  driver_type     TEXT NOT NULL,
  display_name    TEXT NOT NULL,
  endpoint        TEXT NOT NULL,          -- canonical host[:port] or bt_mac
  mac_addresses   TEXT,                   -- JSON array for WoL
  hardware_id     TEXT,                   -- UDN / serverId / resourceId / cert fingerprint
  sort_order      INTEGER NOT NULL,
  hdmi_link_json  TEXT,                   -- optional linked TV + HDMI input
  created_at_ms   INTEGER NOT NULL
);

device_settings (
  device_id       TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
  key             TEXT NOT NULL,
  value_json      TEXT NOT NULL,
  backup_scope    TEXT NOT NULL,          -- 'portable' | 'local_only'
  PRIMARY KEY (device_id, key)
);

device_shortcuts (
  device_id       TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
  slot_group      TEXT NOT NULL,          -- 'top_bar' | 'more' | 'apps' | 'extras_hidden'
  payload_json    TEXT NOT NULL,
  PRIMARY KEY (device_id, slot_group)
);

smart_home_groups ( ... );                -- Room groups + member join table with ON DELETE CASCADE
app_settings      ( key TEXT PRIMARY KEY, value_json TEXT NOT NULL, backup_scope TEXT NOT NULL );
```

**Why this eliminates entire classes of v1 bugs:**
- **Zero orphan keys:** Deleting a device cascades automatically across settings, shortcuts, caches, and credentials.
- **Zero live-mirror desync:** There is only `active_device_id` pointing to `devices.id`—no duplicate `tv_ip` / `tv_mac` / `client_key` mirrors.
- **Type-safe & portable `.tvpower` v2 backups:** Export serializes only `backup_scope = 'portable'` rows into a schema-versioned archive (`format_version: 2`); import runs every restored endpoint through `LanTransport`'s private-LAN validator and supports optional encrypted credential export (passphrase-protected Argon2id + ChaCha20-Poly1305) alongside a dedicated **v1 `.tvpower` importer** for seamless v1 → v2 migration.
- **Forward-only SQLite migrations & safety snapshots:** Schema upgrades run via numbered forward-only SQL migrations (`V001__initial.sql`, …) and automatically copy a pre-migration `.bak` snapshot before altering the database so a failed upgrade never corrupts user data.
- **Wire & cross-version compatibility:** `tvpower-wire` negotiates features via explicit capability bitmasks so newer/older clients and `tvpower-agent` versions interoperate cleanly without forcing simultaneous upgrades or re-pairing.
- **OS-native secret storage:** Pairing tokens, client keys, HA tokens, and Shield client certificates live in **Android Keystore**, **iOS Keychain**, or **OS keyring / restricted 0600 file** (Web Hub / PC Agent) via one `SecretStore` trait.

---

## 10. Multi-Platform Client Architecture

### 10.1 Platform Capability & Constraint Matrix

| Feature | Android (Compose) | iOS (SwiftUI) | Web Server App (`tvpower-hub` + PWA) |
|---|---|---|---|
| **All Wi-Fi TVs, Streamers, Media Apps, Smart Home** | Full | Full | Full (protocols run server-side in Rust) |
| **Wi-Fi PC Control (Trackpad, Keyboard, Shortcuts, Audio, Media, Gamepad, Share)** | Full | Full | Full (except hardware gyro Air Mouse unless HTTPS/DeviceMotion granted) |
| **Bluetooth PC HID Emulation** | **Full** (`BluetoothHidDevice` API) | **Unsupported by iOS OS** (gracefully omitted via platform capability) | N/A (host-dependent; Wi-Fi PC preferred) |
| **LAN Discovery** | `ConnectivityManager` + raw sockets + `NsdManager` | **`NWBrowser`** (Bonjour/mDNS) + unicast TCP sweep + manual IP *(no paid Apple multicast entitlement; see `ADR-010`)* | Full native OS sockets (SSDP + mDNS + UDP + TCP sweep) |
| **Background File Transfer** | Foreground Service (`dataSync`) | Background URLSession / short bg task + clear keep-screen-awake fallback | Server-native (runs continuously even if browser tab closes!) |
| **Home Screen Widgets / Quick Access** | Jetpack Glance Widgets + Lock Screen Notification + QuickPad | WidgetKit / App Intents *(sideloaded builds)*; **Installable Safari PWA** for zero-sideload iOS | Installable PWA (first-class on iOS Safari & desktop) + bookmarkable deep links per device |

### 10.2 Android Client (`clients/android`)
- **UI:** 100% Jetpack Compose + Material 3 with adaptive layouts (compact phone, landscape, tablet/foldable multi-pane).
- **Platform Adapters injected into `tvpower-core`:**
  - `AndroidNetworkAdapter` (`ConnectivityManager` Wi-Fi/VPN binding, Wi-Fi low-latency lock).
  - `AndroidSecretStore` (Android Keystore-backed encryption).
  - `AndroidBluetoothHidAdapter` (optional platform-only driver registered only on Android).
  - `AndroidTransferService` (Foreground Service bound to `TransferManager` state stream).

### 10.3 iOS Strategy & Client (`clients/ios`, `ADR-010` — Zero Apple Subscription)
Because TV Power will **not** rely on a paid Apple Developer Program subscription ($99/year), iOS support follows a clean two-tier strategy with zero paid Apple dependencies:
1. **Primary Zero-Friction iOS Experience — `tvpower-hub` Safari PWA:** Installable via Safari's **"Add to Home Screen"** with full-screen standalone mode, iOS safe-area insets, touch/scroll-wheel polish, and instant reconnect on wake. Because `tvpower-hub` runs natively on the user's PC, Pi, NAS, or Docker host, iOS users get **full SSDP/mDNS/UDP/WoL discovery for all 15 ecosystems** with zero sideloading, zero 7-day signing expiry, and zero Apple fees.
2. **Optional Native SwiftUI iOS App (`clients/ios`, Open-Source / Sideloadable):**
   - **UI:** 100% SwiftUI sharing the exact same layout grammar, theme tokens, and `i18n` keys as Android and Web; distributed as source / unsigned `.ipa` for users who sideload via AltStore, SideStore, TrollStore, or build with their own Xcode account.
   - **Platform Adapters injected into `tvpower-core`:**
     - `IosNetworkAdapter` (`NWPathMonitor`, `NWBrowser` for Bonjour/mDNS with `NSLocalNetworkUsageDescription` + `NSBonjourServices` including `_tvpower._tcp.` so Wi-Fi PCs, Android TV, Shield, Apple TV, Kodi, and Home Assistant discover cleanly *without* Apple's restricted multicast entitlement; SSDP-only TVs like LG/Samsung/Sony/Vizio/Roku are discovered via paced **unicast TCP sweep** + manual IP).
     - `IosKeychainSecretStore` (Keychain Services with `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`).

### 10.4 Web Server App (`crates/tvpower-hub` + `clients/web`)
Browsers cannot speak raw TCP/UDP, SSDP/mDNS, Wake-on-LAN, or self-signed TV TLS directly. `tvpower-hub` solves this cleanly by embedding **`tvpower-core`** on any always-on LAN machine (Windows/Linux/macOS PC via `tvpower-agent --web`, Raspberry Pi, NAS, or tiny scratch/distroless Docker image):

- **Frontend Stack (`ADR-009`):** **Svelte 5 + TypeScript** built via Vite into a tiny static bundle (`< 80 KB` gzipped) embedded directly into the Rust binary via `rust-embed` (zero Node.js runtime at deployment, first-class iOS Safari & Android Chrome PWA polish).
- **Server API:**
  - `GET /` serves the embedded Svelte 5 PWA directly from the binary.
  - `GET /api/v1/state` + `WS /api/v1/events` streams immutable `AppState` / `DeviceSessionState` updates (JSON) and receives both `CoreCommand` frames and compact binary `ArrayBuffer` frames for 120 Hz pointer/scroll/gamepad input.
  - `POST /api/v1/transfers` streams file uploads directly to a paired PC Agent (or local Downloads folder).
- **Deployment Targets & Docker Networking:**
  - **Embedded Mode:** `tvpower-agent --web` (1-click toggle in the Windows/Linux/macOS PC tray).
  - **Standalone Binaries:** Prebuilt static Linux `x86_64` & `arm64` binaries for Raspberry Pi, Mini PCs, and NAS boxes.
  - **Docker / OCI Image:** Minimal scratch/distroless container with a persistent `/data` volume (SQLite DB + credentials) and **`network_mode: host`** documented as required on Linux so SSDP (`239.255.255.250`), mDNS (`224.0.0.251`), and Wake-on-LAN broadcasts reach the LAN rather than getting trapped in Docker bridge NAT.
- **Web Security Hardening & Optional HTTPS:**
  - **DNS-Rebinding Defense:** Strictly validate `Host` and `Origin` headers on every HTTP/WebSocket request (reject arbitrary public origins).
  - **Pairing / Access PIN:** First-visit LAN pairing code (displayed in terminal/tray) issues an `HttpOnly; SameSite=Strict` session cookie so untrusted devices/scripts on the same Wi-Fi cannot silently control TVs or PCs.
  - **Local-Only Binding & Secure Contexts:** Binds to LAN/loopback by default; document optional HTTPS via user reverse proxy (Caddy / Traefik / **Tailscale Serve**) or local self-signed TLS so mobile Safari/Chrome can unlock Clipboard API and DeviceMotion/Air Mouse APIs that require a Secure Context (`https://`).

---

## 11. Next-Gen PC Companion Agent (`tvpower-agent`)

Evolve today's `pc-server` into clean workspace modules without losing its ~1–2 MB RAM, zero-installer footprint:

1. **Break up `server.rs` (3,000+ LOC in v1):** Split into `listener.rs`, `session.rs`, `transfer_handler.rs`, `discovery_beacon.rs`, and `ipc.rs`.
2. **Share `tvpower-wire` & `process` directly:** Zero duplicated crypto, framing, or subprocess plumbing.
3. **Declarative Tray / Menu-Bar Model:** Define one platform-agnostic `TrayMenuTree` (sections with dividers, live status rows, transfer progress + Cancel/Cancel All, Sharing toggle, Change Folder, Settings, Logs, Quit) rendered natively by Win32, macOS AppKit, and Linux AppIndicator/SNI so menu structure never drifts across OSes.
4. **Optional Embedded Web Hub (`--web`):** Allows a user's existing Windows/Linux/macOS PC Server to serve the TV Power Web Remote across their home LAN with one checkbox—no separate server required.
5. **Structured Logging:** Single leveled logger (`info` / `debug` / `error`) that logs session/transfer/clipboard events cleanly without ever leaking clipboard contents, file contents, or pairing secrets.

---

## 12. Shared Design System, UX Principles & Localization

1. **Single Tokenized Design System:** Define color palettes (dark/OLED/light/brand-tinted themes), spacing, corner radii, and semantic icon names in one JSON/TOML spec consumed by Compose, SwiftUI, and CSS variables.
2. **Shared Localization (`i18n/`):** One canonical key/translation catalog generates type-safe string resources for Android (`strings.xml`), iOS (`Localizable.strings`), Web (JSON), and Rust (`pc-server`), with CI verifying 100% key parity across locales.
3. **UX Invariants Learned from v1:**
   - **Never block the remote UI during file transfers:** Show a compact, dismissible/expandable progress banner with Cancel while keeping every remote & tab usable.
   - **Crystal-clear Sharing semantics:** Unified Share sheet with explicit *"Send to PC Clipboard"*, *"Send to Phone Clipboard"*, *"Send Files to PC"*, and unobtrusive character/line-count metadata badges for long clipboard payloads.
   - **Zero-friction first-run setup:** Auto-discover immediately, clearly indicate permission requirements (iOS Local Network, macOS Accessibility, Windows Service elevation), and make demo/offline mode accessible from Settings.
   - **Visual hierarchy for dense menus:** Category icons and dividers on shortcut/more drawers and PC tray menus to prevent visual fatigue.

---

## 13. Must-Maintain Feature Parity (Non-Negotiable v1 Capabilities)

A rewrite succeeds only if existing users do not lose features they rely on daily. Every capability below is a **hard parity requirement** for TV Power v2 (gated gracefully only where a host OS physically forbids it, such as Bluetooth HID peripheral emulation on iOS). Capabilities are separated cleanly into **Remote-Specific** (app/core-wide features independent of any single device) and **Device-Specific** across four broad categories: **TV**, **Streaming**, **PC**, and **Server / Agent**.

---

### 13.1 Remote-Specific Capabilities (Core & App-Wide)

#### Networking, VPN & Discovery
- **Tailscale & WireGuard VPN Compatibility:** First-class support for controlling remote LANs or devices over Tailscale (`100.64.0.0/10` CGNAT, MagicDNS/subnet routers) and WireGuard tunnels—never force-binding VPN-routed targets onto the raw Wi-Fi interface, while still routing local RFC1918 targets over Wi-Fi cleanly when split-tunnel VPN is active.
- **Deterministic Dual-NIC / Multi-Homed IP Selection:** Any device reachable over multiple interfaces (e.g., Ethernet + Wi-Fi sharing one `serverId`, `UDN`, or MAC—whether a TV, media server, PC, or Smart Home hub) must deduplicate deterministically, preferring the stable/wired interface rather than racing non-deterministically.
- **Full IPv4 & IPv6 LAN Support:** Bracketed IPv6 URLs, link-local (`fe80::`), ULA (`fd00::`), and IPv4-preferred mDNS/Bonjour resolution.
- **Hotspot / Tethered Subnets & Manual `IP[:port]` Entry:** Works on travel hotspots, multi-subnet VLANs, and custom/multi-instance Docker ports on a single host.
- **Automatic DHCP IP Healing & Port Re-Resolution:** Heals IP changes automatically via MAC / UDN / `serverId` and re-resolves ephemeral service ports after device reboots without losing shortcuts or pairings.
- **Wake-on-LAN (WoL) & Hardware IR Fallback:** Broadcast + directed WoL magic packets across local and tethered subnets, plus optional hardware IR blaster fallback on supported Android phones.
- **Multi-Phone Concurrent Pairing:** Unique per-install client identities (TLS certs, Ed25519 keys, client/device IDs) so multiple phones or browsers can pair and control the same device simultaneously without clobbering each other.
- **100% Local-Only Privacy Mode:** Zero accounts, zero telemetry/tracking, strictly local-LAN icon/artwork fetching (zero external CDN/Play Store calls), and an **Auto-Check Updates** toggle for completely air-gapped LAN operation.

#### Cross-Device Controls, UX & Portability
- **Volume Passthrough (`Volume Target`):** Route Volume, Mute, physical phone volume buttons, widgets, Lock Screen Remote, and QuickPad from any streamer, media player, or PC to a linked TV or PC (quick-switchable via long-press Mute).
- **TV HDMI Auto-Switch Link:** Automatically switch a linked TV to its configured HDMI input on first tap from any streamer, media player, or PC.
- **Air Mouse & One-Handed Scroll Wheel:** Gravity-compensated gyroscope aiming, automatic orientation lock, clutch-to-reposition, tap stabilization, resizable thumb-reach L/R click zones, auto-pause while typing, and 0% idle sensor drain.
- **Per-Device Remote Customization:** D-Pad / Touchpad / Swipe Pad mode switcher, Fullscreen Touchpad on hold, hideable Volume / Brightness / Channel / Extra buttons, Volume/Right pill swap, Highlight OK button, and haptic feedback toggles.
- **Adaptive Layouts:** Portrait, zero-scroll 2-column phone Landscape (with swappable left/right PC sides + inline Shortcuts/Numpad/Fn tabs), and Tablet (`600dp+`) layouts.
- **Quick Access Surfaces:** Home-screen widgets (Android Glance / iOS WidgetKit) with live connection dots, Lock Screen Remote with Away-From-Home auto-hide, Floating QuickPad (Android), and optional Bluetooth Keep-Connected low-power Sniff mode (Android).
- **Themes, Accents & Localization:** All 8 built-in dark/light themes, per-device theme & custom RGB/hex accent overrides, Keep Screen On, and full English + French localization with in-app language switcher.
- **Offline Encrypted `.tvpower` Backup & Restore:** AES/AEAD-encrypted single-file offline export/import preserving devices, tokens, shortcuts, themes, Smart Home groups, and preferences while excluding per-phone identity/ephemeral keys—including backward-compatible import of v1 `.tvpower` backups.
- **Offline Demo Mode & Test Lab:** Complete offline demo profiles across all supported ecosystems for hardware-free testing, UI verification, and first-run exploration.

---

### 13.2 Device-Specific Capabilities (4 Broad Categories)

#### 1. TV (`LG webOS`, `Samsung Tizen`, `Sony Bravia`, `Vizio SmartCast`, `Roku TV`)
- **LG webOS:** Native pointer cursor, Air Mouse, exact volume & OLED brightness sliders (plus optional Brightness vs Channel right-pill toggle), SDR/HDR10/Dolby Vision picture modes (with per-input/app range memory), Audio Output & sound modes (including `createAlert` → `luna` fallback for webOS 25/26 without signed manifests), Screen Off, live inputs, apps, WoL, and webOS 1.x compatibility.
- **Samsung Tizen:** WSS/WS control, Ambient/Art Mode, Frame full power-off, numpad, color keys, apps, and WoL.
- **Sony Bravia:** Pre-Shared Key (`X-Auth-PSK`), exact `0–100` volume slider, live Audio Output switcher, Screen Off (Picture Off), live inputs, apps, and WoL.
- **Vizio SmartCast:** 4-digit TV PIN pairing, exact `0–100` volume slider, live Picture Mode, Sound & Audio Output, live inputs, apps, numpad, captions, info, and exit.
- **Roku TV / Stick:** Zero-PIN ECP control, live inputs (Roku TV), apps, Replay, Find Remote, and Search.

#### 2. Streaming (`NVIDIA Shield`, `Android TV / Google TV`, `Amazon Fire TV`, `Apple TV`, `Kodi`, `Plex`, `Jellyfin`)
- **NVIDIA Shield & Android TV / Google TV:** ATV Remote v2 mutual-TLS (`6466`/`6467`) with 6-char PIN, Shield Voice Search via phone mic, Shield Companion (`8987`) mouse cursor + Air Mouse, live mid-sentence keyboard (auto-pop on focus without hijacking OS keyboard), apps, and custom deep links.
- **Amazon Fire TV:** ADB (`5555`) RSA key auth, D-Pad, media controls, channel keycodes, installed apps, and Settings (enforcing strict Shield `6466` precedence so Android TV / Shield with ADB enabled is never misclassified as Fire TV).
- **Apple TV:** Companion Link (HAP SRP-6a + ChaCha20-Poly1305 AEAD + OPACK), Swipe Pad, OK tap vs long-press, Siri, media skip, wake/sleep, installed apps, and live RTI keyboard.
- **Media Centers (`Kodi`, `Plex`, `Jellyfin`):**
  - In-app **Library Browser** (Recent, Movies, TV Shows → Seasons/Episodes, Music) with LAN artwork, live search, metadata previews, and 1-tap playback + **Pinned Library Shortcuts** in the idle top slot.
  - **Live Now Playing Bar** with drag-to-seek scrubbing + draggable **Expanded Now Playing Sheet** (collapsible movie/episode details, ±10 s/+30 s, Repeat/Shuffle, Stop).
  - **Combined Subtitles & Audio Tracks Sheet** (`Forced` / `SDH` / `Default` badges + Kodi ±1 s / ±100 ms sync offset & Reset).
  - **Jellyfin live Player switcher**, **Plex custom LAN PMS IP/token override**, multi-instance Docker port discovery, and uniform `Brand (ServerName)` naming.
- **Smart Home Peripherals (`Home Assistant`, `Yeelight LAN`):** *(Tracked alongside core ecosystems)* Lights (power, brightness, warm-to-cool Kelvin spectrum slider, RGB swatches), Thermostats (`climate.*` stepper, HVAC modes, °C/°F), Blinds/Covers (`Close/Stop/Open` + position %), Fans (speed %), Switches/Plugs, stateless Scenes/Scripts, **Dynamic Room Groups** with floating drag-and-drop drop dock, and unified inline lighting presets affecting only lights currently ON.

#### 3. PC (Remote Client — `Wi-Fi PC` & Android `Bluetooth HID`)
- **Trackpad, Touch & Couch Controls:** Sub-ms UDP trackpad (1-finger move/click, 2-finger right-click/scroll, pinch-to-zoom, long-press drag lock, laptop-style L/R click bar, one-handed Scroll Wheel), Air Mouse, and **Couch Remote** mode (D-Pad/Touchpad layout).
- **Keyboard & Shortcuts:** Inline keyboard with swipe typing, autocorrect, mid-sentence cursor editing, one-shot/locked modifiers (auto-adapting `Ctrl/Alt/Win` vs macOS `Opt/Cmd`), `Fn` deck (`F1`–`F12`, `Home/End/PgUp/PgDn`, `PrtSc`, `Caps`, `Menu`), customizable Top Bar & categorized More shortcuts (drag-and-drop organizer + category icons), and pinned PC Apps & Steam Games launcher.
- **Media, Audio & Gaming (Wi-Fi):** PC Audio Output Switcher with live volume/mute sync, live PC Now Playing strip, and **Hybrid Gamepad** (Xbox 360 via ViGEmBus on Windows / native `/dev/uinput` on Linux + zero-driver KB+Mouse presets & custom remapping across all OSes including macOS).
- **Encrypted Share UI (Wi-Fi):** Unified Share sheet with two-way plain-text Clipboard (with unobtrusive char/line count metadata on overflowing text), Paste on PC, Open Link on either device, and non-blocking background multi-file transfers (Foreground Service on Android, cancellable from phone or PC).

#### 4. Server / Agent (`tvpower-agent` & `tvpower-hub`)
- **Ultra-Lightweight Native Footprint:** Zero-admin portable default (~1–2 MB RAM), ChaCha20-Poly1305 AEAD TCP framing, HMAC-SHA256 challenge-response auth with V2 downgrade pinning, and authenticated UDP motion/gamepad input across Windows, Linux, and macOS.
- **OS System Integration & Packaging:**
  - **Windows:** Optional 1-click **Windows Service** (Session-0 UAC/Admin/Login screen control, fail-closed user impersonation, tray watchdog, frictionless 1-click upgrade handoff, Firewall check/fix).
  - **Linux:** Native `.deb`, Arch `.pkg.tar.zst`, `.rpm`, and portable `.AppImage` packages with `systemd` + `udev` `/dev/uinput` rules (Wayland, X11 & login screen), PipeWire/PulseAudio (`pactl`/`wpctl`), `playerctl`, and `wl-clipboard`/`xclip`/`xsel`.
  - **macOS:** Universal Apple Silicon + Intel `.dmg` & CLI `.tar.gz`, `launchd` LaunchAgent, CoreGraphics/IOKit input, CoreAudio output switching, and Accessibility guidance.
- **Sharing Backend & Transfer Safety:** Configurable Share Folder (OS-default `Downloads/TVPower`), 1-click **Disable Sharing** (plus `--disable-sharing` / `--share-dir`), strict plain-text clipboard cap, safe `http`/`https` URL opening, SHA-256 verified atomic `.part` staging, symlink/junction & traversal defense, disk-space headroom checks, dead-peer stall recovery, and live tray transfer progress + Cancel / Cancel All.
- **Security, Tray UX & Operations:** Clean divider-grouped tray/menu-bar UI (PC IP, status, ViGEmBus/Accessibility status, live logs), pairing protection (**Lock New Pairings**, **Decline 15m**, per-IP rate limiting, fullscreen focus guard), privacy-safe Connection Logs viewer (never logging clipboard/file content or secrets), SHA-256 + redirect-verified self-updater, and optional embedded **`tvpower-hub` (`--web`)** serving the LAN Web Remote with Host/Origin DNS-rebinding defense and PIN session auth.

---

## 14. Quality Engineering, Testing & Release Strategy

To prevent the v1 cycle of repeated audits catching subtle regressions:

1. **Mandatory Driver Conformance Suite:** Every driver in `tvpower-core::drivers` runs the same automated test battery against an in-memory **Fake LAN Simulator**:
   - Connect, disconnect, reconnect backoff, idle timeout teardown.
   - Cancellation mid-handshake and mid-request (must finish in <100 ms with zero leaked tasks).
   - Malformed/truncated/oversized payloads (must never panic or OOM).
   - Public-IP & DNS-rebinding rejection (while permitting RFC1918, IPv6 ULA/link-local, and Tailscale CGNAT `100.64.0.0/10`).
   - Capability-to-command consistency (every advertised capability works; unsupported commands return typed `Unsupported` errors cleanly).
2. **Golden Wire-Protocol Tests:** Frozen binary test vectors for AEAD frames, HMAC handshakes, UDP motion/gamepad packets, and chunked file transfer framing shared between `tvpower-core` and `tvpower-agent`.
3. **UI Snapshot / Smoke Tests:** Compose screenshot/robolectric tests (Android), SwiftUI preview/snapshot tests (iOS), and Playwright smoke tests (Web PWA) driven by deterministic `DemoMode` states from `tvpower-core`.
4. **Privacy-Safe Diagnostic Ring Buffer & Support Export:** `tvpower-core` maintains a bounded in-memory diagnostic ring buffer (automatically redacting tokens, PSKs, clipboard text, and file contents) exposed via a 1-tap **"Copy / Export Diagnostics"** action in Android, iOS, Web, and PC Agent Settings so field issues can be debugged without `adb logcat`.
5. **Living Hardware & Protocol Quirks Registry ([PROTOCOL_QUIRKS.md](PROTOCOL_QUIRKS.md)):** Maintain the code-verified quirks reference harvested from v1 alongside driver conformance tests so the rewrite never reintroduces already-solved hardware, protocol, or OS bugs.
6. **License & Security Advisory Hygiene (`AGPL-3.0-or-later`):** Run `cargo-deny` in CI to enforce license compatibility with `AGPL-3.0-or-later` and catch vulnerable/unmaintained transitive crates automatically.
7. **Independent Versioning & Clean Releases:**
   - Separate version tracks and release-note sections cleanly (`Android`, `iOS`, `Web Hub`, `PC Agent`) generated from scoped commit prefixes / changelog fragments so PC Server notes never bleed into Mobile notes.
   - CI blocks merge unless **all** targets build and pass lint/clippy `-D warnings` (Linux, macOS, Windows, Android, iOS, Web).

---

## 15. Phased Rewrite & Migration Roadmap

Avoid a risky 12-month "big bang" rewrite where v1 stagnates while v2 isn't usable yet. Build v2 vertically in shippable slices:

| Phase | Milestone | Deliverable & Exit Criteria |
|---|---|---|
| **Phase 0** | **Workspace & Wire Unification** | Create Rust workspace; extract `tvpower-wire` + `process` from existing `pc-server`; verify 100% wire compatibility with TV Power v1 Android app via golden tests. |
| **Phase 1** | **Core Foundation** | Build `tvpower-core` modules (`types`, `transport` with pre+post DNS guard & Tailscale/WireGuard support, `storage` SQLite + `.tvpower` v1 importer, `discovery`, and `session` actors) with clear single-responsibility boundaries. |
| **Phase 2** | **First Vertical Slice (Web Hub + 3 Drivers)** | Port **Wi-Fi PC**, **LG webOS**, and **Jellyfin** using the 3-file driver template + Conformance Suite; ship **`tvpower-hub` + Svelte 5 PWA** (`ADR-009`) as both the proving ground for Capability Facets and the zero-friction iOS/desktop web remote. |
| **Phase 3** | **Full Ecosystem Parity** | Port remaining TVs (Samsung, Sony, Vizio, Roku), Streamers (Shield/Android TV, Fire TV, Apple TV), Media (Kodi, Plex), and Smart Home (Home Assistant, Yeelight) with full conformance tests against §13. |
| **Phase 4** | **Android v2 (Compose)** | Build `clients/android` over `tvpower-ffi` (UniFFI Kotlin) under `io.github.wikid24.tvpower` (`ADR-008`) with Jetpack Compose, Glance Widgets, Foreground Transfer Service, Android-only Bluetooth HID adapter, and seamless `.tvpower` v1 backup import for side-by-side v1 → v2 migration. |
| **Phase 5** | **iOS v1 (SwiftUI Sideloadable)** | Build `clients/ios` over `tvpower-ffi` (UniFFI Swift XCFramework) under `io.github.wikid24.tvpower` (`ADR-008`, `ADR-010`) with SwiftUI, `NWBrowser` + unicast TCP discovery fallback (no paid multicast entitlement needed), Keychain store, and unsigned `.ipa` / build-from-source release. |
| **Phase 6** | **PC Agent v2 & Unified Release** | Migrate `pc-server` onto `tvpower-agent` (declarative tray, modular session/sharing, `io.github.wikid24.tvpower.agent` identifiers across Windows Service / Linux systemd / ad-hoc macOS LaunchAgent, optional `--web` hub mode) and ship unified multi-platform release pipeline. |

---

## 16. Architecture Decision Records (ADR Log)

| ID | Decision | Status | Summary |
|---|---|---|---|
| **ADR-001** | Rust (`tvpower-core`) + UniFFI as shared core | Proposed | Single engine for Android, iOS, Web Hub, and shared wire crate with PC Agent. |
| **ADR-002** | Capability Facets over flat boolean flags | Proposed | Drivers compose typed capability facets; UI renders facets without brand checks. |
| **ADR-003** | SQLite + `SecretStore` trait over `SharedPreferences` | Proposed | Foreign-key cascading deletes, schema migrations, zero live-mirror desync. |
| **ADR-004** | Local Web Server (`tvpower-hub`) proxies LAN protocols | Proposed | Overcomes browser raw-socket/SSDP/TLS limits while enabling zero-install browser control. |
| **ADR-005** | 3 thin native UI shells (Compose + SwiftUI + Web PWA) | **Accepted** | Core handles ~85% of complexity; native UIs give first-class gestures, inline keyboard, haptics, widgets, and tiny binaries without cross-platform UI bridge friction. |
| **ADR-006** | 5-crate workspace + 3-file driver blueprint over micro-crates | Proposed | Keeps navigation, Cargo metadata, and onboarding simple while enforcing boundaries via module visibility and clear single-responsibility ownership. |
| **ADR-007** | Strictly 100% local LAN + user-managed VPN (no cloud/accounts) | **Accepted** | Never introduce cloud relays, accounts, or telemetry; remote access outside home Wi-Fi relies strictly on user-managed VPNs (Tailscale/WireGuard). |
| **ADR-008** | Retire `com.nic.lgpower` → GitHub namespace `io.github.wikid24.tvpower` | **Accepted** | Free, globally unique reverse-DNS namespace across Android (`applicationId`/Kotlin), iOS (`CFBundleIdentifier`), macOS (`launchd`/app bundle), and Linux packaging (`io.github.wikid24.tvpower.agent` for PC Agent); v1 users migrate side-by-side via `.tvpower` backup import. |
| **ADR-009** | Svelte 5 + TypeScript for `tvpower-hub` Web PWA | **Accepted** | Compiles to a tiny static bundle embedded directly in `tvpower-hub` (zero Node.js at runtime), delivering clean, readable templates and 60 fps reactive sliders/touchpad. |
| **ADR-010** | Zero paid Apple Developer subscriptions (PWA-first + sideloadable iOS, ad-hoc macOS) | **Accepted** | No $99/yr Apple Developer account: `tvpower-hub` Safari PWA provides zero-install, full-discovery iOS support; native SwiftUI iOS ships as open-source/unsigned `.ipa` using `NWBrowser` + unicast TCP discovery without Apple's restricted multicast entitlement; macOS Agent stays ad-hoc signed. |

---

## 17. Open Questions for Future Refinement

As this living document evolves, these remaining items are intentionally left open for future discussion:

1. **Smart Home Expansion Scope:** Leave v2.0 as-is (Home Assistant + Yeelight LAN backed by generic `SmartHomeCap` primitives), and revisit direct Philips Hue / WLED / Wiz drivers later based on need.

---

## Revision History

| Version | Date | Notes |
|---|---|---|
| `0.1` | 2026-12-29 | Initial living architecture & design blueprint grounded in TV Power v1 post-mortem. |
| `0.2` | 2026-12-29 | Elevated simplicity, code readability, and maintainability to Goal #1; simplified workspace from 10 micro-crates to 5 purposeful crates (`ADR-006`); added Rule of Three and uniform 3-file driver blueprint (§5.2). |
| `0.3` | 2026-12-29 | Replaced arbitrary line-count ceilings with cohesion / single-responsibility boundaries (split by unrelated concerns, never by line count). |
| `0.4` | 2026-12-29 | Added §13 Must-Maintain Feature Parity checklist covering Tailscale/WireGuard VPN routing, IPv4/IPv6, all 15 ecosystems & quirks, cross-device powers (Volume Passthrough, HDMI Link, Air Mouse), widgets/QuickPad, backups, PC Agent features, and Demo Mode. |
| `0.5` | 2026-12-29 | Promoted deterministic dual-NIC IP selection to general networking/discovery (§13.1) and reorganized §13 into Remote-Specific vs Device-Specific across 4 broad categories: TV, Streaming, PC, and Server / Agent. |
| `0.6` | 2026-12-29 | Locked in `ADR-007` (**Accepted**): strictly 100% local LAN + user-managed VPN (Tailscale/WireGuard) with zero cloud relays or accounts; kept remaining 5 items in §17 open for later discussion. |
| `0.7` | 2026-12-29 | Locked in `ADR-005` (**Accepted**): 3 thin native UI shells (Jetpack Compose + SwiftUI + lightweight Web PWA) over `tvpower-core`; 4 open questions remain in §17. |
| `0.8` | 2026-12-29 | Locked in `ADR-008` (**Accepted**): retire legacy `com.nic.lgpower` namespace across all platforms (Android, iOS, macOS, Linux) in favor of a fresh TV Power namespace with side-by-side `.tvpower` v1 backup migration. |
| `0.9` | 2026-12-29 | Finalized `ADR-008` (`io.github.wikid24.tvpower`), locked in `ADR-009` (**Svelte 5** Web PWA) and `ADR-010` (**Zero paid Apple subscription** — Safari PWA primary + open-source sideloadable SwiftUI iOS using `NWBrowser` + unicast TCP sweep, ad-hoc macOS), and left Smart Home expansion open as-is. |
| `0.10` | 2026-12-29 | Added Unified Pairing State Machine (§6.4), Structured `CoreError`/Recovery contract (§6.5), Dual-Path 120 Hz FFI/WebSocket boundary (§6.3), SQLite pre-migration snapshots & wire compatibility rules (§9), `tvpower-hub` Docker `network_mode: host` + HTTPS deployment spec (§10.4), privacy-safe diagnostic ring buffer, `PROTOCOL_QUIRKS.md` preservation, and `cargo-deny` AGPL license hygiene (§14). |
| `0.11` | 2026-12-29 | Linked companion [PROTOCOL_QUIRKS.md](PROTOCOL_QUIRKS.md) (code-verified v1 hardware/protocol/OS quirks) and [CORE_CONTRACT.md](CORE_CONTRACT.md) (pressure-tested UniFFI/WebSocket Core API & Type Contract). |
