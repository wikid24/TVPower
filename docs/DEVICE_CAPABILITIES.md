# TVPower — Device Capability & API Comparison Matrix

Developer maintenance reference mapping transport protocols, authentication, live capabilities, UI extra buttons, and hard API limits across all **15 supported ecosystems**.

> **Single Sources of Truth in Code**
> - Capability flags: `app/src/main/java/com/nic/lgpower/core/DeviceCapabilities.kt`
> - Bottom extra buttons (available & defaults): `app/src/main/java/com/nic/lgpower/core/RemoteExtras.kt`
> - Unified driver interface & registry: `app/src/main/java/com/nic/lgpower/devices/RemoteDriver.kt`
> - Unified rich media-player controller & registry (Kodi / Plex / Jellyfin): `app/src/main/java/com/nic/lgpower/devices/media/MediaPlayerController.kt`
> - Per-phone backup exclusions & per-device cleanup: `app/src/main/java/com/nic/lgpower/core/DevicePrefKeys.kt` (`EXCLUDED_BACKUP_KEYS`, `EXCLUDED_BACKUP_PREFIXES`)
> - Capability parity tests: `DeviceCapabilitiesTest.kt`, `RemoteExtrasTest.kt`, `MediaPlayerRegistryTest.kt`, `WidgetCommandRoutingTest.kt`

---

## 1. Transport, Discovery, Auth & Multi-Phone Identity (All 15 Ecosystems)

| Ecosystem (`TvStore` type) | Category | Transport & Ports | Discovery | Pairing / Auth | Multi-Phone Client Identity | Backup-Excluded Keys |
|---|---|---|---|---|---|---|
| **LG webOS** (`webos`) | TV | WSS `3001` (SSAP + dynamic pointer WS) | SSDP | On-screen prompt → `client-key` | TV issues unique `client-key` per pairing | — |
| **Samsung Tizen** (`samsung`) | TV | WSS `8002` / WS `8001` | SSDP | On-screen Allow → `token` | Per-install client name (new pairings; legacy tokens preserved) | `samsung_client_install_id`, `samsung_client_name_*` |
| **Sony Bravia** (`sony`) | TV | HTTP `80` JSON-RPC (`/sony/*`) + SOAP IRCC | SSDP | Pre-Shared Key (`X-Auth-PSK`) | Stateless PSK (unlimited phones) | — |
| **Vizio SmartCast** (`vizio`) | TV | HTTPS `7345` (fallback `9000`) REST | SSDP | 4-digit TV PIN → `AUTH` token | Per-install `vizio_pair_device_id` (`tvpower-<8hex>`) | `vizio_pair_device_id` |
| **Roku TV / Stick** (`roku`) | TV | HTTP `8060` ECP REST | SSDP | None (Mobile App Control enabled) | Stateless ECP (unlimited phones) | — |
| **Android TV / Google TV** (`android_tv`) | TV | TLS `6466` (control) / `6467` (pair) ATV Remote v2 | mDNS | 6-char hex PIN + mutual TLS cert | Per-install TLS cert `CN=tvpower-<8hex>` + unique client name | `shield_client_priv_b64`, `shield_client_cert_b64`, `shield_client_install_id` |
| **NVIDIA Shield** (`shield`) | Streaming | TLS `6466`/`6467` (ATV v2 control & voice) + optional TCP `8987` (Companion mouse cursor) | mDNS | 6-char hex PIN + optional Companion pair | Unique `CN=tvpower-<8hex>` + unique port-6467 & port-8987 names (auto-rotates legacy `CN=tvpower`) | `shield_client_priv_b64`, `shield_client_cert_b64`, `shield_client_install_id`, `shield_mouse_key_*`, `shield_mouse_cert_*`, `shield_mouse_fp_*` |
| **Amazon Fire TV** (`fire_tv`) | Streaming | TCP `5555` ADB (RSA key auth) | mDNS / Subnet | On-screen ADB Debugging allow | Per-install RSA keypair | `shield_client_priv_b64`, `shield_client_cert_b64` |
| **Apple TV (Beta)** (`apple_tv`) | Streaming | Ephemeral TCP (`_companion-link._tcp.`, ChaCha20-Poly1305 AEAD + OPACK) | mDNS `_companion-link._tcp.` (`rpMd=AppleTV*` / `rpFl & 0x4000`) | 4-digit TV PIN (HAP SRP-6a Pair-Setup → Pair-Verify) | Per-phone Ed25519 keypair + random `clientId` + `"TV Power (<Model>)"` | `appletv_creds_<id>` (prefix `appletv_creds_`) |
| **Kodi** (`kodi`) | Media | HTTP `8080` JSON-RPC 2.0 (`/jsonrpc`) | mDNS / SSDP | Optional HTTP Basic Auth | Stateless JSON-RPC (unlimited phones) | — |
| **Plex Player** (`plex`) | Media | HTTP `32500` (player) / `32400` (PMS) | GDM UDP `32412` / `32414` | Optional `X-Plex-Token` | Per-install `plex_client_identifier` (`X-Plex-Client-Identifier`) | `plex_client_identifier` |
| **Jellyfin** (`jellyfin`) | Media | HTTP/HTTPS `8096` / `8920` REST | UDP `7359` | Sign-in token or API key | Per-install `DeviceId` (`tvpower-android-<8hex>`) | `jellyfin_client_device_id` |
| **Wi-Fi PC** (`wifi_pc`) | PC | TCP `47891` (ChaCha20-Poly1305 AEAD control) + UDP `47892` (AEAD/HMAC motion & gamepad) | UDP `47890` | 6-digit PIN → 32-byte PSK | Independent per-client sessions on PC Server | `wifi_pc_v2_pin_*` |
| **Bluetooth PC** (`bt_pc`) | PC | Classic Bluetooth HID Device Profile | Android BT Scan | Standard OS BT pairing | OS Bluetooth HID bond | — |
| **Yeelight Lights** (`smart_home`) | Smart Home | TCP `55443` JSON-RPC | SSDP UDP `1982` | LAN Control toggle in Yeelight app | Stateless LAN socket | — |
| **Home Assistant** (`smart_home`) | Smart Home | HTTP/HTTPS `8123` REST (`/api/states`, `/api/services/*`) | mDNS `_home-assistant._tcp.` | Long-Lived Access Token (`Authorization: Bearer`) | Reusable per-hub Bearer token (unlimited phones) | — |

