# TV Power PC Server Changelog

## v2.7.3 (2026-12-29)
- **Shared Bounded Subprocess Runner (`process.rs`):** consolidated timeout-guarded, memory-capped stdout/stderr subprocess execution across clipboard sharing (`pbpaste`/`pbcopy`, `wl-clipboard`, `xclip`/`xsel`), disk-space checks (`df`), Linux PipeWire/PulseAudio & `playerctl` helpers, LAN MAC lookups (`ipconfig`/`ifconfig`), and the Linux/macOS self-updater (`curl`/`wget`) — adding automatic `CREATE_NO_WINDOW` suppression on Windows, immediate kill on stdout overflow, and non-blocking excess `stderr` draining to prevent SIGPIPE kills during verbose downloads.
- **Security, Packaging & Stability Hardening:** tightened auth/sharing/updater edge-case handling, hardened Windows Service & tray lifecycle synchronization, improved Linux Arch/RPM/DEB packaging & `e2e-smoke.py` verification, and decoupled macOS release uploads in CI (`macos-15` + Rust build caching) so macOS runner queues never delay releases.

## v2.7.2 (2026-12-28)
- **Windows Service Security Hardening:** made Session-0 file-transfer user impersonation fail closed (never writing/renaming as `LocalSystem` when no desktop user is signed in), added ancestor symlink/NTFS junction validation on share folders, eliminated the `agent.key`/`ipc.key` ACL creation race window, proactively locked down `tokens_v2.txt`, guarded `sharing.conf` Service install/uninstall copies, loaded `setupapi.dll`/`combase.dll` strictly from System32, and preserved V2 downgrade pins across Service <-> User mode handoffs.
- **Linux & macOS Hardening & Reliability:** blocked `open_url`, clipboard access, and `/tmp/TVPower` fallback when running as `root` under systemd, hardened `--install-service` with atomic binary replacement (`NoNewPrivileges=yes`, `PrivateTmp=yes`), added `systemctl try-restart` and clipboard recommends to Linux packages, fixed Linux GTK tray `SIGINT`/`SIGTERM` shutdown and `gtk_main_quit` C ABI safety, and fixed macOS `CGImageRef` icon leaks and signal-pipe FD teardown.
- **Tray Deadlock, Self-Updater & Code Hygiene Fixes:** dropped `TRAY_STATE` before `ServerHandle::stop()` and `MessageBoxW` to eliminate Windows tray deadlocks, fixed a JSON parser out-of-bounds panic on truncated trailing backslashes, forced `LC_ALL=C` for `wget` redirect verification on non-English Linux locales, switched update staging to randomized `create_new` `.part` files, unified `i18n::fmt2` on single-pass substitution, aligned macOS `KeyRepeat` cap to 1024, added `Drop` desktop-handle cleanup on `WinDirectInjector`, consolidated shared `json::escape_json`, and cleared all Clippy warnings.

## v2.7.1 (2026-12-28)
- **Cleaner Connection Logs:** rate-limited UDP discovery probe log lines to once every 30 s per remote LAN IP and suppressed local/virtual-adapter self-echoes (e.g., emulators, WSL, Docker, VirtualBox) so logs stay focused on real connections, clipboard actions, and file transfers.

## v2.7.0 (2026-12-28)
- **Encrypted Clipboard, Link & Multi-File Sharing (`CAP_SHARING`):** added end-to-end encrypted clipboard read/write (plain-text UTF-8 only, capped at 60 KB), remote URL opening (`http://` / `https://` validated), and high-throughput streaming multi-file upload with atomic `.part` staging, filename sanitization, automatic collision numbering, and disk-space checks across Windows, macOS, and Linux.
- **Configurable Share Folder & Sharing Toggle:** files save to the OS default `Downloads/TVPower` folder (customizable via **Choose Share Folder…** and accessible via **Open Share Folder** in the tray menu), with a **Disable Sharing** toggle that immediately rejects clipboard/file requests and aborts any active transfer.
- **Active Transfer Monitoring & Dead-Peer Recovery:** tray/menu bar shows live incoming transfer progress with 1-click **Cancel File Transfer**, detects phone disconnects/reboots quickly via a 3 s active probe + 10 s stall timeout, cleans up partial `.part` files automatically, shows an interrupted-transfer desktop notification, and logs concise privacy-safe clipboard/transfer events without revealing content.
- **Refreshed Tray / Menu Bar Layout & Frictionless Windows Upgrades:** reorganized Windows, macOS, and Linux tray menus into clean divider-separated sections, renamed `Wi-Fi IP` to `PC IP`, restored the Xbox 360 Driver status line in the header, and added seamless 1-click Windows Service + tray upgrade handoff when launching a newer server executable.

