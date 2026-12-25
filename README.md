# InterNyet

> **Inter-Nyet** (*no internet, no ISP, no cloud, no accounts*) — an open-source, offline, zero-trace local Push-to-Talk (PTT) walkie-talkie for Android.

- **Package / Bundle ID:** `xin.ctkqiang.internyet` (`xin.ctkqiang.internyet.foss` for the Play-Services-free FOSS flavor)
- **Localization:** English (`en`), Simplified Chinese (`zh` / 中文), Russian (`ru` / Русский) — follows Android system locale automatically plus a RAM-only in-app quick switcher (`AUTO / EN / 中文 / RU`)
- **Min / Target SDK:** Android 8.0 (API 26) – Android 15 (API 35)

---

## Core Design & Zero-Trace Policy

1. **Zero Servers, Zero Accounts, Zero Persistence:**
   - No backend servers, no login, no analytics, no crash reporting, no Room/SQLite database, no SharedPreferences, and no audio/message history written to disk.
   - Ephemeral Ed25519 identity (`SessionIdentity`), anonymous callsign (`NODE-XXXX`), HKDF-SHA256 channel keys, peer tables, and PCM/Opus buffers live **strictly in RAM** and are zeroed immediately on channel switch or **Wipe & Exit**.
   - `android:allowBackup="false"`, `data_extraction_rules.xml`, and `backup_rules.xml` disable all cloud backups and device transfers.
2. **Offline-Only Socket Enforcement:**
   - Android's kernel requires `aid_inet` (`android.permission.INTERNET`) to allocate even local LAN `DatagramSocket` / `MulticastSocket` descriptors for `HotspotUdpTransport`.
   - `LocalNetworkGuard` enforces at runtime that **every socket bind and outbound datagram targets only RFC1918 private LANs (`10/8`, `172.16/12`, `192.168/16`), link-local (`169.254/16`), loopback, limited broadcast, or local-scope multicast (`239.73.78.x`)**. Any public routable IP throws `SecurityException`.
   - `network_security_config.xml` disables cleartext HTTP and trusts zero external CAs.
3. **End-to-End Authenticated Channel Encryption:**
   - Channel key derivation via **HKDF-SHA256** from `(channelId 01..16 + optional PIN/passphrase)` acting like a cryptographic CTCSS tone.
   - Every packet (`TX_START`, `TX_END`, `AUDIO_FRAME`, `HEARTBEAT`) is encrypted with **AES-256-GCM** using unique 96-bit nonces and binding the 28-byte binary header as Associated Authenticated Data (AAD). Wrong-PIN peers fail AEAD authentication and are silently dropped.
4. **Realistic Walkie-Talkie Radio Model:**
   - **1 active channel at a time** (`CH 01` – `CH 16`) with instant stepped switching.
   - **Single-speaker PTT floor control** (`IDLE → REQUESTING_TX → TRANSMITTING` / `RECEIVING`) with deterministic collision arbitration, 60 ms sequence-ordered jitter buffer + Opus PLC, and a **30-second max continuous TX safety timer**.
   - **Audio pipeline:** 16 kHz mono 16-bit PCM (`AudioRecord` / `AudioTrack`) encoded to **20 ms Opus frames at 20 kbps** using pure-Java RFC 6716 Concentus (zero NDK).

---

## Dual Transport & Build Flavors

| Build Flavor | Application ID | Transports Included | Google Play Services |
| :--- | :--- | :--- | :--- |
| **`play`** | `xin.ctkqiang.internyet` | `HotspotUdpTransport` + `NearbyConnectionsTransport` | Yes (`play-services-nearby`) |
| **`foss`** | `xin.ctkqiang.internyet.foss` | `HotspotUdpTransport` only | **None** |

- **`HotspotUdpTransport` (Baseline — Zero Google SDK):** Channel-scoped multicast `239.73.78.<ch>` (port `47800 + ch`) + local subnet directed broadcast + direct local peer unicast. Works over any offline Wi-Fi router or one phone's mobile hotspot with cellular data turned off.
- **`NearbyConnectionsTransport` (Proximity Mode — No Router Required):** Google Nearby Connections (`Strategy.P2P_CLUSTER`), Service ID strictly namespaced per channel (`xin.ctkqiang.internyet.ch01` .. `ch16`), `Payload.Bytes` for tiny floor-control packets, and length-prefixed `Payload.Stream` pipes for encrypted Opus audio frames. Explicitly verifies Bluetooth & Wi-Fi are enabled and prompts the user if either radio is off.

---

## Building from Source

### Prerequisites
- JDK 17 or JDK 21
- Android SDK with Platform 35 (`android-35`) and Build Tools 35.0.0

### Build Both Flavors & Run Unit Tests

You can use the included `Makefile` shortcuts (which auto-detect JDK 21 on macOS) or `./gradlew` directly:

```bash
# Quick Make shortcuts
make test              # Run unit tests for both Play and FOSS flavors
make build             # Build Play debug APK (Hotspot UDP + Nearby)
make build-foss        # Build FOSS debug APK (Hotspot UDP only, zero Play Services)
make install           # Build & install Play APK to connected device (or DEVICE=<serial>)
make install-all       # Build & install Play APK to ALL connected phones at once
make install-all-foss  # Build & install FOSS APK to ALL connected phones at once
make run               # Install & launch InterNyet
make help              # Show all Makefile targets
```