---

## 2. TV & Streaming Box Capabilities (`DeviceCapabilities`)

Legend: **Yes** = implemented & backed by protocol · **Limit** = hard TV/box protocol restriction (intentionally omitted) · **N/A** = not applicable to form factor.

| Capability | LG webOS | Sony Bravia | Vizio SmartCast | Samsung Tizen | Roku TV | Android TV | NVIDIA Shield | Amazon Fire TV | Apple TV (Beta) |
|---|---|---|---|---|---|---|---|---|---|
| **Power & Wake-on-LAN** | Yes (SSAP + WoL + IR) | Yes (RPC + WoL + IRCC) | Yes (Key + WoL) | Yes (WS + WoL + IR) | Yes (ECP + WoL) | Yes (ATV v2) | Yes (ATV v2) | Yes (ADB) | Yes *(Companion Wake/Sleep; no WoL)* |
| **Exact Volume Slider (0–100)** | Yes (`LevelWriteQueue`) | Yes (`LevelWriteQueue`) | Yes (`LevelWriteQueue`) | Limit (Vol+/− keys only) | Limit (Vol+/− keys only) | Limit (Vol+/− keys only) | Limit *(steps via ATV v2)* | Limit (Vol+/− keys only) | Limit *(Vol+/− keys; CEC/eARC)* |
| **Post-Drag Volume Refresh** | Yes | Yes | Yes | N/A | N/A | N/A | N/A | N/A | N/A |
| **OLED / Backlight Pill** | Yes (`LevelWriteQueue`) | Limit | Not wired *(API exists)* | Limit | Limit | Limit | N/A | N/A | N/A |
| **Live Input List & Switch** | Yes (`getExternalInputList`) | Yes (`getCurrentExternalInputsStatus`) | Yes (`devices/name_input`) | Limit (Source key only) | Yes (`query/apps` TV inputs) | Limit (Input key only) | N/A | N/A | N/A |
| **TV HDMI Link Target** | Yes | Yes | Yes | Yes | Yes | Yes | N/A | N/A | N/A |
| **Picture Mode Picker** | Yes *(SDR / HDR10 / Dolby Vision)* | Limit *(no reliable JSON-RPC list)* | Yes *(live TV `ELEMENTS`)* | Limit | Limit | Limit | N/A | N/A | N/A |
| **Sound Mode Picker** | Yes *(inside tabbed Sound sheet)* | Limit | Yes *(EQ inside Sound sheet if exposed)* | Limit | Limit | Limit | N/A | N/A | N/A |
| **Audio Output Switcher** | Yes *(9 outputs + live active check)* | Yes *(`outputTerminal`: Speaker / ARC / HDMI)* | Yes *(`speakers`: Auto / On / Off)* | Limit | Limit | Limit | N/A | N/A | N/A |
| **Screen Off (Audio Only)** | Yes (SSAP + 404 guard + Widget) | Yes (`setPowerSavingMode` + Widget) | Limit | Ambient / Art Mode | Limit | Limit | N/A | N/A | Screensaver |
| **Keyboard / Text Input** | Type & Send (SSAP + Luna IME) | Type & Send (`setTextForm`) | Limit *(no REST text API)* | Type & Send (Base64 WS) | Type & Send (ECP `Lit_`) | Live mid-sentence IME | Live mid-sentence IME | Type & Send (`adb input text`) | Live focus + pre-fill/replace/clear (RTI `bplist00`) |
| **Voice Search (Phone Mic)** | Limit | Limit | Limit | Limit | Limit | Limit | Yes *(ATV v2 TLS `6466`)* | Limit | Limit *(Siri button only)* |
| **Pointer Touchpad & Air Mouse** | Yes *(native pointer WS)* | Limit | Limit | Limit | Limit | Limit | Yes *(Companion `8987`)* | Limit | Limit |
| **Swipe Pad** | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes *(tap OK / hold OK)* |
| **App Shortcuts** | Live LAN apps + icons | Live LAN apps + icons | Curated catalog (`/app/launch`) | Curated + deep launch | Live LAN apps + icons | Curated + custom deep links | Curated + custom deep links | Live installed packages (ADB) | Live LAN apps + custom bundle ID / URL deep links |
| **Numpad (`123`)** | Yes | Yes | Yes | Yes | Yes | Yes | N/A | N/A | N/A |
| **Color Buttons (R/G/Y/B)** | Yes | Yes | Limit | Yes | Limit | Limit | N/A | N/A | N/A |
| **Volume Passthrough Source** | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes |

---

## 3. Media Player Capabilities (Kodi, Plex, Jellyfin)

| Capability | Kodi | Plex Player | Jellyfin |
|---|---|---|---|
| **Exact Volume Slider + `LevelWriteQueue`** | Yes (`Application.SetVolume`) | Yes (`/player/playback/setParameters`) | Yes (`SetVolume` remote command) |
| **Library Browser (Recent / Movies / TV / Music)** | Yes (JSON-RPC) | Yes (LAN PMS `32400` + custom IPv4/IPv6 + token) | Yes (REST `/Items`) |
| **Now Playing Bar + Drag-to-Seek Scrubbing** | Yes (batched JSON-RPC 2.0 + adaptive idle backoff) | Yes (timeline poll) | Yes (Sessions poll) |
| **Expanded Now Playing Sheet + Episode/Movie Details** | Yes | Yes | Yes |
| **Pinned Library Shortcuts (Idle Top Slot)** | Yes | Yes | Yes |
| **Combined Subtitles & Audio Tracks Sheet (`Tracks`)** | Yes (`Player.SetSubtitle` / `SetAudioStream`) | Yes (`setStreams`) | Yes (`SetSubtitleStreamIndex` / `SetAudioStreamIndex`) |
| **Subtitle & Audio Sync Offset (±1 s / ±100 ms / Reset)** | Yes (`Input.ExecuteAction` subtitle/audiodelay) | Limit *(no player API)* | Limit *(no remote session API)* |
| **Multi-Player Session Switcher** | N/A (single host) | Target player per device | Yes (live **Player** switcher via Input button) |
| **Keyboard / Text Input** | Yes (`Input.SendText`) | Limit | Yes (`SendString`) |
| **OSD / Keymap Navigation** | Yes (Kodi 19+ `Input.ButtonEvent` KB keymap + `< 19` fallback) | Yes (`/player/navigation/*`) | Yes (`SendCommand`) |

