# ZipShare — Wireless File Transfer for Android

A simple, fast, zero-friction file transfer app. Turns your Android phone into a
local file server that any nearby device (Android, iPhone, Mac, Windows, Linux)
can connect to via **a normal web browser** — no second app install required.

## ✨ Features

- 📶 **Transfer over local Wi-Fi** (or phone hotspot) — no internet needed
- 🌐 **Any device, any OS** — receiver just opens a URL in any browser
- 📱 **QR code pairing** — scan with iPhone/Android camera to open the URL instantly
- 📤 **Send + 📥 receive** — phone can share files out AND accept uploads in
- 🚀 **Fast** — limited only by Wi-Fi speed, no cloud round-trip
- 🔒 **Local only** — files never leave your network
- 🌗 **Material You theming**, dark mode support
- 🔔 **Foreground service** keeps the server running when the screen is off
- 🪄 **Share sheet integration** — "Share → ZipShare" from Photos, Files, etc.

## 🏗 Architecture

```
┌─────────────────────────────────────────────────┐
│  Android phone  (running ZipShare)              │
│  ┌───────────────────────────────────────────┐  │
│  │  Jetpack Compose UI                       │  │
│  │  ─ pick files to share                    │  │
│  │  ─ show QR + http://<ip>:8080             │  │
│  │  ─ list received files                    │  │
│  └───────────────────────────────────────────┘  │
│  ┌───────────────────────────────────────────┐  │
│  │  Foreground Service                       │  │
│  │  ┌─────────────────────────────────────┐  │  │
│  │  │  Embedded Ktor HTTP server (0.0.0.0:8080)│  │
│  │  │  GET  /               → browser UI   │  │  │
│  │  │  GET  /api/files      → list shared  │  │  │
│  │  │  GET  /api/files/{id} → download     │  │  │
│  │  │  POST /api/upload     → receive      │  │  │
│  │  └─────────────────────────────────────┘  │  │
│  └───────────────────────────────────────────┘  │
└───────────────▲─────────────────────────────────┘
                │   local Wi-Fi
┌───────────────┴─────────────────────────────────┐
│  Any other device → browser at http://<ip>:8080  │
└─────────────────────────────────────────────────┘
```

## 🔧 Build

### Prerequisites (one-time setup)

1. **Android Studio** (provides JDK 17 + Android SDK).
   Download: https://developer.android.com/studio
   → Open it once → run the Setup Wizard → let it finish downloading the SDK.
   *Or* install the command-line SDK alone via:
   ```sh
   brew install --cask android-commandlinetools
   ```

2. **Accept Android SDK licenses**:
   ```sh
   yes | $ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager --licenses
   ```

### Build the APK

From this directory:

```sh
./gradlew assembleDebug
```

The resulting APK will be at:
```
app/build/outputs/apk/debug/app-debug.apk
```

### Install on your phone

Option A — via USB + ADB (recommended):
```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Option B — manual:
1. Transfer the `.apk` to your phone (Google Drive, email, USB).
2. On the phone, tap the file → allow "Install from unknown sources".

## 📲 How to use

1. Open **ZipShare** on the phone.
2. Tap **Start** → the app shows a URL and a QR code.
3. Tap **+ Add files** to pick what to share.
4. On the other device:
   - Either open the URL (`http://192.168.x.x:8080`) in a browser.
   - Or scan the QR with the phone's camera.
5. The browser page lists the shared files → tap to download.
6. To send files back → drop files into the **"Send to phone"** box on the web page.

## 🌍 Roadmap — Internet transfer (V2)

The current version only works on the same local network. Possible upgrades:

- **WebRTC P2P** — like Snapdrop, a tiny public signaling server matches peers,
  then data flows browser↔phone directly, even across NATs.
- **Reverse tunnel** — optional Cloudflare Tunnel / ngrok-style endpoint so the
  phone's server is reachable from anywhere on the internet.

## 📦 Tech stack

- **Kotlin** + **Jetpack Compose** (Material 3)
- **Ktor** (CIO engine) for the embedded HTTP server
- **ZXing** for QR code generation
- **AndroidX Foreground Service** for resilience
- No Firebase / Google cloud / third-party dependency beyond these — 100% local.

## 🪪 License

MIT — do whatever you want with it.
