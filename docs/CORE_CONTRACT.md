# TV Power v2 — Core API & Type Contract

> **Document Status:** Living Contract (`v0.1 — Pressure-Tested Draft`)  
> **Companion to:** [NEXT_GEN_ARCHITECTURE.md](NEXT_GEN_ARCHITECTURE.md) · [PROTOCOL_QUIRKS.md](PROTOCOL_QUIRKS.md)  
> **Goal:** Define the exact, minimal, UniFFI-safe & WebSocket-safe boundary between `tvpower-core` (Rust) and all thin UI shells (Jetpack Compose, SwiftUI, Svelte 5 Web PWA) — then pressure-test it against TV Power's hardest real-world devices before writing Phase 1 code.

---

## 1. Boundary Design Rules

1. **UniFFI & JSON-Friendly Types Only:** Every type crossing the core boundary uses plain structs, flat enums, primitives (`i16`, `i32`, `u32`, `u64`, `f32`, `bool`), `String`, `Vec<T>`, and `Option<T>`. No Rust lifetimes, trait objects, or deep generics cross the FFI boundary.
2. **Zero Brand Checks in UI:** UI shells never inspect `driver_id` (e.g., `"webos"`, `"jellyfin"`, `"home_assistant"`) to decide which buttons, sliders, sheets, or shortcuts to render. UI renders purely from `CapabilitySet` + `DeviceSessionState`.
3. **Two Clear Channels:**
   - **State & Command Path (Low-Frequency):** `dispatch(cmd: CoreCommand)` → coalesced `AppState` / `DeviceSessionState` / `TransferState` streams.
   - **Fast Input Path (60–120 Hz):** Flat primitive calls (`send_pointer_delta`, `send_scroll_delta`, `send_gamepad_frame`) with zero JSON allocation across UniFFI and compact binary `ArrayBuffer` frames over `tvpower-hub` WebSockets.
4. **Never Block UI Threads:** Every `CoreApp` method is either instant (lock-free atomic/channel push) or `async` running on `tvpower-core`'s `tokio` runtime.
5. **Cross-Device Superpowers Live in Core:** Volume Passthrough (`Volume Target`) and TV HDMI Auto-Switch Link are resolved inside `CoreApp` so Android, iOS, Web, Widgets, and Lock Screen inherit them identically with zero UI plumbing.

---

## 2. Core Entrypoint (`CoreApp`)

```rust
/// Single root facade exported via UniFFI (Kotlin/Swift) and wrapped by `tvpower-hub` (HTTP/WS).
pub struct CoreApp { /* owns tokio runtime, SQLite repo, SessionManager, DiscoveryEngine, TransferManager */ }

impl CoreApp {
    // ── Lifecycle & Bootstrap ────────────────────────────────────────────────
    pub fn start(
        config: CoreConfig,
        net: Arc<dyn NetworkAdapter>,
        secrets: Arc<dyn SecretStore>,
        extra_drivers: Vec<Arc<dyn ExternalDriver>>, // e.g. Android Bluetooth Classic HID only
    ) -> Result<Arc<Self>, CoreError>;

    pub fn set_lifecycle(&self, state: AppLifecycle); // Foreground | Background | ScreenOff

    // ── Reactive State Streams (Subscriptions) ───────────────────────────────
    pub fn subscribe_app_state(&self, cb: Box<dyn AppStateListener>) -> SubscriptionHandle;
    pub fn subscribe_device(&self, id: DeviceId, cb: Box<dyn DeviceStateListener>) -> SubscriptionHandle;
    pub fn subscribe_transfers(&self, cb: Box<dyn TransferStateListener>) -> SubscriptionHandle;
    pub fn subscribe_discovery(&self, cb: Box<dyn DiscoveryListener>) -> SubscriptionHandle;

    // ── Control & Command Path (Async / Non-Blocking) ────────────────────────
    pub async fn dispatch(&self, cmd: CoreCommand) -> Result<CommandAck, CoreError>;

    // ── High-Frequency Input Fast Path (60–120 Hz, Lock-Free Push) ───────────
    pub fn send_pointer_delta(&self, id: DeviceId, dx: i16, dy: i16);
    pub fn send_scroll_delta(&self, id: DeviceId, dx: i16, dy: i16);
    pub fn send_pointer_button(&self, id: DeviceId, button: PointerButton, down: bool);
    pub fn send_gamepad_frame(&self, id: DeviceId, frame: GamepadFrame);

    // ── Unified Discovery & Pairing ──────────────────────────────────────────
    pub fn start_discovery(&self, scope: DiscoveryScope);
    pub fn stop_discovery(&self);
    pub async fn start_pairing(&self, target: PairingTarget) -> Result<PairingStep, CoreError>;
    pub async fn submit_pairing(&self, session_id: String, input: PairingInput) -> Result<PairingStep, CoreError>;
    pub fn cancel_pairing(&self, session_id: String);

    // ── Backup, Diagnostics & LAN-Only Media Proxy ───────────────────────────
    pub async fn export_backup(&self, opts: BackupOptions) -> Result<Vec<u8>, CoreError>;
    pub async fn import_backup(&self, bytes: Vec<u8>, passphrase: Option<String>) -> Result<ImportSummary, CoreError>;
    pub async fn fetch_lan_icon(&self, icon_token: String) -> Result<Vec<u8>, CoreError>;
    pub fn export_diagnostics(&self) -> String;
}
```

