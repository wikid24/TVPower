# TVPower Architecture Guide

This document maps the codebase structure, package boundaries, runtime invariants, and extension recipes for adding new TV brands, PC features, or smart-home drivers.

## Repository Layout

```
TVPower/
├── .github/workflows/           GitHub Actions CI (`ci.yml`, `linux-test.yml`, `macos-test.yml`) & Release (`release.yml`)
├── app/                         Android app (Kotlin, minSdk 26, targetSdk 36)
│   └── src/
│       ├── main/java/com/nic/lgpower/
│       ├── main/res/            Portrait, `layout-land/`, `values-land/`, `values-sw410dp-land/`, `values-sw600dp/`, and split `layout_settings_*.xml`
│       ├── test/java/com/nic/lgpower/      1:1 mirror of main packages (JVM unit tests + Robolectric UI smoke tests)
│       ├── debug/java/com/nic/lgpower/     Debug-only TestLog & TestReceiver
│       └── release/java/com/nic/lgpower/   No-op TestLog stub for release builds
└── pc-server/                   Rust companion server for Windows, macOS & Linux Wi-Fi PC remote
    └── src/
        ├── main.rs              Thin CLI entrypoint delegating to `platform::run_cli`
        ├── server.rs            TCP/UDP listener, multi-client session loop, encrypted transfer session, mDNS advertisement
        ├── protocol.rs          Timeout-safe incremental FrameReader & binary framing (mirrors WifiPcProto.kt)
        ├── crypto.rs            Zero-dependency RFC 8439 ChaCha20-Poly1305 AEAD, SHA-256, HMAC-SHA256 & V2 UDP MAC (mirrors WifiPcCrypto.kt)
        ├── auth.rs              PIN pairing, HMAC challenge-response auth & V2 downgrade pinning
        ├── hid_map.rs           Target-gated USB HID keycode/consumer mapping
        ├── apps.rs              Cached Steam/app discovery, icon cache & streaming PNG encoder
        ├── sharing.rs           Clipboard/URL/file sharing state, atomic `.part` staging, filename sanitization & disk-space checks
        ├── process.rs           Shared bounded subprocess runner (stdout/stderr caps, timeout kill+reap, stdin grace, `CREATE_NO_WINDOW`)
        ├── json.rs              Shared zero-dependency JSON string escaping
        ├── i18n.rs              Zero-dependency English & French localization (Windows UI lang / macOS AppleLanguages / POSIX locale)
        ├── updater.rs           GitHub release self-updater (redirect-validated + atomic staging)
        └── platform/
            ├── mod.rs           OS abstraction facade (`windows` / `linux` / `macos`)
            ├── windows/         Windows backend (`mod.rs`, `ffi.rs`, `input.rs`, `audio_media.rs`, `gamepad.rs`, `service.rs`, `tray.rs`, `dialogs.rs`, `sharing_win.rs`)
            ├── linux/           Linux backend (`mod.rs`, `input.rs`, `audio_media.rs`, `gamepad.rs`, `tray.rs`, `service.rs`)
            └── macos/           macOS backend (`mod.rs`, `input.rs`, `audio_media.rs`, `tray.rs`, `service.rs`)
```

## Android Package Map (`com.nic.lgpower`)

`TvPowerApp.kt` is the single root `Application` class; every other production file lives cleanly inside one of 4 top-level feature domains:

