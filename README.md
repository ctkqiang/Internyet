<p align="center">
  <img src="docs/images/hero-banner.png" alt="InterNyet — Offline, Zero-Trace Local PTT Walkie-Talkie" width="100%" />
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-API%2026%E2%80%9335-22C55E?style=flat-square&logo=android&logoColor=white" alt="Android API 26-35" />
  <img src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin Jetpack Compose" />
  <img src="https://img.shields.io/badge/Crypto-AES--256--GCM%20%2B%20HKDF-EF4444?style=flat-square" alt="AES-256-GCM + HKDF-SHA256" />
  <img src="https://img.shields.io/badge/Audio-Opus%2016kHz%2020kbps-0EA5E9?style=flat-square" alt="Opus 16kHz 20kbps" />
  <img src="https://img.shields.io/badge/Flavors-Play%20%7C%20FOSS-14181F?style=flat-square" alt="Play and FOSS flavors" />
  <img src="https://img.shields.io/badge/i18n-EN%20%7C%20%E4%B8%AD%E6%96%87%20%7C%20RU-F59E0B?style=flat-square" alt="English, Chinese, Russian" />
</p>

<h3 align="center">AirDrop-style local Push-to-Talk (PTT) walkie-talkie for Android.<br/>No internet. No ISP. No servers. No accounts. Nothing written to disk.</h3>

---

## What is InterNyet?

**InterNyet** (*pun: "inter-nyet"*) turns 2–4 nearby Android phones into encrypted, instant Push-to-Talk walkie-talkies **completely offline**:

- **Works with zero internet:** Talk over a local Wi-Fi network, one phone's offline mobile hotspot (mobile data off), or direct device-to-device **Nearby Connections** (Bluetooth + Wi-Fi Direct/Aware, no router required).
- **16 channels + optional PIN encryption (`CH 01` – `CH 16`):** Tune to the same channel to talk immediately, or set an optional PIN/passphrase (acting like a cryptographic CTCSS tone) so nobody else on the same channel can hear you or even see your device.
- **Zero-trace by design:** Ephemeral Ed25519 identity, random anonymous callsign (`NODE-4F2A`), channel keys, peer lists, and audio buffers live **strictly in RAM** and are zeroed the moment you switch channels or tap **Wipe & Exit**.

### Where It's Useful

- **No-signal environments:** Hiking, camping, festivals, basements, parking garages, subways, flights, or remote job sites.
- **Offline team coordination:** Small groups (2–4 phones) using a clean single-speaker floor-control model so people never talk over each other.
- **Emergency / outage comms:** Local voice communication when cell towers or ISPs are down.
- **Zero-footprint voice:** Zero accounts, zero phone numbers, zero message/audio history, zero cloud backups, zero telemetry.

---

## Interface & Screenshots

Single-screen tactical dark-mode Jetpack Compose UI with built-in **English**, **Simplified Chinese (中文)**, and **Russian (Русский)** localization (auto-follows Android locale + instant RAM-only in-app toggle):

<table>
  <tr>
    <td align="center" width="33%">
      <img src="docs/screenshots/screen-en-idle.svg" alt="InterNyet English UI — Idle on CH 01" width="260" /><br/>
      <strong>English · IDLE (Hotspot UDP)</strong><br/>
      <sub>Listening on <code>CH 01</code> with PIN encryption enabled, 2 peers online, ephemeral callsign <code>NODE-4F2A</code>.</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/screen-zh-tx.svg" alt="InterNyet Chinese UI — Transmitting on CH 07" width="260" /><br/>
      <strong>中文 · 正在发射 (近场直连)</strong><br/>
      <sub>Holding PTT on <code>CH 07</code> in Nearby proximity mode with live 30-second safety countdown (<code>24s</code>).</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/screen-ru-rx.svg" alt="InterNyet Russian UI — Receiving on CH 07" width="260" /><br/>
      <strong>Русский · ПРИЁМ (Точка UDP)</strong><br/>
      <sub>Remote peer <code>NODE-9C3E</code> holds the floor; PTT button is locked (<code>КАНАЛ ЗАНЯТ</code>) while loudspeaker plays Opus audio.</sub>
    </td>
  </tr>