---

## 4. PC & Smart Home Capabilities

| Capability | Wi-Fi PC (`wifi_pc`) | Bluetooth PC (`bt_pc`) | Home Assistant (`smart_home`) | Yeelight (`smart_home`) |
|---|---|---|---|---|
| **Trackpad + Scroll Wheel + Integrated L/R Click Zone** | Yes (UDP `47892` + TCP `47891`) | Yes (Native HID Mouse) | N/A | N/A |
| **Air Mouse (Gyro)** | Yes | Yes | N/A | N/A |
| **Live Keyboard + Hotkeys + Macros** | Yes | Yes (Native HID Keyboard) | N/A | N/A |
| **Couch Remote Mode (D-Pad + Media Bar)** | Yes | Yes | N/A | N/A |
| **Hybrid Gamepad (XInput / uinput)** | Yes (UDP `47892`) | Limit (HID mouse/kbd only) | N/A | N/A |
| **PC Audio Output Switcher & Volume Slider** | Yes (Windows WASAPI / macOS CoreAudio / Linux `pactl` + `wpctl`) | Limit (Consumer Vol+/−/Mute only) | N/A | N/A |
| **PC Now Playing Media Card** | Yes (Windows SMTC / Linux MPRIS) | Limit | N/A | N/A |
| **Encrypted Share (Clipboard, Links & Multi-File Transfer)** | Yes (PC Server v2.7.0+, ChaCha20-Poly1305 + SHA-256) | — | N/A | N/A |
| **Pinned Apps & Steam Games Launcher** | Yes | Limit | N/A | N/A |
| **Power / Wake-on-LAN & TV HDMI Auto-Switch** | Yes (Sleep/Lock + WoL + HDMI Link) | HDMI Link only (no WoL) | N/A | N/A |
| **Lights (Power, Brightness, Kelvin Spectrum CT, RGB, Presets)** | N/A | N/A | Yes (`light.*`) | Yes (TCP `55443`) |
| **Thermostats (Target Temp & HVAC Modes)** | N/A | N/A | Yes (`climate.*`, standalone) | N/A |
| **Blinds / Covers (`Close/Stop/Open` & Position %)** | N/A | N/A | Yes (`cover.*`, groupable) | N/A |
| **Fans (Power & Speed %)** | N/A | N/A | Yes (`fan.*`, groupable) | N/A |
| **Switches, Plugs & Scenes/Scripts** | N/A | N/A | Yes (`switch.*`, `scene.*`, `script.*`) | N/A |
| **Dynamic Room Groups & Floating Drop Dock** | N/A | N/A | Yes (Lights, Blinds, Fans, Switches, Plugs) | Yes (Lights) |

---

## 5. Protocol-Specific Endpoints & Firmware Quirks (Developer Notes)