### 1. `core/` — App-Wide Infrastructure
- **`core/`** — app-wide primitives & persistence: `TvStore.kt`, `RemotePrefs.kt` (`RemotePrefs`, `RightPill`), `PrefSchema.kt` (single declarative preference type, backup & cleanup registry), `DevicePrefKeys.kt`, `LevelWriteQueue.kt`, `DeviceCapabilities.kt`, `RemoteExtras.kt`, `DemoMode.kt`, `DevDiagnostics.kt`, `DeviceModels.kt` (`DeviceApp`, `DeviceInputSource`, `CommandResult`, `DeviceShortcutCodec`), `AppLocaleManager.kt`, `AppPrefs.kt`, `AppExecutors.kt`, `HeadlessIdleReaper.kt`, `SettingsBackup.kt`
- **`core/cache/`** — device-agnostic icon fetching & in-memory/disk bitmap caching: `AppIconCache.kt`, `IconFileCache.kt`
- **`core/crypto/`** — shared RFC 8439 AEAD implementation (Conscrypt native + pure-Kotlin fallback): `ChaCha20Poly1305.kt`
- **`core/update/`** — GitHub release checker, APK download/signature verification, and in-app changelog: `AppUpdater.kt`, `ReleaseNotes.kt`
- **`core/network/`** — all LAN, VPN (Tailscale / WireGuard), HTTP, Wi-Fi, WoL & home-network detection: `AppHttp.kt`, `NoDelaySocketFactory.kt`, `LanNetwork.kt`, `LanHostValidator.kt`, `NetworkIdentifiers.kt` (`macList`, `sameUdn`, `scrubAddresses`), `LowLatencyWifi.kt`, `WakeOnLan.kt`, `HomeNetworkDetector.kt`

### 2. `devices/` — Pure Device Protocols, Discovery, Clients & Drivers (Zero UI / QuickAccess / `R.*`)
Consistent `<Brand>Driver`, `<Brand>Client(context, pinnedTarget)`, `<Brand>Proto`, `<Brand>Discovery` layout across every ecosystem — with zero UI, `quickaccess/`, `R.*`, or cross-brand coupling (clients return `CommandResult`, `ActionOutcome`, `ProbeStatus`/`ProbeReason`, and `DeviceApp`/`DeviceInputSource` directly without importing UI or widget packages):
- `RemoteDriver.kt` — polymorphic driver interface (`RemoteAction`, `ActionOutcome`, `VolumeSnapshot`, `SettingOption`, `LiveDeviceSnapshot`, `ProbeReason`, `executeAction`, `sendRemoteKey`, `setVolume`, `getVolumeState`, `pollLiveState`, `togglePower`, `setScreenOff`, `toggleScreenOff`, `listAudioOutputs`, `setAudioOutput`, `listInputs`, `switchInput`, `switchLinkedHdmi`, `listApps`, `sendText`, `sendDigit`, `sendNumpadKey`, `launchApp`, `loadShortcuts`, `probeStatus`, `hasLiveSession`, `disconnectIdle`, `probePorts`) & `RemoteDriverRegistry`
- `devices/common/` — shared cross-device coordinators & driver building blocks (`UnifiedLanScanner.kt`, `TvHdmiLink.kt`, `VolumeTargetLink.kt`, `DeviceShortcutStore.kt`, `DiscoveryCoordinator.kt`, `LanDiscovery.kt`, `PowerToggleHelper.kt`)
- `devices/media/` — unified `MediaLibraryModels.kt` (`MediaLibrarySection`, `MediaLibraryItem`, `MediaLibraryResult`, `MediaNowPlaying`, `MediaTrack`, `MediaTracksResult`, offline demo data) and `MediaPlayerController.kt` (`MediaPlayerController`, `MediaRepeatMode`, `MediaPlayerRegistry`) backing in-app Kodi, Plex, and Jellyfin library browsing, live Now Playing + scrubbing, Expanded Now Playing, and Subtitles & Audio track selection without per-brand UI branching
- `devices/webos/` — `WebOsDriver.kt`, `WebOsClient.kt`, `WebOsCommands.kt`, `WebOsSession.kt`, `WebOsDiscovery.kt`, `WebOsIpHeal.kt`, `WebOsIconCache.kt`, `LgPictureModes.kt`, `LgSoundOutputs.kt`, `LgIrCodes.kt`, `TypingSupport.kt`, `WakeAction.kt`
- `devices/samsung/` — `SamsungDriver.kt`, `SamsungClient.kt`, `SamsungProto.kt`, `SamsungDiscovery.kt`
- `devices/roku/` — `RokuDriver.kt`, `RokuClient.kt`, `RokuProto.kt`, `RokuDiscovery.kt`
- `devices/androidtv/` — `AndroidTvDriver.kt`, `ShieldClient.kt`, `ShieldProto.kt`, `ShieldKeyboardLogic.kt`, `ShieldCert.kt`, `ShieldDiscovery.kt`, `ShieldMouseClient.kt`, `ShieldMouseProto.kt`, `ShieldAdbClient.kt`
- `devices/firetv/` — `FireTvDriver.kt`, `FireTvClient.kt`, `FireTvProto.kt`, `FireTvDiscovery.kt`
- `devices/appletv/` — `AppleTvDriver.kt`, `CompanionClient.kt` (`CompanionClient`, `AppleTvPairingSession`, `AppleTvSessionManager`, `AppleTvCredentialsStore`), `AppleTvDiscovery.kt`, `HapPairing.kt`, `AppleTvCrypto.kt`, `Opack.kt`, `Tlv8.kt`, `BinaryPlist.kt`
- `devices/vizio/` — `VizioDriver.kt`, `VizioClient.kt`, `VizioProto.kt`, `VizioDiscovery.kt`
- `devices/sony/` — `SonyDriver.kt`, `SonyClient.kt`, `SonyProto.kt`, `SonyDiscovery.kt`
- `devices/kodi/` — `KodiDriver.kt`, `KodiClient.kt`, `KodiProto.kt`, `KodiDiscovery.kt`
- `devices/plex/` — `PlexDriver.kt`, `PlexClient.kt`, `PlexProto.kt`, `PlexDiscovery.kt`
- `devices/jellyfin/` — `JellyfinDriver.kt`, `JellyfinClient.kt`, `JellyfinProto.kt`, `JellyfinDiscovery.kt`
- `devices/pc/` — `WifiPcDriver.kt`, `BluetoothPcDriver.kt`, `PcDriverHelpers.kt`, `WifiPcClient.kt`, `WifiPcProto.kt`, `WifiPcCrypto.kt`, `WifiPcDiscovery.kt`, `PcFileTransferManager.kt`, `PcFileTransferService.kt`, `BluetoothHidClient.kt`, `HidProtocol.kt`, `PcInputSink.kt`, `PcKeyboardLogic.kt`, `PcModePrefs.kt`, `PcShortcutStore.kt`, `GamepadModels.kt`
- `devices/smarthome/` — `SmartHomeModels.kt`, `SmartHomeStore.kt`, `SmartHomeController.kt`, `YeelightDriver.kt`, `YeelightProto.kt`, `HomeAssistantDriver.kt`, `HomeAssistantProto.kt`