> **Note on `icon_token`:** Drivers never expose raw arbitrary URLs directly to UI image loaders. `tvpower-core` registers verified private-LAN artwork URLs under opaque tokens and serves cached bytes through `fetch_lan_icon()` (or `GET /api/v1/icons/:token` in `tvpower-hub`), structurally guaranteeing zero off-LAN CDN leaks and working seamlessly behind `tvpower-hub`.

---

## 3. Composable Capability Facets (`CapabilitySet`)

A driver declares its baseline `CapabilitySet` statically and may **refine it live** after connecting (e.g., LG webOS downgrades `VolumeCap.mode` from `ExactSlider` to `StepOnly` when switching to HDMI ARC; Roku TV enables `inputs.live_picker` while Roku Stick disables it; Wi-Fi PC dims `pc.sharing_enabled` when PC Sharing is disabled).

```rust
pub struct CapabilitySet {
    pub category: DeviceCategory,               // Tv | Streaming | Pc | SmartHome
    pub power: Option<PowerCap>,
    pub nav: Option<NavCap>,
    pub volume: Option<VolumeCap>,
    pub channels: Option<ChannelCap>,
    pub media: Option<MediaCap>,
    pub media_library: Option<MediaLibraryCap>,
    pub inputs: Option<InputCap>,
    pub apps: Option<AppsCap>,
    pub keyboard: Option<KeyboardCap>,
    pub pointer: Option<PointerCap>,
    pub settings_sheets: Option<SettingsSheetsCap>, // Picture/Sound/AudioOutput pickers
    pub pc: Option<PcCap>,
    pub smart_home: Option<SmartHomeCap>,
    pub voice: Option<VoiceCap>,
}

pub struct PowerCap {
    pub toggle: bool,
    pub screen_off: bool,                       // LG webOS, Sony Bravia
    pub ambient_mode: bool,                     // Samsung Art/Ambient
    pub full_power_off_long_press: bool,        // Samsung Frame 3s hold
    pub wake_on_lan: bool,
}

pub struct NavCap {
    pub dpad: bool,
    pub swipe_pad: bool,
    pub ok_long_press: bool,                    // Apple TV, Shield
    pub back_long_press: bool,
    pub menu_long_press: bool,
    pub extra_keys: Vec<RemoteKey>,             // Captions, Guide, Info, Exit, Search, Replay, FindRemote, Settings, Colors
}

pub struct VolumeCap {
    pub mode: VolumeMode,                       // StepOnly | ExactSlider { min: i32, max: i32 }
    pub mute: bool,
    pub routed_to: Option<RoutedTargetInfo>,    // Populated automatically by Core when Volume Target is set!
}

pub struct SettingsSheetsCap {
    pub brightness_slider: Option<RangeSpec>,   // LG OLED Backlight (0..100)
    pub picture_modes: bool,                    // Supports optional dynamic-range tabs (SDR / HDR / DV)
    pub sound_modes: bool,
    pub audio_outputs: bool,                    // LG, Sony, Vizio, Wi-Fi PC
}

pub struct MediaCap {
    pub transport_controls: bool,               // Play/Pause/Stop/Prev/Next/RW/FF
    pub now_playing: bool,
    pub scrubbable: bool,
    pub expanded_details: bool,
    pub repeat_shuffle: bool,
    pub tracks_picker: bool,                    // Subtitles + Audio streams
    pub track_sync_offset: bool,                // Kodi ±1s / ±100ms + Reset
}

pub struct PcCap {
    pub host_os: HostOs,                        // Windows | Linux | MacOs | Unknown (drives Cmd/Opt vs Ctrl/Win!)
    pub couch_remote: bool,
    pub shortcuts: bool,
    pub gamepad_modes: Vec<GamepadMode>,        // [Xbox360, KeyboardMouse] — macOS omits Xbox360 automatically!
    pub sharing: Option<SharingCap>,            // Clipboard, OpenUrl, FileTransfer + enabled flag
}

pub struct SmartHomeCap {
    pub supports_room_groups: bool,
    pub supports_presets: bool,
    pub supports_hub_import: bool,              // Home Assistant entity picker
    pub supports_lan_scan: bool,                // Yeelight LAN bulb scan
}
```