### LG webOS (`devices/webos/`)
- **Registration (`WebOsClient.buildRegistration`):** Uses flat merged permissions **without** the legacy `com.lge.test` signed manifest (webOS 25/26 silently drop signed manifests).
- **Picture & Sound Writes (`WebOsCommands.lunaRequestImpl`):** Direct `ssap://settings/setSystemSettings` fails with `401` without the legacy signed manifest. Writes route through `ssap://system.notifications/createAlert` → `closeAlert` executing `luna://com.webos.settingsservice/setSystemSettings`.
- **Picture Mode Dynamic Ranges (`LgPictureModes.kt`):**
  - LG uses completely separate mode ID namespaces per active signal EOTF:
    - **SDR:** `vivid`, `normal` (*not* `standard`!), `eco`, `cinema`, `expert1`, `expert2`, `game`, `filmMaker`, `sports`
    - **HDR10 / HLG:** `hdrVivid`, `hdrStandard`, `hdrCinemaBright`, `hdrCinema`, `hdrGame`, `hdrFilmMaker`
    - **Dolby Vision:** `dolbyHdrVivid`, `dolbyHdrStandard`, `dolbyHdrCinemaBright`, `dolbyHdrCinema`, `dolbyHdrGame`, `dolbyHdrFilmMaker`
  - Newer webOS firmware blocks reading `pictureMode` via `ssap://settings/getSystemSettings` (`Some keys are not allowed for the request. ( pictureMode )`). `getPictureContextImpl()` tries `pictureMode`, checks `backlight`'s `dimension.dynamicRange`, and falls back to per-source memory keyed by `(tvId, getForegroundAppInfo.appId)` alongside the `SDR | HDR | Dolby Vision` tab bar.
- **Audio Output (`LgSoundOutputs.kt`, `WebOsCommands.kt`):**
  - Read: `ssap://com.webos.service.apiadapter/audio/getSoundOutput`, falling back to `ssap://audio/getVolume` → `volumeStatus.soundOutput`.
  - Write: `ssap://com.webos.service.apiadapter/audio/changeSoundOutput` (`{"output": ...}`) with alias retries (`external_optical` → `optical`, `bt_soundbar` → `bluetooth`, `headphone` → `wired_headphone`), falling back to `luna://com.webos.settingsservice/setSystemSettings` (`category: "sound"`, `soundOutput`).
  - Always updates `noteSoundOutput()` so `volumeNeedsKeys` immediately reflects whether exact `setVolume` works (internal speakers/headphones) vs key stepping (ARC/optical).
- **webOS 1.x Power/Screen Off Quirks:** `getPowerState` returning `404` / no-such-service falls back to treating an open command socket as `ON` (with a 10 s `ASSUMED_OFF_GRACE_MS` window after `turnOff()`). `turnOffScreen()` failing with `404` resets the Screen Off toggle and shows `lg_screen_off_unsupported`.

### Sony Bravia (`devices/sony/`)
- **Volume:** `POST /sony/audio` `getVolumeInformation` / `setAudioVolume` (`target: "speaker"`).
- **Audio Output:** `POST /sony/audio` `getSoundSettings` / `setSoundSettings` (**version `"1.1"`**, `target: "outputTerminal"`). Parses live available `candidate` entries (`speaker`, `audioSystem`, `hdmi`, `speaker_hdmi`, `headphone`).
- **Screen Off:** `POST /sony/system` `getPowerSavingMode` / `setPowerSavingMode` (`"pictureOff"` ↔ `"off"`). Works in both `MainExtrasBar` and `WidgetActionReceiver`.
- **Why no Picture/Sound Mode picker:** Sony Bravia IP Control does not expose a consistent JSON-RPC method to list/set picture or sound presets across generations (only blind toggle IRCC codes).