### 3. `quickaccess/` — Headless Background Controls & Services
Shared background execution & services backing home-screen widgets and the Lock Screen Remote:
- `QuickAccessPrefs.kt` — Lock Screen Remote config, away-from-home auto-hide, persistent Bluetooth widget bridge toggle, and per-device default navigation pad sync
- `QuickActionExecutor.kt` — unified headless command, app-launch, PC shortcut, and Smart Lights dispatcher across all ecosystems without mutating active-device prefs
- `NotificationMiniRemote.kt` — optional silent Lock Screen Remote (strictly lock-screen-only via dynamic screen-off/unlock receiver) + internal `MiniRemoteActionReceiver`
- `BluetoothWidgetService.kt` — `connectedDevice` foreground bridge keeping Bluetooth PC widget taps instant (~10 ms) with optional Keep Connected mode and auto-stop on disconnect

### 4. `ui/` — Presentation Layer
All Activities, Views, Dialogs, Bottom Sheets, Gestures, Themes, and Home-Screen Widgets:
- `ui/main/` — `MainActivity.kt`, `MainState.kt`, `MainDeviceModes.kt`, `MainDeviceWatchers.kt`, `MainAirMouse.kt`, `MainExtrasBar.kt`, `MainPillsAndTheme.kt`, `MainPillsInput.kt`, `MainShortcuts.kt`, `MainNumpad.kt`, `MainQuickSwitch.kt`, `MainDialogs.kt`, `MainDevTools.kt`, `MainVoice.kt`
  - `ui/main/media/` — Kodi, Plex & Jellyfin sheets and Now Playing UI: `MainMediaLibrary.kt`, `MainMediaNowPlaying.kt`, `MainMediaExpandedPlayer.kt`, `MainMediaTracks.kt`
  - `ui/main/pc/` — PC Remote portrait/landscape controls, media/audio strip, PC Share & shortcut sheets: `MainPcControls.kt`, `MainPcLandscape.kt`, `MainPcMedia.kt`, `MainPcSharing.kt`, `MainPcSheets.kt`