## v2.6.0 (2026-12-28)
- **macOS 11+ Universal (Apple Silicon & Intel, Beta) support:** added a zero-dependency native macOS backend (`src/platform/macos/`) packaged as an ad-hoc signed universal `TVPower Server.app` inside `TVPower-Server-<ver>-macos-universal.dmg` plus a standalone CLI tarball `tvpower-server-macos-universal-<ver>.tar.gz`.
- **Native macOS input, media & power control:** CoreGraphics relative mouse with multi-monitor clamping & rapid UDP delta coalescing, vertical/horizontal scroll, full HID-to-`kVK_*` keymap with incremental `FlagsChanged` modifiers, per-character Unicode injection (safe across Chrome, Electron, Firefox & JetBrains), IOKit media keys & Caps Lock toggle/LED sync, and Lock / Sleep / Display Off / Restart / Shutdown actions.
- **Native CoreAudio volume & output switcher:** enumerates output-capable audio devices with persistent `DeviceUID` identifiers, reads/writes volume via `VirtualMainVolume` (`'vmvc'`) and scalar fallbacks (AirPods, Bluetooth, USB DACs & Built-in Speakers), and switches the default system output cleanly.
- **macOS App Launcher, Menu Bar & Start at Login:** discovers `/Applications`, `~/Applications`, `/System/Applications` (depth-aware `Info.plist` parsing) and Steam macOS games with thread-safe in-memory `NSWorkspace` PNG icon rendering (`Assets.car` + `.icns` + `sips` fallback), adds an `NSStatusBar` menu bar app with live Accessibility permission status and `launchd` LaunchAgent login-item toggle, and adds `/sbin/ifconfig` Wake-on-LAN MAC discovery.
- **Automated macOS Universal CI & E2E verification:** added `.github/workflows/macos-test.yml` and `build-pc-macos` in `release.yml` to compile ARM64 + x86_64 universal binaries, verify `.dmg` / `codesign`, and run the encrypted V2 E2E smoke test on `macos-latest`.

## v2.5.2 (2026-12-26)
- **WirePlumber (`wpctl`) Audio Control fallback on Linux:** automatically falls back to `wpctl` when `pactl` (`pulseaudio-utils`) is not installed (such as stock Ubuntu 24.04+ Desktop), restoring full volume, mute, and audio output switching out of the box.
- **`wget` HTTPS-only updater fallback on Linux:** `--check-update` and `--update` automatically fall back to `wget --https-only` with strict GitHub redirect-host verification when `curl` is not preinstalled (such as stock Ubuntu Desktop).
- **Fixed Fedora 45+ (RPM 6.x) self-updates:** passed `--nosignature` to `rpm -Uvh` during `tvpower-server --update` so unsigned GitHub Release `.rpm` upgrades succeed on RPM 6.x systems.
- **Automated 4-distro Linux CI & E2E smoke test:** added `.github/workflows/linux-test.yml` and `pc-server/packaging/e2e-smoke.py` to test `.deb`, `.rpm`, `.pkg.tar.zst`, and `.AppImage` across Ubuntu, Debian, Fedora, and Arch on every PC Server change.

## v2.5.1 (2026-12-26)
- **Fixed Linux Audio Output Switching (`pactl`):** moved `--` before the `set-default-sink` and `move-sink-input` subcommands (`pactl -- set-default-sink <sink>`) so PipeWire/PulseAudio sink switching and stream migration succeed cleanly.
- **Fixed Linux `/dev/uinput` activation on distros with modular `uinput`:** shipped `tvpower-uinput.conf` into `modules-load.d` (`.deb`, Arch `.pkg.tar.zst`, `.rpm`, `PKGBUILD`, and `--install-service`), added `modprobe uinput`, and switched to `udevadm trigger --subsystem-match=misc --sysname-match=uinput` so Wayland/X11 mouse, keyboard, and virtual Xbox 360 gamepad access works immediately without rebooting.
- **Linux App Launcher PNG icons & CLI `--help`:** parsed `Icon=` entries from Linux `.desktop` files to serve real PNG icons (`OP_GET_APP_ICON`) across `hicolor`, `PiXflat`, `Adwaita`, `Papirus`, `breeze`, `Yaru`, and `/usr/share/pixmaps`, and added `--help` / `-h` usage output.