---

## 4. State Snapshots (`AppState`, `DeviceSessionState`, `TransferState`)

```rust
/// Global app-level state (device list, active selection, theme, language, discovery/transfer banners).
pub struct AppState {
    pub devices: Vec<DeviceSummary>,            // Ordered pills; never reorders unexpectedly
    pub active_device_id: Option<DeviceId>,
    pub active_theme_id: String,
    pub language_code: String,                  // "system" | "en" | "fr"
    pub demo_mode: bool,
    pub active_transfer_banner: Option<TransferBanner>, // Compact non-blocking banner shown on ANY screen
}

/// Live state for the currently viewed device (immutable snapshot pushed on change).
pub struct DeviceSessionState {
    pub device_id: DeviceId,
    pub display_name: String,
    pub connection: ConnectionStatus,           // Connected | Connecting | Checking | Offline | NeedsPairing
    pub capabilities: CapabilitySet,            // Runtime-refined capabilities
    pub power_state: PowerState,                // On | ScreenOff | Standby | Unknown
    pub volume: Option<VolumeState>,            // { level: Option<i32>, muted: bool, routed_to: Option<String> }
    pub brightness: Option<i32>,
    pub active_audio_output: Option<String>,
    pub now_playing: Option<NowPlayingState>,
    pub keyboard: Option<KeyboardLiveState>,    // { field_focused: bool, text: String, lock_leds: u8 }
    pub smart_home: Option<SmartHomeState>,     // Room groups + standalone entities + presets
    pub last_error: Option<CoreError>,          // Actionable banner with RecoveryAction
}

/// Independent background file-transfer state (never blocks switching devices).
pub struct TransferState {
    pub batch_id: Option<String>,
    pub target_device_id: Option<DeviceId>,
    pub target_device_name: String,
    pub phase: TransferPhase,                   // Idle | Running | Completed | Cancelled | Failed(CoreError)
    pub current_file_index: u32,
    pub total_files: u32,
    pub current_filename: String,
    pub file_bytes_sent: u64,
    pub file_bytes_total: u64,
    pub batch_bytes_sent: u64,
    pub batch_bytes_total: u64,
    pub speed_bytes_per_sec: u64,
}
```

---

## 5. Commands (`CoreCommand`)

