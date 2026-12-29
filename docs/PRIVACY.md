# TV Power — Privacy Policy

*Last updated: 28 December 2026*

TV Power is a free, open-source Android remote control app for **LG webOS TVs**, **Samsung Smart TVs**, **Sony Bravia TVs**, **Vizio SmartCast TVs**, **Roku TVs & streaming devices**, **Amazon Fire TV**, **Apple TV *(Beta)***, **Android TV / Google TV**, **NVIDIA Shield**, **Kodi**, **Plex**, **Jellyfin**, **PCs (mouse & keyboard over Wi-Fi or Bluetooth)**, and **Smart Home (Home Assistant & Yeelight LAN)**.

> **Summary:** TV Power does **not** collect, track, sell, or share any personal data. It has no user accounts, no analytics, no advertising, and no developer-operated servers.

---

## What the app stores locally

All app data is stored locally in the app's private storage on your phone. Android's automatic cloud backup and device-to-device credential transfer are explicitly disabled (`android:allowBackup="false"`, `android:dataExtractionRules`) so pairing credentials are never uploaded without your action. Specifically, the app stores:

- **Saved device profiles** — device names, types, local IP addresses, MAC addresses (for Wake-on-LAN and Bluetooth pairing), and discovery identifiers (such as UDN).
- **Local pairing credentials** — pairing tokens and keys issued by your own devices so you do not have to re-pair every time (LG webOS client key, Samsung Tizen token, Sony PSK, Vizio PIN token, Apple TV Companion Link HAP Ed25519 keys — kept strictly local to each phone and excluded from `.tvpower` backups, Android TV / Shield mutual-TLS client certificate and private key, Kodi/Jellyfin local credentials, Home Assistant Long-Lived Access Token, and Wi-Fi PC Server pairing token).
- **Smart Home configuration** — local Home Assistant server URL & imported entity IDs, Yeelight bulb IP addresses and ports, custom names, room groups, and your saved lighting presets.
- **Shortcuts & cached icons** — configured TV/Shield app shortcuts, custom PC keyboard shortcuts and categories, Hybrid Gamepad mappings, and locally cached app icons.
- **Appearance & remote preferences** — built-in theme selection, per-device accent colors, default navigation pad, Air Mouse & scroll wheel preferences, landscape layout preferences, home-screen widget layouts, Lock Screen Remote preferences, and app language.
- **Local home-network fingerprint** — an anonymized local subnet/gateway fingerprint stored only on your phone so the optional Lock Screen Remote and home-screen widgets can automatically pause or hide when you leave home. No Wi-Fi SSID or location data is collected.

None of this data is ever sent to the developer or any third party. Removing a device forgets its saved pairing, and uninstalling the app deletes all stored data.

---

## Settings Backup & Restore (`.tvpower` files)