## v2.5.0 (2026-12-23)
- **End-to-end encrypted Wi-Fi PC transport (zero external crates):** added RFC 8439 ChaCha20-Poly1305 AEAD framing (`OP_ENC_FRAME`), RFC 2104 HMAC-SHA256 challenge-response authentication (`OP_AUTH_INIT` / `OP_AUTH_CHALLENGE` / `OP_AUTH_PROOF`) with V2 downgrade pinning (`tokens_v2.txt`), 8-byte HMAC-SHA256 authenticated UDP motion (`28 B`) & gamepad (`34 B`) datagrams, per-connection auth throttling, and volatile key/buffer zeroization (100% zero re-pairing and backward-compatible with older Android clients).
- **Windows Service Mode tray companion watchdog & autostart deduplication:** `TVPowerPcService` now monitors tray heartbeats and automatically restores the non-elevated desktop tray companion (`WTSQueryUserToken` + `CreateProcessAsUserW` on `WinSta0\Default`) if it goes missing while a user is logged in, and automatically cleans up any duplicate per-user `HKCU\...\Run\TVPowerServer` entry.
- **Windows Service security hardening:** explicitly locked `tvpower-server.exe` and `tokens_v2.txt` ACLs with symlink-safe binary replacement, authenticated localhost status IPC (`127.0.0.1:47893`) via a per-boot `ipc.key` restricted to `SYSTEM`/`Administrators`/`INTERACTIVE`, and moved the `--input-agent` IPC secret off process command lines into a `SYSTEM + Administrators`-only `agent.key`.
- **Reliability, COM hygiene & Linux compatibility:** replaced leaking thread-local COM/WinRT flags with an RAII `ThreadComState` `Drop` guard (`CoUninitialize`/`RoUninitialize`), added missing Num Lock (`0x53`) mappings for Windows & Linux, fixed `SetupDi` 4-byte alignment and multi-client gamepad refcounting, hardened Linux `pactl`/`notify-send` CLI arguments, added `"pv"`/`"nx"` Now Playing flags on Linux, fixed `.deb` upgrade `prerm`, and aligned `.PKGINFO`/RPM/`PKGBUILD` licenses to `AGPL-3.0-or-later`.

## v2.4.1 (2026-12-23)
- **Eliminated 6% idle CPU busy-spin on Windows:** explicitly cleared the Winsock-inherited non-blocking flag (`set_nonblocking(false)`) on accepted TCP sockets in `server.rs`, `input.rs`, and `service.rs` so `SO_RCVTIMEO` sleeps cleanly instead of spinning `tvp-client` and `tvp-agent-leds` threads at 100% core each (dropping all 3 Windows processes to `0.0%` idle CPU).
- **Eliminated WinRT Now Playing RPC churn & working-set thrashing:** cached the WinRT `GlobalSystemMediaTransportControlsSessionManager` COM pointer per thread (auto-released on disconnect), checked synchronous `GetPlaybackInfo()` before invoking async `TryGetMediaPropertiesAsync()` on fallback sessions, removed periodic `trim_working_set()` calls from active polling loops, and added a localhost UDP instant-wake ping from the Windows Service to the tray poller (cutting tray Private Memory from ~22.9 MB to ~2.2–3.9 MB and steady-state CPU to ~0.0% while keeping skip-button Now Playing updates instant).
- **Further memory & allocation optimizations:** added a zero-allocation `[u8; 130]` stack fast path in `write_frame` for 250 Hz mouse/key/LED/gamepad frames, bounded `tvp-client` thread stacks to 256 KB, shrank `FrameReader` buffers after large bursts, and cleared + shrank `AppCatalog`'s `by_id` and `icon_cache` maps on disconnect.

## v2.4.0 (2026-12-23)
- **PC Audio Output Switcher & live volume/mute sync:** added zero-dependency Windows Core Audio COM (`IMMDeviceEnumerator`, `IAudioEndpointVolume`, `IPolicyConfig`) and Linux `pactl` (PipeWire/PulseAudio) playback device enumeration, 1-tap default output switching, and master volume/mute control (with console-user impersonation in Windows Service Mode).
- **PC Now Playing strip support:** added Windows WinRT GSMTC (including Session-1 tray forwarding to Session-0 Service Mode) and Linux `playerctl` media metadata reporting, exact `IsPreviousEnabled`/`IsNextEnabled` capability flags so unavailable skip buttons disable cleanly, and fast 150–200 ms burst refresh after skip/play-pause taps.
- **Hybrid Gamepad support (Xbox 360 & KB+Mouse):** added 26-byte UDP `"TG"` gamepad state packets, lazy virtual Xbox 360 controller emulation via raw Win32 SetupAPI/`DeviceIoControl` ViGEmBus (Windows) and native `/dev/uinput` (Linux) with automatic unplug on disconnect, plus simultaneous key hold (`OP_KEY_STATE`) for zero-driver KB+Mouse presets.
- **French localization & reorganized Windows tray menu:** added zero-dependency English/French localization (`i18n.rs`) driven by Windows UI language / POSIX `LC_ALL`/`LANG`, reorganized the Windows tray menu into clear Status / Server / Security & Pairing / Tools groups, and added read-only ViGEmBus driver status with a 1-click download link when not installed.
- **Low-RAM & steady-state optimizations:** eliminated WinRT overhead from the Windows input agent, switched ViGEmBus detection to a zero-RAM registry check, initialized COM/WinRT once per worker thread without teardown churn, throttled idle polling, and added working-set trimming (~503 KB single-file release exe).