```rust
pub enum CoreCommand {
    // ── Navigation, Power & Basic Controls ───────────────────────────────────
    SelectDevice      { id: DeviceId },
    Reconnect         { id: DeviceId },
    PowerAction       { id: DeviceId, action: PowerAction }, // Toggle | On | Off | ScreenOff | Ambient | FullOff
    SendKey           { id: DeviceId, key: RemoteKey, press: KeyPress }, // Tap | LongPress | Down | Up
    SendDigit         { id: DeviceId, digit: u8 },

    // ── Volume, Brightness & Settings Pickers ────────────────────────────────
    StepVolume        { id: DeviceId, delta: i32 },          // Auto-routed if Volume Target is configured!
    SetVolume         { id: DeviceId, level: i32 },          // Coalesced inside DeviceActor
    ToggleMute        { id: DeviceId },
    SetBrightness     { id: DeviceId, level: i32 },          // Coalesced inside DeviceActor
    FetchSettingSheet { id: DeviceId, sheet: SettingSheetKind }, // Picture | Sound | AudioOutput | Inputs
    ApplySetting      { id: DeviceId, sheet: SettingSheetKind, option_id: String, group_tab: Option<String> },

    // ── Apps, Keyboard & Voice ───────────────────────────────────────────────
    FetchApps         { id: DeviceId },
    LaunchApp         { id: DeviceId, app_id: String },
    SendText          { id: DeviceId, text: String },
    ApplyLiveEdit     { id: DeviceId, cursor_delta: i32, backspaces: u32, insert: String },
    SendPcShortcut    { id: DeviceId, combo: KeyCombo },
    VoiceStart        { id: DeviceId },
    VoicePcmChunk     { id: DeviceId, pcm_8k_s16le: Vec<u8> },
    VoiceStop         { id: DeviceId },

    // ── Media Library, Now Playing & Tracks ──────────────────────────────────
    SeekMedia         { id: DeviceId, position_ms: u64 },
    BrowseLibrary     { id: DeviceId, query: LibraryQuery },
    PlayLibraryItem   { id: DeviceId, item_id: String },
    FetchTracks       { id: DeviceId },
    SelectTrack       { id: DeviceId, kind: TrackKind, track_id: String },
    NudgeTrackSync    { id: DeviceId, kind: TrackKind, delta_ms: i32, reset: bool },

    // ── PC Sharing (Clipboard, Links & Files) ────────────────────────────────
    ReadPcClipboard   { id: DeviceId },
    WritePcClipboard  { id: DeviceId, text: String },
    PasteOnPc         { id: DeviceId, text: String },
    OpenUrlOnPc       { id: DeviceId, url: String },
    EnqueueFileTransfer { id: DeviceId, files: Vec<TransferSource> },
    CancelFileTransfer  { batch_id: String, cancel_all: bool },

    // ── Smart Home ───────────────────────────────────────────────────────────
    SmartSetEntity    { device_id: DeviceId, entity_id: String, action: SmartAction },
    SmartSetGroup     { device_id: DeviceId, group_id: String, action: SmartGroupAction },
    SmartApplyPreset  { device_id: DeviceId, group_id: String, preset_id: String },
    SmartMutateGroup  { device_id: DeviceId, op: GroupMutation }, // Create | Rename | Delete | MoveMember

    // ── Device Management & Preferences ──────────────────────────────────────
    UpdateDeviceMeta  { id: DeviceId, patch: DevicePatch },  // Rename, endpoint, MAC, VolumeTarget, HdmiLink, Theme
    ReorderDevices    { ordered_ids: Vec<DeviceId> },
    DeleteDevice      { id: DeviceId },                      // SQLite CASCADE cleans everything automatically!
    SetAppPref        { key: AppPrefKey, value: PrefValue },
}
```

---

## 6. Unified Pairing & Error Contracts

```rust
pub enum PairingStep {
    PromptOnTarget { help_key: String },                                 // LG/Samsung Allow, Fire TV ADB
    EnterPin       { length: u8, alphanumeric: bool, help_key: String }, // Shield (6), Vizio/Apple TV (4), PC (6)
    EnterToken     { field_key: String, help_key: String },              // Sony PSK, Home Assistant token
    EnterLogin     { allow_blank: bool, allow_api_key: bool },           // Kodi Basic Auth, Jellyfin Login/API Key
    Completed      { device_id: DeviceId },
    Failed         { error: CoreError },
}

pub struct CoreError {
    pub kind: ErrorKind,
    pub message_key: String,                    // Canonical i18n key (never raw English exceptions)
    pub detail_params: Vec<String>,             // Safe substitution args (no secrets/tokens)
    pub recovery: Option<RecoveryAction>,
}

pub enum ErrorKind {
    Offline, AuthExpired, PairingDeclined, PermissionRequired,
    Unsupported, HostBlocked, Timeout, TransferFailed, StorageError,
}

pub enum RecoveryAction {
    Retry,
    RepairDevice,
    OpenOsSettings(OsSettingsTarget),           // Accessibility | LocalNetwork | Firewall | Bluetooth
    SwitchToManualIp,
    CheckPcSharingToggle,
}
```

---

## 7. Injected Platform Adapter Traits (Only 3 Small Boundaries)