- `ui/gestures/` — touch-surface & gyroscope handlers: `AirMouseEngine.kt`, `AirMouseController.kt`, `PointerSink.kt` (`PointerSink`, `PointerSinks`, `AirMouseSessionHost`), `LgTouchpadGesture.kt`, `ShieldTouchpadGesture.kt`, `SwipePadGesture.kt`, `PcTouchpadGesture.kt`
- `ui/quickpad/` — floating bottom-sheet overlay launched from widgets & Lock Screen Remote: `QuickPadActivity.kt`, `QuickPadPanels.kt`
- `ui/widgets/` — unified home-screen widgets: `WidgetModels.kt`, `WidgetProviders.kt`, `WidgetRenderer.kt`, `WidgetActionReceiver.kt`, `WidgetConnectionStatus.kt`, `WidgetConfigActivity.kt`, `WidgetConfigPreviews.kt`, `WidgetConfigPickers.kt`
- `ui/pc/` — PC dialogs, visual shortcut editor & Hybrid Gamepad: `PcAppPickerDialog.kt`, `PcShortcutDialog.kt`, `PcShortcutsVisualEditor.kt`, `WifiPcPairDialog.kt`, `GamepadActivity.kt`, `GamepadView.kt`
- `ui/smarthome/` — Smart Lights & Home Assistant UI & sheets: `SmartHomeUi.kt`, `SmartHomePanel.kt`, `SmartHomeControlSheet.kt`, `SmartHomePresetDialogs.kt`, `SmartHomeScanDialog.kt`, `HomeAssistantConnectDialog.kt`
- `ui/settings/` — `SettingsActivity.kt`, `SettingsHub.kt`, `SettingsAppearance.kt`, `SettingsDeviceControls.kt`, `DeviceControlsBinder.kt`, `SettingsQuickAccess.kt`, `SettingsBackupUi.kt`, `AppUpdaterUi.kt`, `UpdateInstallReceiver.kt`, `DeviceDetailActivity.kt`, `DeviceOrderAdapter.kt`, `AppGridAdapter.kt`, `ReleaseNotesDialog.kt`, `FeedbackLinks.kt`
- `ui/setup/` — `SetupActivity.kt`, `SetupDiscovery.kt`, `SetupPairingFlows.kt`, `SetupMediaPairingFlows.kt`, `SetupBluetoothPc.kt`, `SetupQuickConfig.kt`
- `ui/theme/` — `ThemeConfig.kt`, `ThemeManager.kt`, `ColorUtil.kt`, `ColorPickerDialog.kt`, `IconRenderer.kt`, `SystemBars.kt`, plus `ui/DeviceUiLabels.kt` for localized labels of UI-agnostic `devices/` enums
- `ui/views/` — reusable custom Views & sheets: `UiKit.kt`, `DraggableBottomSheet.kt`, `ExtraButtonsSheet.kt`, `PickerSheet.kt`, `WarningSheet.kt`, `ShieldPairDialog.kt`, `AirMouseScrollWheelView.kt`, `DpadHighlightView.kt`, `LockRevealView.kt`, `PcKeyEditText.kt`, `WrapLayout.kt`

---