</table>

### On-Screen Controls at a Glance

| Zone | Control | What It Does |
| :--- | :--- | :--- |
| **Top Bar** | `INTERNYET` · `AUTO/EN/中文/RU` · `HOTSPOT UDP / NEARBY` · **Power Icon** | Switch UI language in RAM, toggle transport mode, or trigger instant **Wipe & Exit** (zeroes all keys & buffers). |
| **Channel Strip** | `-` / `CH 01..16` / `+` · Optional PIN field + `APPLY` | Tune active channel (1 active channel at a time) and derive a private HKDF-SHA256 channel key. |
| **Status Strip** | `PEERS: N` · `NODE-XXXX` · `IDLE / WAIT / RX / TX` | Shows authenticated peers on the same channel + PIN, your ephemeral callsign, and live floor status. |
| **Center** | Circular **HOLD TO TALK** button | Press & hold to claim floor and stream Opus voice (haptic feedback + chirp tones + 30 s max TX safety timer). |
| **Bottom Bar** | `SQUELCH` · `VOLUME` · `MIC ON / MUTED` | Adjust noise squelch gate (0% default), loudspeaker gain, and hardware mic mute. |

---

## How It Works

### Audio, Crypto & Transport Pipeline

```mermaid
flowchart LR
    MIC["Mic<br/>16 kHz Mono PCM"] --> OPUS_E["Opus Encoder<br/>20 ms · 20 kbps<br/>(Concentus)"]
    OPUS_E --> ENC["AES-256-GCM<br/>HKDF-SHA256(CH + PIN)<br/>28B Header AAD"]
    ENC --> TRANS{"LocalTransport"}
    TRANS -- "Mode 1 (Zero GMS)" --> UDP["HotspotUdpTransport<br/>239.73.78.CH + Broadcast<br/>+ Local Unicast"]
    TRANS -- "Mode 2 (Play Flavor)" --> NEARBY["NearbyConnectionsTransport<br/>P2P_CLUSTER<br/>Payload.Bytes + Stream"]
    UDP --> DEC["ReplayWindow +<br/>AES-256-GCM Verify"]
    NEARBY --> DEC
    DEC --> JB["JitterBuffer (40 ms)<br/>+ Opus Decoder / PLC"]
    JB --> SPK["Loudspeaker<br/>Squelch + Volume"]
```

### Single-Speaker PTT Floor-Control State Machine

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> REQUESTING_TX: Hold PTT (broadcast TX_START)
    REQUESTING_TX --> TRANSMITTING: 120 ms collision check passed
    REQUESTING_TX --> RECEIVING: Remote peer wins tie-breaker
    TRANSMITTING --> IDLE: Release PTT or 30 s safety cutoff (send TX_END)
    IDLE --> RECEIVING: Remote TX_START / AUDIO_FRAME
    RECEIVING --> IDLE: Remote TX_END or 1.5 s silence watchdog
```

### Encrypted Wire Packet Format

Every packet fits well under a single Wi-Fi/BLE MTU (~114 bytes for a 20 ms voice frame):

```text
 0      2   3   4   5   6          14       18         26   28        40                N
 +------+---+---+---+---+----------+--------+----------+----+---------+-----------------+
 | "IN" | V |CH |TYP|FLG| SenderID | SeqID  | Time(ms) |Len | Nonce   | AES-256-GCM     |
 |  2B  |1B |1B |1B |1B |   8B     |   4B   |    8B    | 2B |  12B    | Ciphertext+Tag  |
 +------+---+---+---+---+----------+--------+----------+----+---------+-----------------+
 |<--------------------- 28-byte AAD (Authenticated Header) --------->|<-- Encrypted -->|
