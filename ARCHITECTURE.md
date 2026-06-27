# ARCHITECTURE.md — EyeDispLink

> Version: 1.0.0 | 2026-06-24

---

## 1. Tổng quan hệ thống

```
┌─────────────────────────────────────────────────────────────────────┐
│                        EyeDispLink System                           │
│                                                                     │
│  ┌──────────────────────┐         ┌──────────────────────────────┐  │
│  │    Android Device    │         │       Windows Desktop        │  │
│  │                      │         │                              │  │
│  │  ┌────────────────┐  │  gRPC   │  ┌────────────────────────┐  │  │
│  │  │ gRPC Client    │◄─┼─────────┼─►│ gRPC Server            │  │  │
│  │  └────────────────┘  │  TLS13  │  └────────────────────────┘  │  │
│  │                      │         │                              │  │
│  │  ┌────────────────┐  │ WebRTC  │  ┌────────────────────────┐  │  │
│  │  │ WebRTC Client  │◄─┼─────────┼─►│ WebRTC Client          │  │  │
│  │  │ (PeerConn)     │  │ DTLS    │  │ (PeerConn)             │  │  │
│  │  └────────────────┘  │         │  └────────────────────────┘  │  │
│  │                      │         │                              │  │
│  │  ┌────────────────┐  │  mDNS   │  ┌────────────────────────┐  │  │
│  │  │ mDNS Responder │◄─┼─────────┼──│ mDNS Discoverer        │  │  │
│  │  └────────────────┘  │         │  └────────────────────────┘  │  │
│  └──────────────────────┘         └──────────────────────────────┘  │
└─────────────────────────────────────────────────────────────────────┘
```

---

## 2. Module Architecture

### 2.1 Pairing & Authentication

```
[Windows]                         [Android]
    │                                 │
    ├── mDNS Query (_eyelink._tcp)    ├── mDNS Advertise
    │                                 │
    │◄────────── Discovery ───────────┤
    │                                 │
    ├── Initiate Pair (gRPC) ─────────►│
    │                                 ├── Show PIN / QR
    │   ECDH Public Key Exchange      │
    │◄────────── Verify PIN ──────────►│
    │                                 │
    ├── Session Token Generated       ├── Session Token Stored
    │   (Android Keystore)            │   (Windows DPAPI)
    │                                 │
    └── Paired ───────────────────────┘
```

### 2.2 Screen Streaming

```
[Android]
  │
  ├── MediaProjection.createVirtualDisplay()
  │       │
  │   ImageReader (Surface)
  │       │
  │   ScreenCaptureService (Foreground)
  │       │
  │   H.264 Hardware Encoder (MediaCodec)
  │       │
  │   EncodedFrame (ByteArray + timestamp)
  │       │
  │   WebRTC VideoTrack → PeerConnection.addTrack()
  │       │
  │   ICE/DTLS-SRTP
  │       │
  └───────┼────────────────────────────► [Windows]
          │                                 │
          │                        WebRTC VideoReceiver
          │                                 │
          │                        H.264 Decode (hardware)
          │                                 │
          │                        D3D11 Texture → WPF D3DImage
          │                                 │
          │                        Screen Viewer UI
```

**Adaptive Bitrate:**
```
Bandwidth estimator (REMB/TWCC) → Target bitrate adjustment
Low bandwidth   → 500 Kbps, 720p30
Medium          → 2 Mbps, 1080p30
High (LAN)      → 8 Mbps, 1080p60
```

### 2.3 Remote Control

```
[Windows WPF]
  │
  ├── Mouse Move → MouseEvent(x%, y%)
  ├── Mouse Click → ClickEvent(x%, y%, button)
  ├── Scroll → ScrollEvent(dx, dy)
  ├── Key Press → KeyEvent(keyCode, modifiers)
  │
  ├── gRPC Bidirectional Stream: ControlStream
  │       │
  │       │  TLS 1.3
  │       │
  └───────►[Android]
              │
          ControlEventDispatcher
              │
          ├── Touch: AccessibilityService.performGlobalAction()
          │           + GestureDescription
          │
          ├── Key: InputMethodService (nếu IME) hoặc
          │        Instrumentation (nếu root)
          │
          └── Scroll: UiAutomation.injectInputEvent()
```

**Tọa độ chuẩn hóa:**  
Windows gửi (x, y) dạng tỉ lệ float [0.0, 1.0] của viewport.  
Android scale theo display size thực tế.

### 2.4 File Transfer

```
[Sender]
  │
  ├── Chunk File: 1MB chunks
  ├── SHA-256 per chunk
  ├── AES-256-GCM encrypt (per-file key, from ECDH session)
  │
  ├── gRPC ClientStreaming: FileUploadStream
  │       │
  │   FileChunk {
  │       file_id, chunk_index, total_chunks,
  │       data (bytes), sha256, is_last
  │   }
  │       │
  └───────►[Receiver]
              │
          ├── Decrypt chunk
          ├── Verify SHA-256
          ├── Write to temp file
          ├── On complete: rename to final path
          └── gRPC response: FileTransferResult {success, bytes_received}
```