### Vizio SmartCast (`devices/vizio/`)
- **Transactional `HASHVAL` rule:** Every `PUT` to `/menu_native/dynamic/tv_settings/*` MUST first `GET` the endpoint and echo its current integer `HASHVAL` in `{"REQUEST":"MODIFY","VALUE":...,"HASHVAL":...}`.
- **Endpoints used:**
  - Volume & Mute: `GET /menu_native/dynamic/tv_settings/audio` (single call returns `volume`, `mute`, `speakers`, `eq`) + `PUT .../audio/volume`
  - Picture Mode: `GET`/`PUT /menu_native/dynamic/tv_settings/picture/picture_mode` (parses both string and object `ELEMENTS`, automatically matching the TV's active SDR/HDR options)
  - Audio Output (Speakers) & EQ: `GET`/`PUT .../audio/speakers` and `.../audio/eq`
- **Multi-phone pairing:** `vizio_pair_device_id` is generated per install and excluded from `.tvpower` backups.

### NVIDIA Shield & Android TV (`devices/androidtv/`)
- **Gboard hygiene:** Never send port-8987 IME queries on connect; route D-pad and text input over ATV Remote Protocol v2 (port `6466`) so the Shield never gets stuck on *"Use the keyboard on your mobile device"*.
- **Multi-phone certs:** `ShieldCert` generates a unique persistent `CN=tvpower-<8hex>` certificate per installation (auto-rotating legacy `CN=tvpower` certs on re-pair) so two phones don't overwrite each other in the Shield's TrustStore.

### Apple TV (Beta) (`devices/appletv/`)
- **Ephemeral Companion port:** `_companion-link._tcp.` picks a new TCP port after every Apple TV reboot; `AppleTvSessionManager` fast-tries the cached `ip:port` and automatically re-resolves via Bonjour (`AppleTvDiscovery.resolveEndpoint`) and updates `TvStore.updateEndpoint` while preserving `udn` (Bonjour service name).
- **Discovery filtering:** Macs and HomePods also advertise `_companion-link._tcp.`; `AppleTvDiscovery.isAppleTvTxt` accepts only `rpMd=AppleTV*` (or `rpFl & 0x4000` when `rpMd` is missing) while holding a `WifiManager.MulticastLock`.
- **Select tap vs. long-press:** A bare `_hidC` Select down+up triggers long-press on tvOS Home (app jiggle). Normal `OK` calls `tapSelect()` (`_hidC` Select down → 20 ms → up → `_hidT` Click at `1000,1000`); holding D-Pad/SwipePad `OK` calls `holdButton(SELECT)`; holding `Home` calls `holdButton(HOME)` (Control Center).
- **RTI keyboard (`BinaryPlist.kt`):** Real tvOS hardware returns an empty `_tiStart` response and delivers the `NSKeyedArchiver` `_tiD` (`sessionUUID` + `contextBeforeInput`) in pushed `_tiStarted` events; `CompanionClient` caches `_tiD` live and sends `RTIKeyedArchiver` clear/insert `bplist00` payloads.
- **Per-phone credentials:** HAP keys (`ltpk:ltsk:atvId:clientId`) live in `appletv_creds_<deviceId>`, registered in `DevicePrefKeys` for device-delete cleanup and `.tvpower` backup exclusion.

### Samsung Tizen / Roku / Fire TV
- **Samsung Tizen:** Local WebSocket (`8001`/`8002`) is key-code only (no LAN API for exact volume, picture mode, sound mode, or audio output). Frame TV full power-off uses a 3 s hold of `KEY_POWER`.
- **Roku:** ECP (`8060`) supports keypresses, app launch, live TV inputs, Instant Replay, Find Remote, and Search; no LAN API for exact volume, picture/sound presets, or audio output.
- **Fire TV:** ADB (`5555`) supports key events, package launch, and text input; no TV-panel picture/sound/audio-output API.

---

## 6. Extra Buttons Matrix (`RemoteExtraButton`)

Default-visible buttons are **bold**; remaining entries are available in **Customize Extra Buttons** (long-press any extra button or **Settings › Controls & Gestures › Extra remote buttons**).

| Ecosystem | Available Extra Buttons (**Bold** = Enabled by Default) |
|---|---|
| **LG webOS** | **Screen Off**, **Picture**, **123**, **Colors**, **Sound** *(Output + Mode)*, Audio Out, **More (…)**, Captions |
| **Sony Bravia** | Screen Off, **123**, **Colors**, Audio Out, **Guide**, **Captions**, **Info**, Exit |
| **Vizio SmartCast** | **Picture**, **123**, **Sound** *(Output + Mode)*, Audio Out, **Captions**, **Info**, **Exit** |
| **Samsung Tizen** | **Ambient**, **123**, **Colors**, **Guide**, Captions, Exit |
| **Roku** | **Rewind**, **Play/Pause**, **Forward**, **Replay**, **Find**, Search, 123 |
| **Android TV** | **Rewind**, **Play/Pause**, **Forward**, **Guide**, 123 |
| **NVIDIA Shield** | **Rewind**, **Play/Pause**, **Forward** |
| **Amazon Fire TV** | **Rewind**, **Play/Pause**, **Forward**, **Settings** |
| **Apple TV (Beta)** | **Rewind**, **Play/Pause**, **Forward**, **Search** *(Siri)*, Guide, Ambient *(Screensaver)* |
| **Kodi** | **Rewind**, **Play/Pause**, **Stop**, **Forward**, Info, **OSD**, **Tracks** *(Subtitles + Audio + Sync)* |
| **Plex** | **Rewind**, **Play/Pause**, **Stop**, **Forward**, **OSD**, **Tracks** *(Subtitles + Audio)* |
| **Jellyfin** | **Rewind**, **Play/Pause**, **Stop**, **Forward**, **OSD**, **Tracks** *(Subtitles + Audio)*, Settings |
| **Wi-Fi PC / BT PC / Smart Lights** | Dedicated PC / Smart Home UI (no TV extra bar) |

---

## 7. Maintenance Checklist (Adding a Capability or Ecosystem)

When adding a new capability or bringing an ecosystem up to parity, verify every touchpoint below:

1. **Protocol layer (`devices/<brand>/`):** Keep JSON/XML builders and parsers pure Kotlin in `<Brand>Proto.kt` with JVM unit tests in `app/src/test/java/com/nic/lgpower/devices/<brand>/`.
2. **Capabilities (`core/DeviceCapabilities.kt`):** Only set a `supports*` flag to `true` when the driver actually implements it; update `DeviceCapabilitiesTest.kt`.
3. **Extra buttons (`core/RemoteExtras.kt` & `ui/main/MainExtrasBar.kt`):** Register in `availableFor()` (and `defaultVisibleFor()` only if the default row stays ≤ 6 buttons); update `RemoteExtrasTest.kt`.
4. **Volume sliders & polling:** If `supportsExactVolumeSlider = true`, implement `RemoteDriver.setVolume()`, add live polling in `MainDeviceWatchers.kt` guarded by `!volumeDragging && !volumeWriteQueue.isSettling()`, and add the type to `MainActivity.supportsLiveVolumeRefresh()`.
5. **Picker sheets (`ui/main/MainDialogs.kt`):** Guard every async callback with `!isFinishing && !isDestroyed && lifecycle.currentState.isAtLeast(RESUMED) && switchGeneration == gen`.
6. **Widgets (`ui/widgets/WidgetActionReceiver.kt`):** If a capability unlocks a `WidgetCommand` (e.g. `supportsScreenOff` → `WidgetCommand.SCREEN_OFF`), wire its execution in `WidgetActionReceiver.kt` and update `WidgetCommandRoutingTest.kt`.
7. **Multi-phone & backups (`core/DevicePrefKeys.kt`):** Any per-install client/pairing ID stored in `SharedPreferences` must be added to `EXCLUDED_BACKUP_KEYS` / `EXCLUDED_BACKUP_PREFIXES` and tested in `DevicePrefKeysTest.kt` / `SettingsBackupTest.kt`.
8. **Localization:** Add matching strings to both `res/values/strings.xml` and `res/values-fr/strings.xml`, then run `:app:testDebugUnitTest :app:lintDebug`.
9. **Docs:** Update this file (`docs/DEVICE_CAPABILITIES.md`) and `docs/USER_GUIDE.md` if user-facing behavior changed.