```

- **Packet types:** `0x01 TX_START`, `0x02 TX_END`, `0x03 AUDIO_FRAME`, `0x04 HEARTBEAT`
- **AAD binding:** Modifying `channelId`, `senderId`, `sequence`, or `timestamp` immediately fails the 128-bit GCM authentication tag.
- **Wrong-PIN isolation:** A peer with a different PIN derives a different 256-bit HKDF key, fails GCM verification, and is dropped silently (never even counted in `PEERS`).

---

## InterNyet vs Alternatives

| Feature | InterNyet | Cloud Walkie-Talkie Apps | Hardware PMR/FRS Radios |
| :--- | :---: | :---: | :---: |
| Works with **zero internet / no SIM** | Yes | No | Yes |
| **No accounts, servers, or phone numbers** | Yes | No | Yes |
| **End-to-end AES-256-GCM + PIN channels** | Yes | Varies | No (analog unencrypted) |
| **Zero disk persistence (RAM-only wipe)** | Yes | No | Yes |
| **Runs on standard Android phones** | Yes | Yes | Requires extra hardware |
| **Screen-off Foreground Service** | Yes | Yes | Hardware always on |

---

## Zero-Trace & Security Policy

- **RAM-only storage:** Zero Room/SQLite databases, zero `SharedPreferences`, zero audio recordings, zero crash/analytics SDKs.
- **No backups:** `android:allowBackup="false"`, `data_extraction_rules.xml`, and `backup_rules.xml` block cloud backup and device transfer.
- **Offline socket guard:** Android's kernel requires `aid_inet` (`INTERNET`) to allocate local IPv4 `DatagramSocket`/`MulticastSocket` descriptors for `HotspotUdpTransport`. At runtime, `LocalNetworkGuard` **hard-blocks any public routable IP** (`SecurityException`), permitting only RFC1918 private LANs (`10/8`, `172.16/12`, `192.168/16`), link-local (`169.254/16`), loopback, limited broadcast, and local multicast (`239.73.78.1–16`). `network_security_config.xml` also disables cleartext HTTP and trusts zero CAs.
- **One-tap Wipe & Exit:** Available both in the top bar and directly in the persistent Foreground Service notification (`Disconnect & Wipe Keys`).

---

## Dual Transport & Build Flavors

| Build Flavor | Package / Application ID | Included Transports | Google Play Services |
| :--- | :--- | :--- | :---: |
| **`play`** | `xin.ctkqiang.internyet` | `HotspotUdpTransport` + `NearbyConnectionsTransport` | Yes (`play-services-nearby`) |
| **`foss`** | `xin.ctkqiang.internyet.foss` | `HotspotUdpTransport` only | **None (100% FOSS)** |

- **`HotspotUdpTransport` (Baseline — Zero Google SDK):** Channel-scoped multicast `239.73.78.<ch>` (port `47800 + ch`) + subnet broadcast + direct local peer unicast. Works over any offline Wi-Fi router or a phone's mobile hotspot with cellular data disabled.
- **`NearbyConnectionsTransport` (Proximity Mode — No Router Required):** Google Play Services Nearby Connections (`Strategy.P2P_CLUSTER`), Service ID strictly namespaced per channel (`xin.ctkqiang.internyet.ch01`..`ch16`), `Payload.Bytes` for floor control, and length-prefixed `Payload.Stream` pipes for encrypted Opus audio frames. Explicitly verifies Bluetooth & Wi-Fi are enabled and prompts the user if either radio is off.

---

## Quick Start: Build, Install & Test

### Prerequisites
- JDK 17 or JDK 21 (auto-detected by `Makefile` on macOS)
- Android SDK Platform 35 (`android-35`) & Build Tools 35.0.0

### Build & Install Shortcuts (`Makefile`)

```bash
make test              # Run unit tests (crypto, protocol, Opus, jitter buffer, guard, PTT)
make build             # Build Play debug APK (Hotspot UDP + Nearby)
make build-foss        # Build pure FOSS debug APK (Hotspot UDP only, zero GMS)
make install           # Build & install Play APK to a connected phone (or DEVICE=<serial>)
make install-all       # Build & install Play APK to ALL connected phones at once
make install-all-foss  # Build & install FOSS APK to ALL connected phones at once
make run               # Install & launch InterNyet
make logs              # Stream filtered InterNyet audio/radio logcat
make help              # List all targets
```

Or run Gradle directly:

```bash
./gradlew testPlayDebugUnitTest testFossDebugUnitTest
./gradlew assemblePlayDebug assembleFossDebug
```

Output APKs:
- Play: `app/build/outputs/apk/play/debug/app-play-debug.apk`
- FOSS: `app/build/outputs/apk/foss/debug/app-foss-debug.apk`

---

### Testing on 2+ Android Phones

#### Phase 1 — Offline Hotspot UDP (Zero Internet)

1. Install the APK on 2–4 Android phones (`make install-all` or sideload from GitHub Releases) and grant Microphone (+ Notification on Android 13+) permissions.
2. On **Phone A**, disable **Mobile Data** and turn on **Mobile Hotspot**.
3. On **Phone B** (and C/D), disable Mobile Data and connect to Phone A's hotspot (*"Connected without internet"* is expected).
4. Set all phones to **HOTSPOT UDP** and tune to `CH 01`. Within ~2–3 seconds the status strip shows **`PEERS: 1`** (or more).
5. Hold **HOLD TO TALK** on Phone A — after the short grant chirp, speak; Phone B switches to **`RX · NODE-XXXX`** (`CHANNEL BUSY`) and plays audio out of the loudspeaker.
6. **Test PIN isolation:** Set PIN `4780` on Phone A and tap **APPLY**. Phone B (open channel) goes silent until you also enter `4780` on Phone B.
7. **Test screen lock & wipe:** Lock Phone B's screen and transmit from Phone A — the Foreground Service keeps playing. Tap **Disconnect & Wipe Keys** in the notification to wipe RAM and exit.

#### Phase 2 — Nearby Connections Proximity Mode (No Hotspot / No Router)

1. Turn off the hotspot and disconnect from Wi-Fi routers, leaving **Bluetooth ON** and **Wi-Fi ON**.
2. Switch the top-bar toggle to **NEARBY** on each phone and grant Android 12+/13+ Bluetooth & Nearby Wi-Fi Devices permissions (or Location on Android 8–12).
3. Tune all phones to the same channel (`CH 01`–`CH 16`) and optional PIN — devices auto-discover via `xin.ctkqiang.internyet.chXX`.

---

## Project Structure

```text
app/src/
├── main/java/xin/ctkqiang/internyet/
│   ├── crypto/      # SessionIdentity (Ed25519), CallsignGenerator, HKDF-SHA256, AES-256-GCM
│   ├── protocol/    # Binary PacketCodec, PacketType, RadioPacket, 64-slot ReplayWindow
│   ├── transport/   # LocalTransport, LocalNetworkGuard, HotspotUdpTransport, RadioStatusChecker
│   ├── audio/       # Concentus OpusCodec, JitterBuffer, ToneGenerator, WalkieAudioEngine
│   ├── ptt/         # PttState, PttController (floor control + collision arbitration + 30s timer)
│   ├── service/     # RadioForegroundService (screen-off radio + Wipe action), PermissionHelper
│   └── ui/          # Single-screen dark-mode Compose WalkieTalkieScreen & Theme
├── play/java/.../   # NearbyConnectionsTransport + Play TransportFactory (isolated GMS)
├── foss/java/.../   # FOSS TransportFactory (zero Play Services dependencies)
└── test/java/.../   # Crypto/wrong-PIN, AAD tampering, Opus, JitterBuffer, Guard & PTT unit tests
```

---

## GitHub Actions CI/CD & APK Releases

Two workflows are included under `.github/workflows/`:

- **[`ci.yml`](.github/workflows/ci.yml)** — runs unit tests (`testPlayDebugUnitTest`, `testFossDebugUnitTest`) and builds both `play` and `foss` debug APKs on every push/PR to `main`.
- **[`release-apk.yml`](.github/workflows/release-apk.yml)** — runs tests, builds both `play` and `foss` release APKs, generates `SHA256SUMS.txt`, and publishes a GitHub Release when you push a version tag (or trigger via **Actions → Release Android APKs → Run workflow**):

```bash
git tag v0.1.0
git push origin v0.1.0
```

### Optional Production Signing Secrets

To sign release APKs with your own release keystore (instead of the automatic sideloadable debug-key fallback), configure these 4 secrets under **Settings → Secrets and variables → Actions**:

- `KEYSTORE_BASE64` — `base64 -i release.jks | tr -d '\n'`
- `KEYSTORE_PASSWORD`
- `KEY_ALIAS`
- `KEY_PASSWORD`