```rust
/// 1. OS Networking & Power Lease Adapter (implemented thinly per OS: Android / iOS / Native Rust Hub)
pub trait NetworkAdapter: Send + Sync {
    /// Returns the OS-native interface/network handle for private LAN targets, or `None` for
    /// VPN-routed (Tailscale/WireGuard) and tethered hotspot targets.
    fn route_for_host(&self, host: &str) -> RouteDecision; // BindLan(u64) | SystemDefault
    /// Private IPv4 subnets eligible for LAN discovery (never public cellular subnets).
    fn local_private_subnets(&self) -> Vec<LocalSubnet>;
    /// Optional OS-native Bonjour/mDNS browse hook (`NWBrowser` on iOS; native mDNS on Android/Desktop).
    fn start_mdns_browse(&self, service_types: Vec<String>, sink: Arc<dyn MdnsSink>) -> Option<Box<dyn CancelHandle>>;
    /// Requests OS Wi-Fi wake/latency mode (e.g. Android `WIFI_MODE_FULL_LOW_LATENCY` vs `HIGH_PERF`).
    fn set_wifi_mode(&self, mode: WifiPerfMode); // Normal | HighPerfBulk | LowLatencyInteractive
}

/// 2. OS Secret Vault Adapter (Android Keystore / iOS Keychain / 0600 keyring on Hub & Agent)
pub trait SecretStore: Send + Sync {
    fn get(&self, key: &str) -> Result<Option<Vec<u8>>, CoreError>;
    fn set(&self, key: &str, value: &[u8]) -> Result<(), CoreError>;
    fn delete(&self, key: &str) -> Result<(), CoreError>;
}

/// 3. Optional Platform-Only Driver Hook (used exclusively by Android for Classic Bluetooth HID)
pub trait ExternalDriver: Send + Sync {
    fn driver_id(&self) -> String;
    fn capabilities(&self) -> CapabilitySet;
    fn dispatch_command(&self, endpoint: &str, cmd: CoreCommand) -> Result<CommandAck, CoreError>;
    fn send_fast_pointer(&self, endpoint: &str, dx: i16, dy: i16);
    fn send_fast_scroll(&self, endpoint: &str, dx: i16, dy: i16);
}
```

---

## 8. Pressure-Test Walkthroughs (Zero Brand Hacks Verification)

To prove the contract holds without leaking brand logic into UI, we trace **5 demanding real-world scenarios** end-to-end:

### Test A — LG webOS TV (Picture Modes, ARC Volume Downgrade, OLED Brightness, Air Mouse)
1. **Connect:** `WebOsDriver` registers without legacy `com.lge.test` signatures (`PROTOCOL_QUIRKS.md` §2.1), emits `CapabilitySet` with `power.screen_off = true`, `pointer = Touchpad + AirMouse`, `settings_sheets = { brightness_slider: 0..100, picture_modes: true, sound_modes: true, audio_outputs: true }`, and `volume.mode = ExactSlider(0..100)`.
2. **User switches Audio Output to HDMI eARC:** UI dispatches `ApplySetting(AudioOutput, "external_arc")`. Driver updates output, detects ARC (`adjustVolume == false`), and emits an updated `DeviceSessionState` with `capabilities.volume.mode = StepOnly`. **UI automatically swaps the volume slider to step buttons with zero LG-specific code.**
3. **User opens Picture Modes:** UI dispatches `FetchSettingSheet(Picture)`. Driver returns a `SettingSheet` containing **tabs** (`["SDR", "HDR10", "Dolby Vision"]`, active tab auto-detected or recalled per `(tvId, foregroundAppId)`) and options (`"normal"` labeled `"Standard"`, etc.). **UI renders a generic tabbed picker sheet**—works identically for LG webOS and Vizio!
4. **User drags OLED Brightness slider:** UI sends `SetBrightness(65)`. `DeviceActor` coalesces rapid drags and tunnels `backlight` through `createAlert`/`closeAlert` internally.

### Test B — Wi-Fi PC on macOS (OS-Adaptive Keyboard, Share, Non-Blocking Transfer, Gamepad)
1. **Connect:** `WifiPcDriver` finishes V2 ChaCha20-Poly1305 + HMAC handshake and emits `PcCap { host_os: MacOs, gamepad_modes: [KeyboardMouse], sharing: Some(SharingCap { enabled: true, max_clipboard_bytes: 61440 }) }`.
2. **UI adapts cleanly with zero brand checks:** Keyboard bar reads `pc.host_os == MacOs` → renders `Opt` / `Cmd` labels; Gamepad reads `pc.gamepad_modes` (length 1) → hides the Xbox 360 toggle automatically; Top Bar renders the Share button with icon because `pc.sharing.is_some()`.
3. **User sends 3 large videos while switching to LG TV:** UI dispatches `EnqueueFileTransfer(files)` → `TransferManager` opens a dedicated `AUTH_MODE_TRANSFER` stream, asks `NetworkAdapter.set_wifi_mode(HighPerfBulk)` (releasing `LowLatencyInteractive` to prevent heat), and streams progress on `AppState.active_transfer_banner` + `TransferState`. User taps `SelectDevice(lg_tv)` and adjusts TV volume while the compact banner stays live with Cancel.
4. **User copies 25 KB text to PC clipboard:** `ReadPcClipboard` / `WritePcClipboard` returns `ClipboardPreview { text, char_count, line_count, truncated }` so the UI renders unobtrusive overflow metadata without parsing byte counts itself.

