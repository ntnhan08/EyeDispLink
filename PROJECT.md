# PROJECT.md — EyeDispLink

> Phiên bản: 1.0.0 | Ngày khởi tạo: 2026-06-24

---

## 1. Mục tiêu dự án

EyeDispLink là hệ thống truyền màn hình và điều khiển từ xa Android ↔ Windows.  
Không phụ thuộc cloud. Hoạt động hoàn toàn trên LAN (ưu tiên) và Internet (fallback STUN/TURN).

**Mục tiêu cốt lõi:**
- Zero-latency screen streaming (< 100ms trên LAN)
- Full remote control (touch, swipe, key injection)
- Bidirectional file transfer với resume support
- End-to-end encryption (TLS 1.3 + AES-256)
- Production-grade reliability (auto-reconnect, crash recovery)

---

## 2. Chức năng

### Android App
| Module | Mô tả |
|---|---|
| Screen Capture | MediaProjection API → H.264/H.265 encode → WebRTC |
| Remote Control | Nhận gRPC event → AccessibilityService injection |
| File Transfer | Chunked upload/download, SHA-256 verify, resume |
| Pairing | mDNS discovery, QR code, PIN auth |
| Connection Mgmt | gRPC keepalive, auto-reconnect, background Foreground Service |

### Windows App
| Module | Mô tả |
|---|---|
| Screen Viewer | WebRTC decode → WPF render (D3D11) |
| Remote Control | Mouse/keyboard input → gRPC event stream |
| File Transfer | Drag & drop, progress UI, bidirectional |
| Device Manager | Multi-device list, status monitoring |
| Connection | LAN auto-discovery + manual IP + Internet relay |

---

## 3. Tech Stack

### Android
```
Language:     Kotlin 1.9+
UI:           Jetpack Compose
Streaming:    MediaProjection API + WebRTC (libwebrtc)
Network:      gRPC (grpc-kotlin) + OkHttp
Storage:      Room Database + DataStore
Async:        Coroutines + Flow
Min SDK:      29 (Android 10)
Target SDK:   35 (Android 15)
```

### Windows
```
Language:     C# 12
UI:           WPF + .NET 9
Streaming:    WebRTC.NET (SIPSorcery)
Network:      gRPC (Grpc.Net.Client)
Pattern:      MVVM (CommunityToolkit.Mvvm)
Render:       Direct3D11 via SharpDX
```

### Shared Protocol
```
RPC:          gRPC (Protocol Buffers 3)
Streaming:    WebRTC (DTLS-SRTP)
Discovery:    mDNS (Multicast DNS / RFC 6762)
Encryption:   TLS 1.3 (gRPC transport) + AES-256-GCM (file chunks)
```

---

## 4. Kiến trúc

```
[Android Device]
    │
    ├── MediaProjection → H264 Encoder → WebRTC PeerConnection
    │                                           │
    ├── gRPC Client ←────────────────────────── gRPC Server
    │       │                                      │
    │   Signaling / Control / File RPC         [Windows App]
    │                                              │
    └── AccessibilityService ←── RemoteControl ─── WPF Viewer
                                                   │
                                            WebRTC PeerConnection
                                            → D3D11 Renderer
```

**Clean Architecture layers (Android):**
```
Presentation → Domain → Data
      │           │        │
  Compose UI   UseCases  Repositories
  ViewModels   Entities  gRPC/Room/File
```

**MVVM (Windows):**
```
View (XAML) ↔ ViewModel (CommunityToolkit) ↔ Service/Repository
```

---

## 5. Tiêu chuẩn coding

### Chung
- Không dùng magic number → named constant
- Không để TODO trong production code
- Mọi public function phải có KDoc/XMLDoc
- Error handling phải explicit, không silent-catch
- Không hardcode IP/port/secret

### Kotlin
- Prefer `val` over `var`
- Sealed class cho state machine
- `suspend fun` cho I/O, không dùng callback hell
- `StateFlow` / `SharedFlow` cho reactive state

### C#
- Nullable reference types enabled
- `async/await` toàn bộ I/O
- `IDisposable` / `IAsyncDisposable` cho resource
- `record` cho immutable DTO

---

## 6. Tiêu chuẩn test

### Android
```
Unit test:       JUnit5 + MockK
Integration:     Robolectric
UI test:         Compose Testing
Coverage:        ≥ 80% core modules
```

### Windows
```
Unit test:       xUnit + Moq
Integration:     TestContainers (nếu cần)
UI test:         WPF UI Automation
Coverage:        ≥ 80% core modules
```

### End-to-End
- Android ↔ Windows thực tế trên LAN
- Xem TEST_PLAN.md

---

## 7. Tiêu chuẩn bảo mật

| Layer | Cơ chế |
|---|---|
| Transport | TLS 1.3 (mutual auth gRPC) |
| Streaming | DTLS-SRTP (WebRTC built-in) |
| File chunks | AES-256-GCM, per-file key |
| Pairing | ECDH key exchange + PIN verify |
| Storage | Android Keystore / Windows DPAPI |
| No secrets in code | Env / Keystore only |

**Threat model:** LAN MITM, replay attack, unauthorized device pairing.  
**Không** lưu private key trên disk unencrypted.  
**Không** chấp nhận kết nối chưa paired.