## v2.3.0 (2026-12-22)
- Pairing spam protection & usability: added **Lock New Pairings** tray toggle, **Decline (15m)** button on the PIN dialog with IP-scoped PIN verification (preventing third-party PIN DoS), per-IP rate limiting & deduped PIN prompts, fullscreen focus protection, and automatic PIN window closing on pair/expiry in both User Mode and Windows Service Mode.
- Ultra-low memory footprint & clean shutdown: trimmed working set across service, session agent, and tray processes (~1–2 MB in User Mode / ~3 MB total in Service Mode), fixed tray exit hanging on stuck client threads and leaving a ghost `TVPowerTrayWindow` ("already running" false positive), and added `TaskbarCreated` recovery when Explorer restarts.
- Input & Service Mode reliability: paced Windows `KeyRepeat` `SendInput` chunks (4 keys / 3 ms gap / 6 ms settle) for rock-solid mid-sentence editing in IDEs and browsers, fixed Windows Service Mode input agent socket recovery (`shutdown(Shutdown::Both)` + `conn_lost` respawn), retried all `SendInput` event types across UAC/lock-screen desktop transitions, fixed `%APPDATA%` token cleanup on Clear All Paired Devices, and fixed `sc.exe failure` recovery syntax.
- Refactored platform backends cleanly under `src/platform/{windows,linux}/` with full Linux compilation and packaging parity.

## v2.2.6 (2026-12-22)
- Security hardening (Windows Service & Auth): blocked same-host pairing across all local network interfaces (including multi-homed Wi-Fi/WSL2/VPN/Docker setups), impersonated the active desktop user and rejected UNC/reparse paths before Shell icon extraction, enforced ACL hardening before writing service binaries/tokens with checked `icacls` status and System32 absolute paths, and blocked Windows symlink/junction writes in `AuthStore`.
- Security hardening (Linux): disabled arbitrary desktop app launching when running as `root` under systemd, added `NoNewPrivileges=yes` and `PrivateTmp=yes` to `tvpower-server.service`, and reaped spawned child processes to prevent zombie accumulation.
- Self-updater & stability: fixed silent WinHTTP download truncation (`WinHttpReadData == 0`), made post-redirect domain validation fail-closed with explicit WinHTTP timeouts, switched the Windows Session-0 input agent to incremental `FrameReader`, populated the desktop user's environment block via `CreateEnvironmentBlock`, fixed GDI `HFONT`/clipboard handle leaks, dropped tray locks before blocking I/O, hardened mutex poison handling, and resolved all Clippy warnings.

## v2.2.5 (2026-12-21)
- Redesigned the Windows taskbar tray icon as a full-bleed, optically thickened 45°-tilted remote glyph with a subtle midnight-slate outline (and enlarged the Linux SVG glyph) for crisp legibility at 16×16 and 24×24 taskbar sizes on both dark and light themes.

## v2.2.4 (2026-12-21)
- Updated the Windows taskbar tray icon and Linux desktop/AppIndicator SVG icon to match the new TV Power midnight-slate remote icon with wireless signal waves and crimson power dot.

## v2.2.3 (2026-12-21)
- Blocked PIN pairing requests and verifications from any same-host local interface (in addition to loopback) to prevent local privilege escalation on multi-user systems.
- Updated `clear_tokens()` to truncate `tokens.txt` in-place rather than deleting and recreating it, preserving restrictive Windows Service ACLs.
- Tightened GitHub self-updater URL validation against backslash/whitespace tricks and added post-redirect effective URL verification (`url_effective`) for Linux `curl` downloads.