### Test C — Home Assistant Mixed Room Group (Lights + Blinds + Fan + Standalone Thermostat)
1. **Refresh:** `HomeAssistantDriver` runs one batched `GET /api/states` per hub and emits `SmartHomeState { groups, standalone_entities, presets }`.
2. **Group Card rendering:** Each `SmartGroup` carries pre-computed flags (`has_lights`, `any_light_on`, `avg_light_brightness`, `has_covers`, `avg_cover_position`, `has_fans`, `avg_fan_speed`) plus member chips. **UI renders only the sliders applicable to members in that group**, and `SmartSetGroup` / `SmartApplyPreset` targets only currently-ON lights inside `tvpower-core`.
3. **Thermostat & Scene:** `SmartEntityKind::Climate` (marked `groupable: false`) renders current temp + target stepper + dynamic `hvac_modes` pills; `SmartEntityKind::Scene` renders a 1-tap Run button. **Adding a direct Philips Hue or WLED driver later uses the exact same `SmartHomeState` with zero UI edits.**

### Test D — Cross-Device Volume Passthrough + TV HDMI Auto-Switch (NVIDIA Shield → LG TV)
1. User opens NVIDIA Shield remote (configured with `volume_target = lg_tv` and `hdmi_link = (lg_tv, "HDMI 2")`).
2. `CoreApp` automatically populates Shield's `DeviceSessionState.volume` from `lg_tv`'s live `VolumeCap` + `VolumeState` (with `routed_to: Some("Living Room LG")`).
3. User taps `D-Pad Right` on Shield → `CoreApp` fires `lg_tv`'s `ApplySetting(Inputs, "HDMI_2")` once (skipping if already on HDMI 2) and forwards `D-Pad Right` to Shield.
4. User presses physical phone `Volume Up` → `CoreApp` routes `StepVolume` / `SetVolume` straight to `lg_tv`! **Android, iOS, Web PWA, Widgets, and Lock Screen all work identically with zero duplicate routing code.**

### Test E — Android-Only Bluetooth Classic HID PC
1. On Android startup, `clients/android` passes `AndroidBluetoothHidDriver` in `extra_drivers`. On iOS and `tvpower-hub`, `extra_drivers` is empty.
2. When the user selects a paired Bluetooth PC on Android, `CoreApp` routes `SendKey`, `SendText`, `send_fast_pointer`, and `send_fast_scroll` to `ExternalDriver`, emitting `CapabilitySet` with `PcCap { host_os: Unknown, couch_remote: true, shortcuts: true, gamepad_modes: [], sharing: None }`.
3. **Android Compose renders the exact same PC trackpad/keyboard/Couch Remote screen** (with Share, Gamepad, and Audio Output naturally hidden because their capabilities are `None`!).

---

## 9. Contract Review Takeaways

Walkthroughs A–E uncovered two small types worth locking in from Day 1 (already reflected above):
1. **`SettingSheet` needs optional `tabs: Vec<SettingTab>`** (not just a flat `Vec<SettingOption>`) so LG webOS's `SDR / HDR10 / Dolby Vision` picture-mode tabs and any future tabbed settings sheet render generically.
2. **`ClipboardPreview` should include `char_count` and `line_count`** from `tvpower-core` so Android, iOS, and Svelte 5 display identical overflow metadata without each UI recounting Unicode scalars.

---

## Revision History

| Version | Date | Notes |
|---|---|---|
| `0.1` | 2026-12-29 | Initial UniFFI- & WebSocket-safe Core API & Type Contract, pressure-tested across LG webOS, macOS Wi-Fi PC, Home Assistant, Volume Passthrough + HDMI Link, and Android Bluetooth HID. |
