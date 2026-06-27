# EyeDispLink

> **Android ↔ Windows screen mirror & remote control** — LAN-first, end-to-end encrypted, no cloud required.

---

## Features

| Feature | Android | Windows |
|---|---|---|
| Screen streaming | MediaProjection → H.264 → WebRTC | WebRTC → D3D11 render |
| Remote control | AccessibilityService injection | Mouse/keyboard capture → gRPC |
| File transfer | Chunked, AES-256-GCM, resume | Drag & drop, progress UI |
| LAN discovery | mDNS advertise | mDNS discover |
| Internet | STUN/TURN fallback | STUN/TURN fallback |
| Encryption | TLS 1.3 + DTLS-SRTP + AES-256-GCM | Same |
| Auto-reconnect | 5 attempts, 3s backoff | — |

---

## Requirements

### Android
- Android 10+ (API 29)
- WiFi / LAN connection

### Windows
- Windows 10 / 11 (x64)
- .NET 9 Runtime
- WiFi / LAN connection (same network as Android for LAN mode)

---

## Quick Start

### 1. Build Android

```bash
cd android-app
./gradlew assembleDebug
# Install on device
adb install app/build/outputs/apk/debug/app-debug.apk
```

### 2. Build Windows

```cmd
cd windows-app
dotnet build EyeDispLink.sln --configuration Release
cd EyeLink.Desktop
dotnet run
```

### 3. Pair devices

1. Open EyeDispLink on Android — note the IP shown in Settings
2. On Windows: enter the Android device IP and click **Connect**
3. Enter the 6-digit PIN displayed on Android
4. Done — devices are now paired (remembered for future sessions)

### 4. Start streaming

- Android: tap **Stream** → **Start Streaming** (grant MediaProjection permission)
- Windows: tap **Stream** → **Start Stream**

### 5. Remote control

- Enable **Accessibility Service** on Android (Settings → Accessibility → EyeDispLink)
- Click anywhere on the Windows stream viewer to control the phone

### 6. File transfer

- Windows → Android: drag files onto the stream viewer or use **Files → Select & Send**
- Android → Windows: tap **Files → Send File** on Android

---

## Architecture

```
[Android]                          [Windows]
    │                                  │
    ├── gRPC Client ◄──────────────────► gRPC Server
    │   (Pairing, Control, Files)       (Pairing, Control, Files)
    │                                  │
    ├── WebRTC Sender ─────────────────► WebRTC Receiver
    │   (H.264 video)                   (Decode → WPF render)
    │                                  │
    └── mDNS Advertise ◄───────────────── mDNS Discover
```

See [ARCHITECTURE.md](ARCHITECTURE.md) for full detail.

---

## Project Structure

```
EyeDispLink/
├── android-app/          # Kotlin + Jetpack Compose
│   └── app/src/main/kotlin/com/eyelink/
│       ├── core/         # gRPC, WebRTC, Crypto, Network
│       ├── domain/       # Models, Repositories (interfaces), UseCases
│       ├── data/         # Repository implementations, Room DB
│       ├── features/     # Pairing, Streaming, FileTransfer, Settings
│       ├── services/     # ScreenCaptureService, ConnectionService
│       └── di/           # Hilt modules
│
├── windows-app/          # C# + WPF + .NET 9
│   └── EyeLink.Desktop/
│       ├── Core/         # gRPC channel, mDNS
│       ├── Features/     # Pairing, Streaming, RemoteControl, FileTransfer
│       ├── ViewModels/   # CommunityToolkit.Mvvm
│       ├── Views/        # XAML pages
│       ├── Models/       # Immutable records
│       └── Services/     # Crypto, DeviceStorage
│
├── shared/proto/         # eyelink.proto — shared gRPC definitions
└── docs/                 # Additional documentation
```

---

## Security

- **Transport:** TLS 1.3 (gRPC) + DTLS-SRTP (WebRTC)
- **Pairing:** ECDH P-256 key exchange, PBKDF2-SHA256 PIN derivation
- **File chunks:** AES-256-GCM with per-chunk IV, SHA-256 integrity
- **Storage:** Android Keystore, Windows DPAPI for session tokens
- **No plaintext secrets ever written to disk or logs**

---

## Development Roadmap

See [ROADMAP.md](ROADMAP.md) — 8 phases, targeting production release.

---

## License

Proprietary — EyeDispLink © 2026