## v2.2.2 (2026-12-21)
- Replaced blocking TCP frame reads with a timeout-safe incremental `FrameReader` so partial frames across read timeouts never desynchronize the stream and pipelined commands are handled cleanly.
- Fixed multi-client tracking (`ConnectedClients`) so disconnecting one phone no longer drops LED/input state for another connected phone, joined client worker threads cleanly on shutdown, and made `ipconfig` MAC parsing locale-independent.
- Hardened Windows self-updater with WinHTTP final redirect URL validation (`WINHTTP_OPTION_URL`) and atomic `.part` download staging.

## v2.2.1 (2026-12-18)
- Reduced Windows and Linux release binary size (~16 KB smaller on Windows) by switching ASCII comparisons off Unicode case-folding tables, adding linker ICF/GC flags, and trimming redundant string formatting.
- Experimental (opt-in): added Microsoft Store / MSIX / UWP app discovery (such as Spotify) via Windows AppModel Registry + `AppxManifest.xml` with native PNG icons and `shell:AppsFolder` launching in both User Mode and Windows Service Mode, and raised the discovered app catalog cap to 500 entries.

## v2.2.0 (2026-12-18)
- Fixed User Mode connectivity after uninstalling the Windows Service by copying paired device tokens back into `%APPDATA%\TVPowerServer\tokens.txt` while elevated and reloading them automatically so phones stay connected without re-pairing.
- Improved Windows Firewall block detection and cleanup for the running `tvpower-server.exe` path, added clear port-bind error reporting in User Mode, and added automatic Windows Service version-mismatch upgrade prompts when launching a newer server binary.

## v2.1.7 (2026-12-17)
- Security hardening (Linux): replaced the shared `/tmp/tvpower-server-tokens.txt` fallback with `$XDG_RUNTIME_DIR` or a private per-UID `0700` directory, refused writing through symlinks on Unix token files, and replaced external `chmod` invocation in AppImage self-updates with native `fs::set_permissions`.

## v2.1.6 (2026-12-16)
- Added fast batched key-repeat support (`OP_KEY_REPEAT` / `CAP_KEY_REPEAT`) on Windows and Linux so mid-sentence cursor navigation and multi-backspace edits from the Android PC remote complete in milliseconds while preserving standard 40 ms hold timing for manual key taps.

## v2.1.5 (2026-12-16)
- Security hardening (Windows): locked down `C:\ProgramData\TVPowerServer` and `tokens.txt` ACLs so standard users cannot read/modify service tokens or overwrite the `LocalSystem` executable; restricted firewall allow rules to Private/Domain networks only; upgraded the input-agent loopback secret to 256-bit constant-time verification.
- Security hardening (Auth & Protocol): added 5-attempt PIN invalidation with a 30-second lockout, 500 ms failed-auth throttling, loopback pairing block, concurrent TCP client caps & idle timeouts, peer-IP binding for UDP motion sessions, and sanitized client names (no plaintext PINs in logs).
- Security hardening (Self-Updater): replaced Windows `cmd /C` shell execution with a shell-free `--apply-update` helper staged in a private per-user directory, switched Linux downloads to private `0700` temp folders with sanitized filenames, enforced official GitHub HTTPS-only URLs, blocked HTTPS-to-HTTP redirect downgrades, and added strict payload size caps.

## v2.1.4 (2026-12-16)
- Removed **Hide Tray Icon (Service Keeps Running)** from the Windows tray menu so the taskbar icon always stays visible whenever the Windows Service is running.

## v2.1.3 (2026-12-16)
- Synthesized Windows keyboard input using direct PS/2 Set-1 hardware scan codes (`KEYEVENTF_SCANCODE`) with a 40 ms key hold (plus matching Linux `uinput`/`XTest` hold timing) so function keys (`F1`–`F12`), arrows, modifiers, and shortcuts work reliably across all apps, including DirectInput/Raw Input and polling emulators.
- Added a brief one-time first-run prompt offering the optional Windows Service setup for controlling apps that require administrator rights, UAC prompts, and the Windows login screen.
- Added a warning confirmation dialog before uninstalling the Windows Service and clarified tray menu and README descriptions.

## v2.1.2 (2026-12-16)
- Fixed resuming User Mode automatically after uninstalling the Windows Service so paired devices stay responsive immediately.

## v2.1.1 (2026-12-16)
- Improved seamless handoff between Windows Service mode and User Mode when installing or uninstalling the service from the tray icon.

## v2.1.0 (2026-12-16)
- Added live host Caps Lock & Scroll Lock state streaming (Windows & Linux) to reflect physical keyboard lock state on the Android remote.
- Cleaned up the Windows tray menu (Install/Uninstall Windows Service, Start on Windows Boot when service is not installed, Clear All Paired Devices, and mutually exclusive Firewall toggle).