TV Power includes an optional, account-free Backup & Restore feature. Backup files are only created when you explicitly tap **Export Backup** in Settings and are saved or shared strictly to the destination you choose (for example, your phone's storage, Files, or a share target). Because a backup contains your saved devices, preferences, and local pairing keys, you can optionally protect it with a passphrase using **AES-256-GCM** encryption (with PBKDF2-HMAC-SHA256 key derivation). TV Power never uploads or sees your backup files or passphrase.

---

## Local network, VPN, Bluetooth, Microphone & IR communication

- **Local Wi-Fi (LAN) & private VPNs:** Remote control traffic goes directly between your phone and your own devices on your local network (or your own private Tailscale / WireGuard VPN) — LG webOS WebSockets, Samsung Tizen WebSockets/REST, Sony Bravia IP Control, Vizio SmartCast HTTPS, Roku ECP (`8060`), Amazon Fire TV ADB (`5555`), Apple TV Companion Link (`_companion-link._tcp.`, ChaCha20-Poly1305 AEAD), Android TV / NVIDIA Shield mutual-TLS Remote Protocol v2 (`6466`) & Companion control (`8987`), Kodi/Plex/Jellyfin local APIs, encrypted Wi-Fi PC Server (ChaCha20-Poly1305 AEAD TCP & HMAC-SHA256 UDP), Smart Home (Home Assistant local REST API port `8123` & Yeelight UDP/TCP `55443`), and Wake-on-LAN magic packets.
- **Bluetooth HID:** When using Bluetooth PC mode, your phone connects directly to your paired PC as a standard Bluetooth wireless mouse and keyboard. No input leaves your phone and PC.
- **Voice Search microphone (NVIDIA Shield):** If you grant microphone permission and tap **Voice** on NVIDIA Shield, live 8 kHz PCM audio is streamed directly over mutual-TLS (`port 6466`) to your own Shield while the listening sheet is open, and stops immediately when you finish, dismiss, or leave the app. Audio is never saved to disk or sent to any developer server.
- **Infrared (IR):** On phones with an IR blaster, optional IR codes (such as power, OK, or service menu codes) are transmitted directly from the phone to your TV.
- **Keyboard input:** Text typed into TV or PC keyboard fields is sent directly to the target device's active input and is not logged or retained by the app.
- **PC Share (Clipboard, Links & Files):** Only when you explicitly open **Share** on a paired Wi-Fi PC and tap an action, TV Power reads plain-text content from Android's clipboard (capped at 60 KB, plain text only) or streams files you select via Android's document picker directly to your PC over ChaCha20-Poly1305 encrypted LAN. Clipboard text and file contents are never logged, retained by the app, or sent off your local network.

---

## Limited internet requests

TV Power does not send telemetry, usage statistics, or crash reports, and all device control and app shortcut icons are loaded strictly from your own devices over your local network — never from Google Play, Steam CDNs, or third-party cloud servers. The app makes an HTTPS internet request only for the following optional feature:

- **App update checks (GitHub):** When **Automatically check for updates** is enabled in **Settings › About & Updates** (or when you tap **Check for Updates** manually), the app checks the official GitHub repository (`api.github.com/repos/wikid24/TVPower/releases/latest`). You can turn automatic update checks off anytime for 100% LAN-only operation. If you choose to install an update, the APK is downloaded over HTTPS from GitHub and its package name and SHA-256 signing certificate are verified against the installed app before launching Android's installer.

---

## Optional TV Power PC Server (Windows, macOS & Linux)

If you use the optional open-source **TV Power PC Server** for Wi-Fi PC control, it runs entirely on your local network with no accounts, analytics, or external servers. Authorized phone pairing tokens are stored locally on your PC and can be cleared anytime from the server tray menu. Received PC Share files are saved directly to your chosen local Share Folder (`Downloads/TVPower` by default), and clipboard/file sharing can be disabled anytime via **Disable Sharing**.

---

## Permissions

| Permission | Purpose |
|---|---|
| `INTERNET` | Communicate with your TVs, streamers, media centers, PCs, and smart lights over your local network (or private VPN), and optionally check GitHub for app updates. |
| `ACCESS_WIFI_STATE` / `ACCESS_NETWORK_STATE` / `CHANGE_WIFI_MULTICAST_STATE` | Discover TVs, PCs, and smart lights on your local Wi-Fi (SSDP/mDNS/UDP multicast) and route local device traffic over Wi-Fi/VPN instead of mobile data. |
| `BLUETOOTH_CONNECT` / `BLUETOOTH_SCAN` (`neverForLocation`) / `BLUETOOTH_ADVERTISE` | Discover, pair, and operate your phone as a Bluetooth HID mouse and keyboard for your PC. On Android 11 and earlier, Android also requires `BLUETOOTH`, `BLUETOOTH_ADMIN`, and `ACCESS_FINE_LOCATION` for Bluetooth scanning; TV Power never collects, stores, or uses your location. |
| `RECORD_AUDIO` | Optional, requested only when using **Voice Search** on NVIDIA Shield to stream live microphone audio directly to your Shield over local mutual-TLS. |
| `TRANSMIT_IR` | Send optional infrared codes on phones equipped with an IR blaster. |
| `VIBRATE` | Provide optional haptic feedback for button presses, touchpad, and swipe pad. |
| `WAKE_LOCK` | Keep Wi-Fi/screen responsive during active remote sessions and support the optional *Keep screen on* setting. |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_CONNECTED_DEVICE` / `FOREGROUND_SERVICE_DATA_SYNC` | Keep the optional Bluetooth PC widget bridge responsive (`connectedDevice`) when enabled in Settings, and keep user-initiated encrypted PC file transfers running reliably (`dataSync`) while the app is minimized or the screen is locked (both stop automatically once finished or disconnected). |
| `REQUEST_INSTALL_PACKAGES` | Launch Android's package installer when you choose to install a verified in-app update from GitHub Releases. |
| `POST_NOTIFICATIONS` | Display the optional **Lock Screen Remote** notification when enabled in Settings, as well as foreground status notifications during user-initiated PC file transfers and optional Bluetooth PC widget sessions. |

---

## Bug reports & feedback

The **Report a Bug / Feedback** option in Settings opens the [GitHub Issues](https://github.com/wikid24/TVPower/issues) page in your browser with a prefilled draft containing your app version, Android OS version, and phone model. The app itself sends nothing automatically; information is only shared if you choose to post an issue on GitHub, which is governed by GitHub's privacy policy.

---

## Children's privacy

TV Power is a general-purpose utility and is not directed at children. It collects no personal information from anyone.

---

## Changes to this policy

If this policy changes, the updated version will be posted in this document with a revised date above.

---

## Contact

Questions or privacy concerns? Open an issue on [github.com/wikid24/TVPower/issues](https://github.com/wikid24/TVPower/issues).
