# TV Power — Hardware, Protocol & OS Quirks Reference

> **Purpose:** Living engineering reference preserving every non-obvious firmware workaround, protocol edge case, security trap, and OS quirk discovered in TV Power v1 so TV Power v2 **never** reintroduces already-solved bugs.  
> **Companion to:** [NEXT_GEN_ARCHITECTURE.md](NEXT_GEN_ARCHITECTURE.md)  
> **Last Updated:** 2026-12-29 *(verified directly against v1.77.3 / PC Server v2.7.3 source)*

---

## Table of Contents

1. [Remote-Wide: Networking, VPN, Discovery & Crypto](#1-remote-wide-networking-vpn-discovery--crypto)
2. [Category 1 — TVs (LG webOS, Samsung, Sony, Vizio, Roku)](#2-category-1--tvs)
3. [Category 2 — Streaming, Media Centers & Smart Home](#3-category-2--streaming-media-centers--smart-home)
4. [Category 3 — PC Client (Wi-Fi, Bluetooth HID, File Transfer & Gestures)](#4-category-3--pc-client-wi-fi-bluetooth-hid-file-transfer--gestures)
5. [Category 4 — Server / Agent (Windows, Linux, macOS & Packaging)](#5-category-4--server--agent-windows-linux-macos--packaging)

---

## 1. Remote-Wide: Networking, VPN, Discovery & Crypto

### 1.1 Wi-Fi Binding, Hotspots, Tailscale & WireGuard (`LanNetwork.kt`, `AppHttp.kt`, `WakeOnLan.kt`)
- **Unvalidated Wi-Fi cellular fallback:** When Wi-Fi has no internet, Android routes unbound sockets over cellular so local TVs fail. Bind local LAN sockets to the active `TRANSPORT_WIFI` / `TRANSPORT_ETHERNET` `Network` while rejecting `TRANSPORT_VPN` and (API 28+) suspended networks (`!NET_CAPABILITY_NOT_SUSPENDED`).
- **Phone Hotspot / Tethering trap:** A phone's own hotspot is NOT a `ConnectivityManager` `Network`; it appears only as an up, non-loopback, non-point-to-point `NetworkInterface` with a private IPv4 not owned by any `cm.allNetworks` `LinkProperties`. Traffic to tethered subnets **must remain unbound (`network = null`)**.
- **Tailscale & WireGuard split-tunnel routing:**
  - Leave sockets **unbound** for Tailscale CGNAT (`100.64.0.0/10`) and Tailscale ULA IPv6 (`fd7a:115c:a1e0::/48`) unconditionally, AND whenever `TRANSPORT_VPN` is active and the target is NOT on the local Wi-Fi subnet.
  - Still **bind to Wi-Fi** for local-link targets (`.local` mDNS, `fe80::` link-local IPv6, and same-subnet RFC1918 IPs) even while a full-tunnel VPN is active.
- **Triple `NetworkCallback` under persistent VPN (`HomeNetworkDetector.kt`):** Under an always-on VPN, switching Wi-Fi ↔ cellular keeps the VPN as the default network so `registerDefaultNetworkCallback` alone misses Wi-Fi changes. Register (1) default callback, (2) `TRANSPORT_VPN` with `removeCapability(NET_CAPABILITY_NOT_VPN)` (otherwise Android hides VPNs!), and (3) dedicated `TRANSPORT_WIFI` callback. Never record a foreign Wi-Fi subnet reached over VPN as "home LAN".
- **Wake-on-LAN (`WakeOnLan.kt`, `NetworkIdentifiers.kt`):** Send 102-byte magic packets (`6×0xFF + 16×MAC`) on UDP port `9` to `255.255.255.255`, directed subnet broadcast (`x.x.x.255`), and optional unicast IP across **all** known NIC MACs (Ethernet + Wi-Fi).

### 1.2 IPv6, SSRF & DNS-Rebinding Defense (`LanHostValidator.kt`, `AppHttp.kt`)
- **IPv6 host/port parsing:** Strip `:port` only when there is a single colon (`firstColon == lastIndexOf(':')`); wrap literal IPv6 in `[...]` for URL authorities.
- **Deprecated IPv6 `fec0::/10` trap:** Java's `InetAddress.isSiteLocalAddress` wrongly accepts deprecated site-local `fec0::/10`—explicitly reject it while allowing RFC 1918, `169.254/16`, `100.64/10`, `127/8`, `::1`, `fe80::/10`, `fc00::/7`, and strict `.local`. Reject URL authority delimiters (`@`, `/`, `\`, `?`, `#`, whitespace) and invalid `::` zero-elision.
- **Pre- and post-DNS validation + zero redirects:** Resolve DNS on the bound LAN `Network` (so `.local` works when cellular/VPN is default), validate **every** resolved IP against private-LAN ranges (defeating `.local` DNS rebinding), disable HTTP/SSL redirects so `X-Plex-Token` / `Authorization` / `X-Auth-PSK` never leak off-LAN, set `TCP_NODELAY = true`, and cap every response body read (e.g. 512 KiB default).

### 1.3 Unified LAN Discovery & Precedence (`UnifiedLanScanner.kt`, `DiscoveryCoordinator.kt`)
- **Never run N simultaneous `/24` TCP sweeps:** 9 parallel brand sweeps (~2,300 SYNs) stall consumer Wi-Fi routers and drop packets. Use a single paced `/24` liveness sweep (classifying `ECONNREFUSED` RST in ~2–10 ms as a live host) → targeted multi-port probe on confirmed live hosts (preserving live-host priority over offline saved IPs) → budgeted stealth-firewall fallback on remaining non-live IPs.
- **Public cellular `/24` guard:** Filter discovered local subnets through private-IP validation so an offline-Wi-Fi cellular interface is never `/24`-swept.
- **Deterministic dual-NIC deduplication:** Collapse multi-homed hosts sharing one `serverId` / `UDN` / MAC deterministically (wired/lower-IP preference) rather than letting parallel probes race.
- **Shield `6466` vs Fire TV `5555` precedence:** Android TV / Shield with ADB enabled exposes both `6466` and `5555`. Always check `6466` before classifying any `5555` host as `"Fire TV"`, and replace Fire TV in-place if Shield arrives later.

### 1.4 Crypto & Wi-Fi Thermal Quirks (`ChaCha20Poly1305.kt`, `LowLatencyWifi.kt`)
- **Conscrypt / SunJCE `Cipher` reuse trap:** Reusing a `ThreadLocal<Cipher>` with the same `(key, nonce)` throws `InvalidKeyException` (SunJCE) or `InvalidAlgorithmParameterException` (Conscrypt). Catch `GeneralSecurityException` and allocate a fresh `Cipher`.
- **In-place AEAD to avoid GC/thermal spikes:** Bulk 60 KB chunks allocated ~180 KB/chunk on Android's Large Object Space (~340 MB per 112 MB file); encrypt in-place into pre-allocated scratch buffers.
- **`WIFI_MODE_FULL_LOW_LATENCY` heat trap:** Holding low-latency Wi-Fi lock continuously or during bulk uploads pins Wi-Fi 6 RF out of power-save and heats phones. Use a demand-driven lease (10 s idle auto-release) for interactive trackpad/Air Mouse, and switch to **`WIFI_MODE_FULL_HIGH_PERF`** during bulk file transfers.

---

## 2. Category 1 — TVs

### 2.1 LG webOS (`devices/webos/`)
- **Transport:** `wss://<ip>:3001` (SSAP, self-signed TLS) + runtime pointer WebSocket from `ssap://com.webos.service.networkinput/getPointerInputSocket`. Discovery: SSDP `ST: urn:lge-com:service:webos-second-screen:1` (avoid `ssdp:all`).
- **webOS 25/26 registration drop (`WebOsClient.kt`):** Sending the legacy `com.lge.test` signed manifest causes webOS 25/26 to **silently drop** registration. Send a flat merged `permissions` list (`manifestVersion: 1`, `appVersion: "1.1"`) with **no signatures**.
- **Settings write 401 bypass (`WebOsCommands.kt`):** Direct `ssap://settings/setSystemSettings` returns `401` without the legacy signed manifest. Brightness (`energySaving: "off"`, `backlight`), `pictureMode`, `soundMode`, and fallback `soundOutput` **must tunnel through** `ssap://system.notifications/createAlert` (targeting `luna://com.webos.settingsservice/setSystemSettings`) followed immediately by `closeAlert`.
- **Picture mode EOTF namespaces (`LgPictureModes.kt`):** SDR, HDR10/HLG, and Dolby Vision use completely separate ID namespaces; sending an SDR ID during HDR/DV is silently ignored. Note: SDR Standard is **`"normal"`** (not `"standard"`), and `"hdrEffect"` is an **SDR** preset. Newer firmware blocks reading `pictureMode` → inspect `backlight`'s `dimension.dynamicRange` and remember per `(tvId, foregroundAppId)`.
- **ARC / Optical volume stepping (`LgSoundOutputs.kt`, `WebOsClient.kt`):** When `volumeStatus.adjustVolume == false` or `soundOutput` is outside `{"tv_speaker", "tv_external_speaker", "headphone", "tv_speaker_headphone"}`, `setVolume` is ignored by ARC/optical receivers; step via pointer `VOLUMEUP`/`VOLUMEDOWN` keys (60 ms spacing). Normalize read aliases (`external_earc`/`hdmi_arc` → `external_arc`, `optical` → `external_optical`, `bluetooth` → `bt_soundbar`, `wired_headphone` → `headphone`).
- **Standby & webOS 1.x power quirks (`WebOsClient.kt`):**
  - Standby TVs **keep port 3001 open**, complete TLS/WS upgrade, then close with `"Try Again Later (EWS)"`. Never infer online status from TCP connect alone; echo `close(1000)` promptly in `onClosing`.
  - Treat `state in {"Active Standby", "Suspend", "Power Off"}` OR `processing` containing `{"Power Off", "Standby", "Suspend"}` as OFF (`"Screen Off"` is still ON).
  - **webOS 1.x (2014):** `getPowerState` returns `404` / `"no such service"` → fall back to command-socket liveness probe with a 10 s post-`turnOff` grace window.
- **IME & pointer socket quirks (`WebOsClient.kt`, `WebOsSession.kt`, `TypingSupport.kt`):**
  - `insertText` requires `replace: false` as a **JSON boolean** (not `0`). Permission `401` errors live in top-level `error` with empty `payload`. Verify Luna-alert `insertText` fallback by watching `surroundingTextLength` increase; cache refusal 3 days unless firmware changes (`getCurrentSWInformation` fails `401` on webOS 26 → fallback `getSystemInfo`).
  - **Never register command and pointer sockets concurrently** with an unknown/stale key (triggers duplicate prompts/overwrite). Pointer socket has no server ping—on resume, probe the command socket and recycle pointer sockets idle >30 s.
  - Store & WoL **both** `wifiInfo.macAddress` and `wiredInfo.macAddress`; never DHCP-heal an IP without matching UDN (`sameUdn`). **Never expose** `inStop` (factory reset) or `tilt` (locks remote until reboot) service commands.

### 2.2 Samsung Tizen (`devices/samsung/`)
- **Transport:** `wss://<ip>:8002` (2018+ `TokenAuthSupport=true`) and `ws://<ip>:8001` (2016–2017 legacy). Metadata: `GET http://<ip>:8001/api/v2/`.
- **Token downgrade trap (`SamsungClient.kt`):** **NEVER** send a saved `token` over cleartext `ws://8001`, even if an unauthenticated `/api/v2/` claims `TokenAuthSupport=false`. Only fall back to `ws://8001` during initial pairing when `tokenAuthSupport != true` AND failure wasn't a user-prompt timeout.
- **Multi-phone name & one-shot drain (`SamsungClient.kt`):** Use per-install client name `"TV Power (<4hex>)"` (backup-excluded) for new pairings while preserving legacy `"TV Power"` for existing tokens. On one-shot WS commands, sleep **150 ms** after `send()` before `close(1000)` or Tizen drops the frame on TCP FIN.
- **Frame TV & `/api/v2/` quirks (`SamsungProto.kt`, `SamsungClient.kt`):**
  - Probe `/api/v2/` before `togglePower`: if unreachable or `PowerState == "standby"`, send WoL instead of hanging on WSS. `isSupport` is often a **JSON-encoded string** inside JSON—parse both levels.
  - Frame TV full power-off requires `Cmd: "Press"` `KEY_POWER` → **3,000 ms** → `Cmd: "Release"` `KEY_POWER` (short click enters Art Mode).
- **2020–2026 app list restriction:** `ed.installedApp.get` is often empty/blocked on newer Tizen → probe `GET /api/v2/applications/<appId>` in parallel against popular apps, then curated catalog. Use `action_type = "NATIVE_LAUNCH"` when `app_type == 4` or `appId.startsWith("org.tizen.")`, else `"DEEP_LINK"`.

### 2.3 Sony Bravia (`devices/sony/`)
- **Transport:** HTTP `80` JSON-RPC (`/sony/{system,audio,avContent,appControl}`) + SOAP IRCC (`/sony/IRCC`, `SOAPACTION: "urn:schemas-sony-com:service:IRCC:1#X_SendIRCC"`), stateless `X-Auth-PSK`. HTTP 401/403 on unauthenticated `getSystemInformation` confirms a PSK-protected Sony TV (`SonyDiscovery.kt`).
- **API version & payload quirks (`SonyProto.kt`, `SonyClient.kt`):**
  - `getSoundSettings` / `setSoundSettings` **must use `"version": "1.1"`** (other methods use `"1.0"`).
  - `setAudioVolume` expects volume as a **JSON string** (`"42"`, `"+1"`, `"-1"`). Always check `!hasRpcError(text)` even on HTTP 200.
  - Screen Off uses `setPowerSavingMode` (`"pictureOff"` ↔ `"off"`). HDMI URIs follow `extInput:hdmi?port=<N>`. Validate IRCC Base64 strictly before XML interpolation.

### 2.4 Vizio SmartCast (`devices/vizio/`)
- **Transport:** HTTPS `7345` with automatic fallback to legacy HTTPS `9000` (cached per IP). Auth header `AUTH`, per-install `vizio_pair_device_id` (backup-excluded).
- **HTTP 200 auth error trap (`VizioClient.kt`):** Unpaired/revoked commands can return **HTTP 200** containing `"REQUIRES_PAIRING"` in the body—check both HTTP 401/403 and body text.
- **Mandatory `HASHVAL` read-before-write (`VizioProto.kt`, `VizioClient.kt`):** Every `PUT` to `/menu_native/dynamic/tv_settings/*` must first `GET` `ITEMS[0].HASHVAL` (64-bit int) and echo it in `{"REQUEST":"MODIFY","VALUE":...,"HASHVAL":...}`.
- **Firmware schema variance (`VizioProto.kt`):** `mute` values arrive as bool, `0`/`1`, or `"On"`/`"Off"`; `T_LIST_V1.ELEMENTS` can be string arrays OR `{NAME, VALUE}` object arrays; HDMI names use hyphens (`"HDMI-1"`). Key endpoint requires trailing slash (`PUT /key_command/`).

### 2.5 Roku (`devices/roku/`)
- **Transport:** HTTP `8060` ECP (stateless, no PIN). Newer Roku OS defaults "Control by mobile apps" to *Limited*/*Disabled* → HTTP 403 (`NeedsPairing`). Every `POST` must include an empty `text/plain` body.
- **Literal typing & TV inputs (`RokuProto.kt`, `RokuClient.kt`):** `POST /keypress/Lit_<char>` keeps ASCII alphanumerics raw but must uppercase percent-encode all spaces, punctuation, and UTF-8 bytes (`Lit_%20`). `GET /query/apps` mixes apps (`type="appl"`) and Roku TV inputs (`type="tvin"` or `id` starting with `"tvinput."`). Streaming sticks omit `<power-mode>` (treat blank or `"PowerOn"` as ON). Deep standby drops port `8060` → send both WoL and `PowerOn`.

---

## 3. Category 2 — Streaming, Media Centers & Smart Home

### 3.1 NVIDIA Shield & Android TV / Google TV (`devices/androidtv/`)
- **Three protocols:** ATV Remote v2 mutual TLS (`6467` pair / `6466` control, varint-length-prefixed protobuf), Shield Companion (`8987` mouse/apps, **raw unprefixed** protobuf Envelope), and ADB (`5555`).
- **CRITICAL — `BeyonderIME` / Gboard Hijack Trap (`ShieldMouseClient.kt`, `ShieldClient.kt`):**
  - **NEVER** send `imeQueryStatePacket` (`SERVICE_IME=1004` cmd `6`) on port `8987` or route regular keys over `8987`—Shield's `BeyonderServer` switches system IME to `BeyonderIME` and **never restores Gboard** until reboot! Route all D-pad/IME over port `6466`; one-shot widgets must negotiate `FEATURES_NO_IME`.
- **CRITICAL — Kodi `virtual-remote_23b.xml` Gamepad Hijack (`ShieldProto.kt`, `ShieldClient.kt`):**
  - Google's `virtual-remote` advertises `SOURCE_GAMEPAD`, causing Kodi to treat `DPAD_CENTER` as Pause and `BACK` as Stop. When `currentApp` is Kodi (`org.xbmc.*`), remap `DPAD_CENTER` → `KEYCODE_ENTER` (66) and `BACK` → `KEYCODE_DEL` (67) (unless `imeFieldActive`). After a long-hold (`>= 300 ms`) of `DPAD_CENTER`, recycle the port-6466 socket and enforce a 35 ms gap to prevent Kodi's context menu ignoring `BACK`.
- **Port-6466 protobuf traps (`ShieldProto.kt`, `ShieldKeyboardLogic.kt`, `ShieldClient.kt`):**
  - **Voice PCM:** Client→Server field `31` (`remoteVoicePayload`) is **raw `bytes`** (8 kHz, 16-bit mono PCM, 1600 B / 100 ms), NOT a nested submessage! Wait **180 ms** after `SetActive` on a fresh session before sending `KEYCODE_SEARCH`.
  - **`RemoteImeShowRequest` (field 22) wire-type trap:** Shield sends varint `08 01` (wire type 0) in field 1 instead of a `RemoteAppInfo` submessage (wire type 2)—only read `ime_counter` when field 1 is wire type 2, or Shield drops all `RemoteImeBatchEdit` packets!
  - **Zero-width `BatchEdit` bug:** `AtvRemote` ignores `start`/`end` when `start == end`; expand mid-string inserts by 1 surrogate-safe anchor char so `start < end`. Non-echoing apps (YouTube TV Cobalt) fall back to paced `KEYCODE_DEL` + insert.
  - **Settings button on Shield:** Shield ignores `KEYCODE_SETTINGS` (176) on port `6466` → launch `com.android.tv.settings` via port `8987` `SERVICE_APP` first.
  - **Port 8987 quirks:** Keepalive every 20 s uses exact bytes `08 00 28 FA E0 A6 C0 D1 30`; send `MOUSE_SET_RANGE` (`-127..127`) before first pointer event; split deltas into `[-127, 127]` chunks.
- **Multi-phone certs (`ShieldCert.kt`):** Per-install DER X.509 RSA-2048 cert with unique `CN=tvpower-<8hex>` (auto-rotate legacy `CN=tvpower`) and unique client/service names (all backup-excluded). Polo SHA-256 secret uses **minimal unsigned big-endian** modulus/exponent bytes (strip leading `0x00`). Pin server cert fingerprint with constant-time compare. Sleep **150 ms** after one-shot flush before TCP close.

### 3.2 Amazon Fire TV (`devices/firetv/`, `ShieldAdbClient.kt`)
- **ADB RSA double-hash trap (`ShieldAdbClient.kt`):** `adbd` requires PKCS#1 v1.5 signing over `SHA1_DIGEST_INFO_PREFIX` (15 B) + 20-byte token using **`NONEwithRSA`** (NOT `SHA1withRSA`!). Public key in `AUTH_RSAPUBLICKEY` must be Android's exact 524-byte little-endian `RSAPublicKey` struct (n0inv + 256B LE modulus + 256B LE Montgomery `R² mod n` + 4B LE exponent). Extend `soTimeout` to 25 s when awaiting first-time TV approval.
- **Shell escaping & pooling (`FireTvProto.kt`, `ShieldAdbClient.kt`):** Pool one authenticated TCP socket per IP (avoids repeated RSA-2048 handshakes). For `input text`, encode spaces as `%s`, strip non-printable ASCII, and backslash-escape all POSIX shell metacharacters. Launch apps via `monkey -p <pkg> -c LEANBACK_LAUNCHER 1 || LAUNCHER 1`.

### 3.3 Apple TV — tvOS Companion Link (`devices/appletv/`)
- **Ephemeral port re-resolution (`AppleTvDiscovery.kt`, `CompanionClient.kt`):** `_companion-link._tcp.` port changes on **every reboot**—fast-try cached `ip:port`, then re-resolve via Bonjour matching saved `serviceName` (`udn`). Filter out Macs/HomePods via TXT `rpMd` starting with `"AppleTV"` or `(hex(rpFl) & 0x4000) != 0`. Prefer IPv4 over IPv6 on API 34+ `registerServiceInfoCallback`.
- **OPACK & HAP crypto traps (`Opack.kt`, `HapPairing.kt`, `AppleTvCrypto.kt`, `Tlv8.kt`):**
  - **NEVER insert containers (`List`/`Map`) into OPACK's back-reference table**—otherwise leaf indices shift and tvOS rejects frames.
  - Encode `_sid` as explicit unsigned 64-bit (`OpackUInt64`, tag `0x33`) because bit 63 can be set.
  - Short ASCII AEAD nonces (`"PS-Msg05"`, `"PV-Msg02"`, etc.) are **left-padded with zeros to 12 bytes**; split TLV8 values >255 B across consecutive same-tag items. Close TCP socket **before** zeroizing AEAD keys so reader thread cannot race.
- **Exact handshake & input traps (`CompanionClient.kt`, `BinaryPlist.kt`):**
  - Post-Pair-Verify order: `_systemInfo` → `_touchStart` → `_sessionStart` → `TVRCSessionStart` (**ignore errors on older tvOS**) → `_tiStart` → `_interest` (`_iMC`). Timeout mid-header/body **must fail closed** to avoid AEAD nonce desync (only send `NO_OP` keepalive on timeout before byte 0).
  - **Select tap vs long-press:** Bare `_hidC` Select triggers long-press! Normal OK must send `_hidC` Select down → **20 ms** → up → `_hidT` Click (`_tPh=5`) at `(1000, 1000)`.
  - **Wake & Sleep:** Sent as a **single UP event (`_hBtS = 2`)**, never down+up.
  - **RTI Keyboard:** Real tvOS returns an empty `_tiStart` reply and pushes `bplist00` `_tiD` asynchronously in `_tiStarted` events; encode pure-ASCII `bplist00` strings as `0x50` and non-ASCII as `0x60` (UTF-16BE).

### 3.4 Media Centers — Kodi, Plex & Jellyfin (`devices/{kodi,plex,jellyfin}/`)
- **Kodi:**
  - **Kodi 19+ vs `<19` keymaps:** Try `Input.ButtonEvent(keymap="KB")` first; on RPC error fall back to `Input.<Action>`, and for OK query `GUI.GetProperties`: if `windowId` is `12005` (FullscreenVideo) or `12006` (Visualisation) and `currentcontrol.label` is empty, send `Input.ShowOSD` (legacy `Input.Select` is a no-op there).
  - Batch JSON-RPC 2.0 polls (1 POST idle, 2 POSTs playing) and chunk subtitle/audio delay nudges (`100 ms` / `25 ms` steps) to ≤50 per batch.
  - On HTTP 401, auto-try Kodi's default `"kodi:"` before prompting; resolve Android `NsdManager` `_xbmc-jsonrpc-h._tcp.` on a single worker (concurrent `resolveService` fails on Android).
- **Plex:**
  - **Two GDM ports:** `32412` discovers **Players** (`239.0.0.250` + broadcast), `32414` discovers **Media Servers (PMS)**; TCP fallback checks `32500` (player) and `32400` (PMS).
  - Request a short-lived **delegation token** (`GET /security/token?type=delegation&scope=all`, JSON or XML) for `playMedia` URLs instead of exposing the user's long-lived `X-Plex-Token`.
  - Timeline XML omits URL scheme → preserve saved `https://` when host matches. Update streams on **both** player (`/player/playback/setStreams`, subtitle off = `"0"`) and PMS (`PUT /library/parts/{partId}?...&allParts=1`). Emulate relative volume/mute locally (Plex lacks step/toggle APIs).
- **Jellyfin:**
  - **Docker `172.x` bridge IP trap:** UDP `7359` (`"who is JellyfinServer?"`) responses from containers often advertise an unreachable Docker bridge IP in `Address`—override host with the UDP packet's `senderIp` while keeping scheme & port. Probe multi-instance Docker ports `8096..8099`.
  - **API key vs user token:** `/Users/Me` fails for admin API keys → fall back to `GET /Users` (object or array).
  - **Session rotation & ticks:** Cache session IDs 12 s, prefer pinned `sessionId` → `clientLabel` → first `SupportsRemoteControl == true`, retry once on HTTP 404/400. Timestamps are 100 ns .NET ticks (`ms * 10_000`); subtitle off is `Index = "-1"`.

### 3.5 Smart Home — Home Assistant & Yeelight (`devices/smarthome/`)
- **Home Assistant:**
  - Validate `entity_id` strictly (`^[a-z0-9_]{1,64}\.[a-z0-9_]{1,128}$`) before URL interpolation; store Bearer tokens per hub (`ha_token_<host>_<port>`), never inside entity JSON; skip `(host, port)` entity dedup when `entity_id` is present.
  - **Never send both `rgb_color` and `color_temp_kelvin`** in `light.turn_on` (HA rejects it). Support both modern Kelvin (`supported_color_modes`) and legacy mireds (`1_000_000 / mireds`, min/max inverted!). Batch-refresh via one `GET /api/states` per hub (capped at 2 MB).
- **Yeelight LAN:**
  - Discovery uses **SSDP port `1982`** (NOT `1900`), `ST: wifi_bulb`, Base64 `name` header, TCP `55443`.
  - Bulbs emit unsolicited `{"method":"props",...}` lines asynchronously—read up to 6 bounded lines (4 KB cap) matching `id == expectedId`.
  - Bulbs rate-limit at ~60 cmds/min (throttle sliders to 160 ms) and **reject `set_bright` while powered off** (send `set_power("on")` first or use atomic `set_scene` for CT/RGB).

---

## 4. Category 3 — PC Client (Wi-Fi, Bluetooth HID, File Transfer & Gestures)

### 4.1 Wi-Fi PC Client (`devices/pc/WifiPc*.kt`)
- **Dual transport:** 250 Hz coalesced UDP `47892` (20 B + 8 B truncated HMAC-SHA256 in V2) on `THREAD_PRIORITY_URGENT_DISPLAY` + `TCP_NODELAY` `47891` (flushing pending pointer deltas before clicks). Chunk UTF-8 pastes at ≤900 chars without splitting surrogate pairs (≤4095 B frame).
- **V2 anti-downgrade & deferred DHCP heal:** Pin `wifi_pc_v2_pin_<sha256_16hex>` after V2 auth and refuse plaintext `OP_AUTH` downgrade. Only persist a MAC-healed IP **after** cryptographic auth succeeds (reverts on `OP_AUTH_ERR`).
- **Adaptive keepalive:** 2.5 s `soTimeout` while active, relaxing to 10 s idle; piggyback `OP_PING` during active input if ≥2 s since last RX to catch half-open TCP drops fast.
- **Android 11+/GrapheneOS UDP broadcast:** Compute subnet broadcast from `ConnectivityManager.getLinkProperties()` (more reliable than `NetworkInterface.interfaceAddresses`) plus an unbound pass for hotspots.

### 4.2 Bluetooth Classic HID (`BluetoothHidClient.kt`, `HidProtocol.kt`, `PcDriverHelpers.kt`)
- **Windows Sniff-mode lag:** Idle Bluetooth HID enters 300–500 ms Sniff mode. Send silent 0-delta mouse reports every **150 ms** while foregrounded and an immediate poke on touch down if idle >60 ms.
- **L2CAP QoS `SERVICE_GUARANTEED` wedge:** **NEVER** pass `SERVICE_GUARANTEED`—Windows L2CAP `QoS_Setup` rejection permanently wedges Android's `HidDeviceService` until BT is toggled! Use `SERVICE_BEST_EFFORT`, and auto-retry with `null` QoS if disconnected within 4 s of handshake.
- **Stuck `registerApp` / `pluggedDevice` trap:** Never auto-connect to OS-remembered `pluggedDevice` when `targetAddress` is blank (spurs ghost pairing prompts). Break stuck `STATE_CONNECTING` (>4 s) with `disconnect()` → 250 ms → `unregisterApp()` → 300 ms → `registerApp()`.
- **Dual-mode Windows BLE / Phone Link trap:** Filter out `DEVICE_TYPE_LE` bonds, deduplicate rotating BLE RPAs by device name, and invoke `createBond(TRANSPORT_BREDR)` so dual-mode PCs bond over Classic HID.
- **Windows `hidbth.sys` startup drop & LED channels:** Wait **320–420 ms** after a new connection before sending Consumer/Media keys (`hidbth.sys` drops early reports). Reply `ERROR_RSP_SUCCESS` to `onSetReport` or Windows stalls HID init; parse Lock LEDs from both `onSetReport` (Windows) and `onInterruptData` (Linux/macOS).

### 4.3 Background File Transfer (`PcFileTransferManager.kt`, `PcFileTransferService.kt`)
- Dedicated `AUTH_MODE_TRANSFER` stream (512 KB send buffer, 8 MiB ACK window); after any single-file cancel/error, drain with `OP_PING`/`OP_PONG` so the next file in a batch never desyncs.
- **Android 14/15 `dataSync` FGS `onTimeout`:** Override both `onTimeout(startId)` (API 34) and `onTimeout(startId, fgsType)` (API 35) to abort cleanly, mark remaining files retryable, and `stopSelf(startId)`. Synchronize `stopForeground` + `stopSelfResult(lastStartId)` on main thread to avoid racing a fresh enqueue. Track exact `boundNetwork` in `NetworkCallback`.

### 4.4 Keyboard Diffing, Air Mouse & Touchpad Gestures (`PcKeyboardLogic.kt`, `ui/gestures/`)
- **Inline PC keyboard (`PcKeyboardLogic.kt`):** Count **Unicode code points** (not UTF-16 code units) for cursor/backspace steps; never split surrogate pairs; disambiguate repeated chars (`"boook"` → `"book"`) via `currentSelectionEnd`.
- **Android 8.0 translucent orientation crash (`PointerSink.kt`):** Skip `requestedOrientation` lock on API 26 (`Build.VERSION_CODES.O`) when `isTranslucent == true` (e.g. `QuickPadActivity`)—Android 8.0 throws `IllegalStateException`.
- **VSYNC unbuffering & multi-touch (`PcTouchpadGesture.kt`, `LgTouchpadGesture.kt`):** Call `view.requestUnbufferedDispatch(event)` on `ACTION_DOWN` to cut pointer latency; separate `tapThresholdPx` (2.2 dp) from `longPressDriftPx` (10 dp); latch multi-touch until all fingers lift so staggered release never fires a stray click. On `ACTION_POINTER_UP`, compute remaining finger screen coords via `event.getX(rem) + (event.rawX - event.getX(0))` (`rawX`/`rawY` always refer to pointer 0).

---

## 5. Category 4 — Server / Agent (Windows, Linux, macOS & Packaging)

### 5.1 Core Server, Framing, Auth & Subprocesses (`pc-server/src/`)
- **Winsock `accept()` inherits non-blocking mode (`server.rs`, `protocol.rs`):** On Windows, accepting from a non-blocking `TcpListener` returns a non-blocking `TcpStream` (making `set_read_timeout` a no-op and busy-spinning at 100% CPU). Always call `stream.set_nonblocking(false)` immediately after `accept()`.
- **Timeout-safe framing (`protocol.rs`):** Never use `read_exact` across short read timeouts (loses partial bytes)—use an incremental `FrameReader`.
- **Local multi-homed self-pairing bypass (`server.rs`):** `ip.is_loopback()` alone lets an unprivileged local app pair with an elevated Service via the PC's Wi-Fi/WSL2/VPN IP. Block whenever `ip.is_loopback() || UdpSocket::bind((ip, 0)).is_ok()`.
- **Auth & transfer invariants (`auth.rs`, `server.rs`):**
  - Always lock `pin_state` before `ip_limits`; scope PIN attempts to `requester_ip`; check `revocation_gen` inside active sessions so `Clear Paired Devices` kicks live connections immediately.
  - Only fire `ReleaseAll` when the **last** client disconnects (`ConnectedClients`).
  - When rejecting a busy transfer (`SHARING_ERR_BUSY`), briefly read incoming bytes, send error, then `shutdown(Shutdown::Write)` so kernel RST doesn't swallow the error frame. Send proactive `OP_FILE_ACK` probes after 3 s of silence to catch dead peers quickly. Absorb trailing chunks after mid-file abort (`aborted_current_file`) to keep batch framing aligned.
- **Subprocess SIGPIPE & locale traps (`process.rs`, `server.rs`, `updater.rs`):**
  - In bounded subprocess capture, abort/kill on **stdout** overflow, but **keep draining & discarding stderr to EOF** past `max_stderr` so verbose tools (`wget`) never die from `SIGPIPE`.
  - Run `wget`, `pactl`, `wpctl`, `playerctl` with `LC_ALL=C`; parse `ipconfig /all` MACs locale-independently without English label matching. Always set `CREATE_NO_WINDOW` (`0x0800_0000`) on Windows helper spawns.
- **Cloud Files vs NTFS Junctions (`sharing.rs`, `auth.rs`):**
  - Never blanket-reject `FILE_ATTRIBUTE_REPARSE_POINT`—OneDrive/iCloud/Dropbox Known Folder Move makes `Downloads` a Cloud Files placeholder! Allow **only** `(tag & !0x0000_F000) == 0x9000_001A` (`IO_REPARSE_TAG_CLOUD*`), rejecting junctions/symlinks on all ancestors. Allow trusted OS root symlinks (`/var`/`/tmp`/`/etc` on macOS, root-owned `/home`/`/var`/`/tmp` on Fedora Silverblue/Bazzite/SteamOS).
  - Windows atomic commit uses `MoveFileW` (no overwrite) with 5×100 ms retries on `ERROR_SHARING_VIOLATION` (32) / `ERROR_ACCESS_DENIED` (5) for Defender AV scans; Unix uses `hard_link` + `remove_file` falling back to `symlink_metadata` + `rename` only on `EOPNOTSUPP`/`ENOTSUP`/`EPERM`/`EXDEV` (FAT32/exFAT). Strip BiDi RLO chars (`0x202A..=0x202E`, `0x2066..=0x2069`, etc.) and prefix Windows reserved names (`CON`, `NUL`, `COM1..9`, etc.).
- **Self-updater traps (`updater.rs`):**
  - **WinHTTP:** Set explicit timeouts, disallow HTTPS→HTTP downgrades (`WINHTTP_OPTION_REDIRECT_POLICY = 1`), fail closed on `WINHTTP_OPTION_URL` host check, and check `WinHttpReadData == 0` as **error** (not EOF!).
  - **Linux:** Support `wget` fallback when `curl` isn't installed (stock Ubuntu); verify effective URL (`curl -w`) or `LC_ALL=C` stderr `Location:` headers (`wget`). Enforce `SHA256SUMS.txt` fail-closed.

### 5.2 Windows Backend (`src/platform/windows/`)
- **Session-0 fail-closed impersonation & ACLs (`service.rs`, `sharing_win.rs`, `input.rs`):**
  - File/share ops under Windows Service **must fail closed** if no interactive console user is signed in (`WTSGetActiveConsoleSessionId() == 0xFFFF_FFFF` or impersonation fails)—never write, rename, or delete `.part` files as `LocalSystem` (`disarm_cleanup()` if user signed out mid-transfer!).
  - Write secret files (`agent.key`, `ipc.key`, `tokens.txt`, `tokens_v2.txt`) by creating empty → `icacls /inheritance:r` with language-independent SIDs (`*S-1-5-18:F`, `*S-1-5-32-544:F`, optional `*S-1-5-4:R`) → verifying non-reparse → writing in-place (truncate in-place on `clear_tokens` to preserve DACLs). Never pass secrets on CLI args (Event ID 4688).
  - Load `combase.dll`/`setupapi.dll` strictly via full System32 paths; use `/DELAYLOAD:` in `build.rs` so headless service/agent stays ~1–2 MB RAM.
  - Session-1 clipboard relay (`CreateProcessAsUserW`): clear `HANDLE_FLAG_INHERIT` on parent pipe ends, write stdin on a helper thread, cap stdout at `MAX_CLIPBOARD_BYTES + 1`, and kill via 3 s watchdog.
- **`SendInput` & desktops (`input.rs`, `hid_map.rs`):**
  - Use PS/2 Set-1 `KEYEVENTF_SCANCODE` (`wVk = 0`). **`MOD_RIGHT_SHIFT` (`0x36`) MUST NOT set `KEYEVENTF_EXTENDEDKEY`**, whereas Right Ctrl/Alt, Win keys, Arrows, Nav cluster, and NumLock MUST set it.
  - Pace `KeyRepeat` in 4-key chunks (3 ms gap + 6 ms settle) so Chrome/Electron/IDEs don't drop keys. XOR `want_shift ^ caps_on` on ASCII letters; call `SetThreadDesktop(new)` **before** `CloseDesktop(prev)`.
- **Tray deadlocks, WinRT GSMTC & ViGEmBus (`tray.rs`, `dialogs.rs`, `audio_media.rs`, `gamepad.rs`):**
  - **Drop `TRAY_STATE` lock before** `DestroyWindow`, `srv.stop()`, IPC, or `MessageBoxW`. Destroy `TVPowerTrayWindow` before `srv.stop()`. Handle `RegisterWindowMessageW("TaskbarCreated")` for Explorer restarts and `SHQueryUserNotificationState` to avoid stealing fullscreen game focus on PIN popups.
  - Only call `CoUninitialize`/`RoUninitialize` on `S_OK`/`S_FALSE` (never `RPC_E_CHANGED_MODE`), and release cached COM objects **before** `RoUninitialize`. WinRT GSMTC is Session-1 only (tray relays `NP|<json>` to Service). `IPolicyConfig::SetDefaultEndpoint` is vtable slot **13**.
  - Check ViGEmBus via registry `HKLM\...\Services\ViGEmBus` (zero RAM); `SP_DEVICE_INTERFACE_DETAIL_DATA_W` needs 4-byte alignment (`cbSize = 8` on 64-bit, `DevicePath` at byte offset **4**). Never call `SetProcessWorkingSetSize` inside active polling loops.

### 5.3 Linux Backend (`src/platform/linux/`)
- **`/dev/uinput` & X11 XTest (`input.rs`, `gamepad.rs`):** `/dev/uinput` requires `modprobe uinput` + udev `MODE="0660", GROUP="input"`. XTest keycodes are `evdev + 8`, mouse buttons are `1=L, 2=M, 3=R`, wheel is `4/5/6/7`. Linux gamepad `ABS_Y`/`ABS_RY` are inverted vs XInput—widen to `i32` before negating so `-(-32768i16)` never panics.
- **Wayland vs X11 & root safety (`input.rs`, `audio_media.rs`, `tray.rs`, `service.rs`):**
  - Order `wl-paste`/`wl-copy` vs `xclip`/`xsel` by `WAYLAND_DISPLAY`; reap daemonizing clipboard writers asynchronously (`process.rs`).
  - When `geteuid() == 0` (systemd service), disable clipboard, URL opening, app launching, and default share dir.
  - Older `xdg-open` rejects `--`; pass validated URLs/paths without `--`. Escape Pango `&`, `<`, `>` in `notify-send`.
  - Support **both** `pactl` and WirePlumber `wpctl` (stock Ubuntu 24.04+ omits `pactl`); move active `sink-inputs` after `pactl set-default-sink`; separate `Audio -> Sinks:` from `Video -> Sinks:` in `wpctl status`.
  - `gtk_main()` ignores `SIGINT`/`SIGTERM` → poll an atomic shutdown flag via `g_timeout_add(250, ...)` calling `gtk_main_quit()`. Replace running binaries atomically via sibling temp + `rename` (avoid `ETXTBSY`).

### 5.4 macOS Backend (`src/platform/macos/`)
- **CoreGraphics & IOKit (`input.rs`, `apps.rs`):**
  - `CGEventKeyboardSetUnicodeString` must emit **1 Unicode scalar per event** with `CGEventSetFlags(ev, 0)` (otherwise virtual key `0` = `A` triggers `Cmd+A`!).
  - Standalone modifiers must use `kCGEventFlagsChanged` (type `12`); arrows need `NumericPad | SecondaryFn`; F-keys/nav need `SecondaryFn`. Toggle Caps Lock via `IOHIDSetModifierLockState`, media keys via 64-byte 8-byte-aligned `NX_SYSDEFINED` (`14`).
  - Coalesce high-rate mouse deltas against `last_posted_pt` (within 40 ms) because `CGEventGetLocation` lags async `CGEventPost`; clamp to cached `CGDisplayBounds`.
  - Run `pbpaste`/`pbcopy` with `LC_CTYPE=UTF-8` and `LC_ALL` removed or non-ASCII UTF-8 corrupts under LaunchAgent.
- **CoreAudio (`audio_media.rs`):** Fallback chain `'vmvc'` → `'volm'` elem 0 → average channels 1 & 2; check `AudioObjectIsPropertySettable`; skip writing `'mute'` when unmuting an already-unmuted BT/USB device; key devices by persistent `'uid '` (not transient `AudioObjectID`). 64-bit `AudioBufferList` has 4B padding after `mNumberBuffers` (buffers start at offset 8, stride 16).
- **AppKit ABI, `CGImageRef` & LaunchAgent (`tray.rs`, `service.rs`):**
  - On Apple Silicon (`aarch64`), **always** transmute `objc_msgSend` to its exact non-variadic `extern "C" fn(...)` signature.
  - `NSWorkspace.iconForFile:` must run on `_dispatch_main_q`, call `CGImageRetain` before draining `NSAutoreleasePool`, and release unclaimed `CGImageRef` in `Drop`.
  - Quit via `[NSApp stop:nil]` + synthetic event (NOT `[NSApp terminate:]`, which skips `handle.stop()`). Use a non-blocking self-pipe for `SIGINT`/`SIGTERM`, detaching signal handlers **before** closing the FD.
  - Refuse `Start at Login` under `/Volumes/` (DMG) or `/private/var/folders/` (Gatekeeper Translocation); use `KeepAlive.SuccessfulExit = false` + `LimitLoadToSessionType = Aqua`; pass `bootstrap_now/bootout_now = false` when toggled from inside a running menu-bar instance.

### 5.5 Packaging & CI Gotchas (`packaging/`)
- **macOS (`build-macos-packages.sh`):** Ad-hoc sign **inside-out** (binary first, then `.app` bundle—no `--deep` on sign—then `codesign --verify --deep --strict`); bound `qlmanage -t` with a 10 s `kill -9` watchdog (hangs headless CI); retry `hdiutil create` up to 5× (Spotlight `"Resource busy"`); set `COPYFILE_DISABLE=1` for `.tar.gz`.
- **Linux (`build-linux-packages.sh`, `tvpower-server.service`):** `.deb` installs udev/systemd under `/lib/` (`dpkg-deb --root-owner-group`); Arch/RPM use `/usr/lib/`. RPM needs `%global debug_package %{nil}`; AppImage needs `--appimage-extract-and-run` (CI lacks FUSE). `postinst` guards `systemctl try-restart` with `[ -d /run/systemd/system ]`. Never add `PrivateDevices=yes` to `tvpower-server.service` (blocks `/dev/uinput`).