Or run Gradle directly:

```bash
# Run crypto, protocol, Opus codec, jitter buffer, LocalNetworkGuard & PTT state machine unit tests
./gradlew testPlayDebugUnitTest testFossDebugUnitTest

# Build Play flavor (Hotspot UDP + Nearby Connections)
./gradlew assemblePlayDebug

# Build pure FOSS flavor (Hotspot UDP only, zero Play Services)
./gradlew assembleFossDebug
```

Output APKs:
- Play flavor: `app/build/outputs/apk/play/debug/app-play-debug.apk`
- FOSS flavor: `app/build/outputs/apk/foss/debug/app-foss-debug.apk`

---

## Installing & Testing on 2+ Android Phones

### 1. Install on 2–4 Android Devices

Connect each device via USB with USB Debugging enabled (or sideload the APK directly):

```bash
adb -s <DEVICE_1_SERIAL> install -r app/build/outputs/apk/play/debug/app-play-debug.apk
adb -s <DEVICE_2_SERIAL> install -r app/build/outputs/apk/play/debug/app-play-debug.apk
```

Launch **InterNyet** on each phone and grant the requested Microphone (and Notification on Android 13+) permissions.

### 2. Test Phase 1 — Offline Hotspot UDP (Zero Internet)

1. On **Phone A**, disable **Mobile Data** (or enable Airplane Mode then turn Wi-Fi/Hotspot on) and enable **Mobile Hotspot**.
2. On **Phone B** (and optional Phones C/D), turn off Mobile Data and connect to Phone A's Wi-Fi hotspot ("Connected without internet" is ideal!).
3. Ensure all phones are set to **HOTSPOT UDP** (top bar) and tuned to the same channel (e.g., `CH 01`).
4. Within ~2–3 seconds, the status strip should update to **`PEERS: 1`** (or more) with each device showing its own ephemeral callsign (`NODE-XXXX`).
5. **Test PTT & Floor Control:**
   - Press and hold **HOLD TO TALK** on Phone A. After the brief chirp, speak into Phone A — Phone B should display `RX · NODE-XXXX` (`CHANNEL BUSY`), lock its PTT button, and play your voice.
   - Release on Phone A -> roger beep plays and Phone B returns to `IDLE`.
6. **Test Encrypted PIN Isolation (CTCSS):**
   - Enter a PIN (e.g., `4780`) on Phone A and tap **APPLY**.
   - Phone B (still open channel) can no longer hear Phone A or see Phone A's heartbeats.
   - Enter the same PIN `4780` on Phone B and tap **APPLY** -> encrypted audio and peer count immediately resume!
7. **Test Screen-Lock Background Operation & Zero-Trace Wipe:**
   - Lock Phone B's screen and transmit from Phone A — the Foreground Service keeps receiving audio.
   - Tap **Disconnect & Wipe Keys** in the persistent notification (or the red power icon in the top bar) -> all keys, peers, and buffers are wiped from RAM and the app exits cleanly.

### 3. Test Phase 2 — Nearby Connections Proximity Mode (No Hotspot / No Router)

1. Disconnect all phones from Wi-Fi / turn off the mobile hotspot (leave **Wi-Fi ON** and **Bluetooth ON** — Nearby uses BLE + Wi-Fi Direct/Aware peer-to-peer without any router).
2. Switch the top-bar transport toggle to **NEARBY** on all phones.
3. Grant the Android 12+/13+ Bluetooth & Nearby Wi-Fi Devices permissions when prompted (or Location on Android 8–12). If Bluetooth or Wi-Fi is off, use the in-app banner shortcuts to turn them on and tap **RETRY**.
4. Tune all phones to the same channel (`CH 01` – `CH 16`) and optional PIN. Peers on the same channel automatically discover each other under `xin.ctkqiang.internyet.chXX`, and PTT floor control + Opus audio work identically to Hotspot UDP.

---

## GitHub Actions CI/CD & APK Releases

Two workflows are included under `.github/workflows/`:

- **`ci.yml`** — runs unit tests (`testPlayDebugUnitTest`, `testFossDebugUnitTest`) and builds both debug APKs on every push/PR to `main`.
- **`release-apk.yml`** — runs tests, builds both `play` and `foss` release APKs, generates `SHA256SUMS.txt`, and publishes a GitHub Release automatically when you push a version tag (or trigger manually via **Actions → Release Android APKs → Run workflow**):

```bash
git tag v0.1.0
git push origin v0.1.0
```

### Optional Production Release Signing Secrets

To sign GitHub Release APKs with your own release keystore (instead of the automatic debug-key fallback), add these 4 repository secrets under **Settings → Secrets and variables → Actions**:

- `KEYSTORE_BASE64` — `base64 -i release.jks | tr -d '\n'`
- `KEYSTORE_PASSWORD`
- `KEY_ALIAS`
- `KEY_PASSWORD`
