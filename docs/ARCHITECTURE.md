# TVPower Architecture Guide

This document maps the codebase structure, package boundaries, runtime invariants, and extension recipes for adding new TV brands, PC features, or smart-home drivers.

## Repository Layout

```
TVPower/
├── app/                         Android app (Kotlin, minSdk 26, targetSdk 36)
│   └── src/
│       ├── main/java/com/nic/lgpower/
│       ├── test/java/com/nic/lgpower/      Mirror of main packages (pure JVM unit tests)
│       ├── debug/java/com/nic/lgpower/     Debug-only TestLog & TestReceiver
│       └── release/java/com/nic/lgpower/   No-op TestLog stub for release builds
└── pc-server/                   Rust companion server for Windows & Linux Wi-Fi PC remote
    └── src/
        ├── main.rs              CLI, service & tray entrypoint
        ├── server.rs            TCP/UDP listener, session loop, mDNS advertisement
        ├── protocol.rs          Binary wire framing (mirrors WifiPcProto.kt)
        ├── auth.rs              PIN pairing & HMAC challenge-response auth
        ├── hid_map.rs           USB HID keycode/consumer mapping
        ├── apps.rs              Installed app / shortcut enumeration & icon extraction
        ├── updater.rs           GitHub release self-updater
        ├── win.rs               Windows SendInput / service / tray backend
        └── linux.rs             Linux uinput / X11 / Wayland backend
```

## Android Package Map (`com.nic.lgpower`)

Every production file lives in one of 4 top-level feature domains (zero loose files at package root):

### 1. `core` — App-Wide Infrastructure & Registry
Shared, device-agnostic building blocks:
- `TvStore.kt` — multi-device persistence, ordering, active-device switching, pill visibility, per-device accent/theme
- `DeviceCapabilities.kt` — declarative capability registry per device type (touchpad, swipe pad, volume slider vs stepping, brightness/channel pills, numpad, app shortcuts, auto-HDMI target, WoL)
- `AppExecutors.kt`, `AppHttp.kt`, `LanNetwork.kt`, `LowLatencyWifi.kt`, `NoDelaySocketFactory.kt`, `WakeOnLan.kt`, `HomeNetworkDetector.kt`, `HeadlessIdleReaper.kt` — shared I/O executor, shared OkHttp pool, Wi-Fi binding, WoL, away-from-home detection, and idle socket reaper
- `SettingsBackup.kt` — encrypted/passphrase-optional `.tvpower` backup & restore codec
- `AppUpdater.kt`, `ReleaseNotes.kt`, `ContactMail.kt` — update checker, changelog, GitHub feedback
- `KeyFailGate.kt`, `HoldTracker.kt`, `PointerQueue.kt`, `ResumeCheck.kt`, `RightPill.kt`, `WakeAction.kt`, `TypingSupport.kt`, `PlayStoreMetadata.kt`

### 2. `devices/<ecosystem>` — Isolated Device Drivers
Each supported ecosystem lives in its own self-contained package (`*Proto.kt`, `*Discovery.kt`, `*Client.kt`):
- `devices/webos/` — LG webOS SSAP WebSocket transport & session engine (`WebOsClient.kt`), TV command APIs (`WebOsCommands.kt`), one-shot quick actions & pairing (`WebOsQuickActions.kt`), icon/shortcut cache (`WebOsIconCache.kt`), SSDP discovery, IP self-healing
- `devices/samsung/` — Samsung Tizen WSS remote client, protocol, SSDP/mDNS discovery
- `devices/roku/` — Roku ECP HTTP (port 8060) client, XML parser, SSDP/sweep discovery
- `devices/androidtv/` — NVIDIA Shield & Android TV / Google TV Remote Protocol v2, TLS cert, ADB/mouse service, Swipe Pad gesture
- `devices/pc/` — Wi-Fi PC TCP/UDP client, Bluetooth HID client, HID protocol, shortcut store & organizer, touchpad gesture
- `devices/smarthome/` — Extensible `SmartDeviceDriver` / `SmartDriverRegistry` architecture, `YeelightDriver` LAN TCP driver, group/scene store, and Lights UI

### 3. `quickaccess` — Headless Background Controls
- `QuickPadActivity.kt` + `QuickPadPanels.kt` — Translucent floating bottom-sheet overlay bringing continuous Trackpad, Swipe Pad, D-Pad, PC Keyboard/Shortcuts, Apps, and TV Input Source controls directly from home-screen widgets and the Lock Screen Remote
- `QuickAccessPrefs.kt` — user preferences for Lock Screen Remote, away-from-home auto-hide, and per-device default pad sync
- `QuickActionExecutor.kt` — unified headless command dispatcher across all TV/PC/Lights ecosystems without disturbing active-device prefs
- `NotificationMiniRemote.kt` — optional silent Lock Screen Remote (strictly lock-screen-only via dynamic screen-off/unlock receiver) + internal `MiniRemoteActionReceiver`