**Resume Transfer:**  
- Sender gọi `QueryTransferStatus(file_id)` → nhận `chunks_received[]`  
- Chỉ gửi lại chunks còn thiếu

---

## 3. gRPC Service Definitions

```protobuf
// Xem shared/proto/eyelink.proto
service EyeLinkService {
  // Pairing
  rpc InitiatePairing (PairRequest) returns (PairResponse);
  rpc ConfirmPairing (PinConfirmRequest) returns (SessionToken);

  // Streaming signaling
  rpc ExchangeSDP (SDPMessage) returns (SDPMessage);
  rpc ExchangeICE (stream ICECandidate) returns (stream ICECandidate);

  // Remote control
  rpc ControlStream (stream ControlEvent) returns (stream ControlAck);

  // File transfer
  rpc UploadFile (stream FileChunk) returns (FileTransferResult);
  rpc DownloadFile (FileRequest) returns (stream FileChunk);
  rpc QueryTransferStatus (TransferStatusRequest) returns (TransferStatusResponse);

  // System
  rpc GetDeviceInfo (Empty) returns (DeviceInfo);
  rpc Heartbeat (stream HeartbeatPing) returns (stream HeartbeatPong);
}
```

---

## 4. Data Flow Summary

| Flow | Protocol | Latency target |
|---|---|---|
| Screen video | WebRTC (DTLS-SRTP) | < 100ms (LAN) |
| Control events | gRPC stream | < 20ms (LAN) |
| File transfer | gRPC stream + AES | Bandwidth-limited |
| Signaling | gRPC unary | < 50ms |
| Discovery | mDNS | < 2s |

---

## 5. Connection State Machine

```
DISCONNECTED
    │
    ├──[mDNS / Manual IP]──►DISCOVERING
    │                            │
    │                    [Device found]
    │                            │
    │                        PAIRING
    │                            │
    │                    [PIN verified]
    │                            │
    │                       CONNECTED
    │                            │
    │                     ┌──────┴──────┐
    │                  STREAMING    IDLE
    │                     │
    │              [Network drop]
    │                     │
    │               RECONNECTING (3s backoff, max 5x)
    │                     │
    │              [Timeout / fail]
    │                     │
    └──────────────── DISCONNECTED
```

---

## 6. Security Architecture

```
Pairing:
  ECDH P-256 key exchange
  PIN = PBKDF2-SHA256(user_input, nonce, 100000 iter)
  SessionToken = HMAC-SHA256(shared_secret, device_id + timestamp)

Transport:
  gRPC over TLS 1.3
  Certificate pinning (self-signed, generated at first pair)
  WebRTC DTLS 1.2 (mandatory)

File encryption:
  FileKey = HKDF(session_secret, file_id)
  AES-256-GCM, unique IV per chunk
  Integrity: SHA-256 per chunk + HMAC on manifest
```

---

## 7. Android Clean Architecture

```
com.eyelink/
├── core/
│   ├── network/       # OkHttp, TLS config
│   ├── grpc/          # gRPC stubs, interceptors
│   ├── webrtc/        # PeerConnection factory, tracks
│   └── storage/       # Room DB, DataStore, Keystore
│
├── domain/
│   ├── model/         # Pure Kotlin data classes
│   ├── repository/    # Interfaces only
│   └── usecase/       # Single-responsibility use cases
│
├── data/
│   ├── repository/    # Implementations
│   ├── remote/        # gRPC data sources
│   └── local/         # Room DAOs, entities
│
├── features/          # Feature modules (Compose UI + ViewModel)
│   ├── pairing/
│   ├── streaming/
│   ├── remotecontrol/
│   ├── filetransfer/
│   └── settings/
│
└── services/
    ├── ScreenCaptureService   # Foreground, MediaProjection
    └── ConnectionService      # gRPC + WebRTC lifecycle
```

---

## 8. Windows MVVM Architecture

```
EyeLink.Desktop/
├── Core/
│   ├── Network/       # TLS, mDNS client
│   ├── Grpc/          # Channel factory, interceptors
│   └── WebRTC/        # SIPSorcery peer connection
│
├── Models/            # Data records (immutable)
├── Services/          # Business logic, no UI dependency
│   ├── PairingService
│   ├── StreamingService
│   ├── RemoteControlService
│   └── FileTransferService
│
├── ViewModels/        # CommunityToolkit.Mvvm ObservableObject
│   ├── MainViewModel
│   ├── DeviceListViewModel
│   ├── StreamViewModel
│   └── FileTransferViewModel
│
├── Views/             # XAML, zero code-behind logic
│   ├── MainWindow.xaml
│   ├── DeviceListView.xaml
│   ├── StreamView.xaml
│   └── FileTransferView.xaml
│
└── Tests/             # xUnit test projects
```