## Core Engineering Invariants
1. **Shared pools & per-device FIFO queues:** Use `AppExecutors.io` for short background tasks, `AppExecutors.forDevice(deviceId)` for ordered widget/overlay commands, and `AppHttp.base` (`.newBuilder()`) for HTTP/WebSocket connections so connection pools and threads are reused.
2. **Low background battery usage:** `TvPowerApp` tracks Activity foreground state across the app so `HeadlessIdleReaper` keeps sockets warm while any screen is visible and tears down idle LAN sockets 25 seconds after backgrounding or the last headless tap. Bluetooth PC widgets use `BluetoothWidgetService` (`connectedDevice` FGS) with optional Keep Connected mode in low-power Classic Sniff mode that auto-stops when disconnected or away from home.
3. **LAN-only security & privacy:** Validate user-supplied or discovered device hosts with `LanHostValidator.isPrivateLanHost(ip)` before making LAN requests. Wi-Fi PC sessions use zero-dependency ChaCha20-Poly1305 AEAD TCP encryption, HMAC-SHA256 challenge-response auth with V2 downgrade pinning, and HMAC-authenticated UDP motion/gamepad datagrams. `AppIconCache` fetches icons strictly from verified private LAN hosts (zero Google Play or third-party CDN calls). Internal `BroadcastReceiver`s and `Service`s must be `android:exported="false"`, and all `PendingIntent`s must include `FLAG_IMMUTABLE`.
4. **Zero UI-thread stalls on device switch:** Switching devices in `MainActivity` updates views first and defers network/socket teardown/connect to a `post {}` frame callback; JSON stores (`PcShortcutStore`, `SmartHomeStore`) cache parsed models in RAM keyed by raw JSON string.
5. **Pure-Kotlin protocol & store tests:** Keep protocol parsers, frame builders, and preference codecs free of Android `Context` dependencies so every subsystem stays covered by fast JVM tests in `app/src/test/` mirroring the `main/` package layout.

---

## Extending TVPower

> For the full cross-device API, transport, capability, firmware quirk, and extra-button comparison matrix across all 15 ecosystems, see **[Device Capability & API Matrix](DEVICE_CAPABILITIES.md)**.

### Adding a New TV or Streaming Brand (e.g., Hisense, TCL, Denon AVR)
1. **Create `devices/<brand>/`:** Add `<Brand>Proto.kt` (pure Kotlin, unit-tested), `<Brand>Discovery.kt`, `<Brand>Client(context, pinnedTarget = null)` (returning `CommandResult` and `DeviceApp`/`DeviceInputSource`), and `<Brand>Driver : RemoteDriver`.
2. **Register the type:** Add `TYPE_<BRAND>` + `is<Brand>()` helpers in `core/TvStore.kt`, a `DeviceCapabilities` entry in `core/DeviceCapabilities.kt`, and register `<Brand>Driver` in `RemoteDriverRegistry` (`devices/RemoteDriver.kt`).
   - Once registered, **Widgets (`WidgetConnectionStatus`, `QuickActionExecutor`), Lock Screen Remote, QuickPad app launcher, and the Numpad (`MainNumpad`)** work automatically with zero edits!
3. **Wire discovery & in-app remote controls:** Add the discovery callback and manual-IP option in `ui/setup/SetupActivity.kt`, and wire any brand-specific live UI controls in `ui/main/MainActivity.kt` / `MainDeviceModes.kt`.
4. **Add unit tests:** Mirror the package under `app/src/test/java/com/nic/lgpower/devices/<brand>/` and assert driver registration in `RemoteDriverRegistryTest.kt`.

### Adding a New Smart Home Driver (e.g., Philips Hue, LIFX, Wiz)
1. Implement `SmartDeviceDriver` and `<Brand>Proto.kt` inside `devices/smarthome/`.
2. Register the driver in `SmartDriverRegistry` (`devices/smarthome/SmartHomeModels.kt`).
3. Discovery, grouping, scenes, and `ui/smarthome/` Lights UI cards pick it up automatically.