### 4. `ui/<feature>` — Presentation Layer
- `ui/main/` — `MainActivity.kt` + focused extensions: `MainDeviceModes.kt`, `MainPillsAndTheme.kt`, `MainShortcuts.kt`, `MainNumpad.kt`, `MainQuickSwitch.kt`, `MainDialogs.kt`, `MainPcControls.kt`
- `ui/widgets/` — Unified, reconfigurable home-screen widget architecture: `WidgetModels.kt` (`WidgetConfigStore`, `WidgetLayoutFit`, sealed `WidgetAction`), `WidgetProviders.kt` (`QuickActionWidgetProvider`, `MiniRemoteWidgetProvider`, `DpadRemoteWidgetProvider`, responsive `WidgetRenderer`), `WidgetActionReceiver.kt` (silent headless `goAsync()` executor), and `WidgetConfigActivity.kt` + `WidgetConfigPreviews.kt` + `WidgetConfigPickers.kt`
- `ui/settings/` — `SettingsActivity.kt` + `SettingsAppearance.kt` + `SettingsQuickAccess.kt` + `SettingsHubController.kt`, `DeviceOrderAdapter.kt`, `TvDetailActivity.kt`, `SettingsBackupUi.kt`, `AppGridAdapter.kt`, `ReleaseNotesDialog.kt`
- `ui/setup/` — `SetupActivity.kt` (multi-ecosystem discovery & zero-friction onboarding)
- `ui/theme/` — `ThemeConfig.kt`, `ThemeManager.kt`, `ColorUtil.kt`, `ColorPickerDialog.kt`, `IconRenderer.kt`, `SystemBars.kt`
- `ui/views/` — reusable custom views & sheets: `UiKit.kt`, `PickerSheet.kt`, `WarningSheet.kt`, `LockRevealView.kt`, `PcKeyEditText.kt`, `WrapLayout.kt`, `TouchpadGesture.kt`

---

## Core Engineering Invariants
1. **Shared pools, no ad-hoc threads:** Use `AppExecutors.io` for short background tasks and `AppHttp.base` (`.newBuilder()`) for HTTP/WebSocket connections so connection pools and threads are reused.
2. **Zero background battery drain:** `HeadlessIdleReaper` automatically tears down all persistent LAN sockets (`WebOsClient`, `SamsungTvClient`, `ShieldClient`, `ShieldMouseClient`, `WifiPcClient`, `YeelightDriver`, and idle `AppHttp` pools) 8 seconds after the app backgrounds or after the last headless widget or Lock Screen Remote tap.
3. **LAN-only security:** Validate user-supplied or discovered device hosts with `WebOsClient.isPrivateLanHost(ip)` before making cleartext LAN requests. Internal `BroadcastReceiver`s must be `android:exported="false"`, and all `PendingIntent`s must include `FLAG_IMMUTABLE`.
4. **Zero UI-thread stalls on device switch:** Switching devices in `MainActivity` updates views first and defers network/socket teardown/connect to a `post {}` frame callback; JSON stores (`PcShortcutStore`, `SmartHomeStore`) cache parsed models in RAM keyed by raw JSON string.
5. **Pure-Kotlin protocol & store tests:** Keep protocol parsers, frame builders, and preference codecs free of Android `Context` dependencies so every subsystem stays covered by fast JVM tests in `app/src/test/`.

---

## Extending TVPower

### Adding a New TV or Streaming Brand (e.g., Sony Bravia, Fire TV, Apple TV)
1. **Create `devices/<brand>/`:** Add `<Brand>Proto.kt` (pure Kotlin, unit-tested), `<Brand>Discovery.kt`, and `<Brand>Client.kt`.
2. **Register the type:** Add `TYPE_<BRAND>` + `is<Brand>()` helpers in `core/TvStore.kt` and a `DeviceCapabilities` entry in `core/DeviceCapabilities.kt`.
3. **Wire discovery & setup:** Add the discovery callback and manual-IP option in `ui/setup/SetupActivity.kt`.
4. **Wire remote controls & headless actions:** Add the client instance and mode dispatch in `MainActivity.kt`, `ui/main/MainShortcuts.kt`, `ui/main/MainNumpad.kt`, `quickaccess/QuickActionExecutor.kt`, and `ui/widgets/WidgetActionReceiver.kt`.
5. **Add unit tests:** Mirror the package under `app/src/test/java/com/nic/lgpower/devices/<brand>/`.

### Adding a New Smart Home Driver (e.g., Philips Hue, LIFX, Wiz)
1. Implement `SmartDeviceDriver` and `<Brand>Proto.kt` inside `devices/smarthome/`.
2. Register the driver in `SmartDriverRegistry` (`devices/smarthome/SmartHomeModels.kt`).
3. Discovery, grouping, scenes, and Lights UI cards pick it up automatically.
