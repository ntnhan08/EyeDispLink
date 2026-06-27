# DECISIONS.md — EyeDispLink

> Lưu toàn bộ quyết định kiến trúc quan trọng + lý do.

---

## ADR-001: WebRTC cho Screen Streaming

**Ngày:** 2026-06-24  
**Trạng thái:** Accepted

**Quyết định:**  
Dùng WebRTC (DTLS-SRTP) để stream video màn hình thay vì raw socket hoặc RTSP.

**Lý do:**
- WebRTC có built-in congestion control (REMB/TWCC) → adaptive bitrate tự động
- DTLS-SRTP encryption built-in, không cần implement thêm
- Xử lý NAT traversal qua ICE/STUN/TURN — sẵn sàng cho Phase 5 (Internet)
- Latency thấp hơn RTSP đáng kể trên LAN kém

**Tradeoff:**
- SIPSorcery (Windows) không mature như native webrtc, cần test kỹ
- libwebrtc Android build lớn (~30MB)

**Thay thế đã loại:**
- Raw H.264 over TCP: Không có congestion control, NAT traversal phức tạp
- RTSP: Latency cao, không encrypt by default
- RTP over UDP: Cần implement reliability + congestion control tự

---

## ADR-002: gRPC cho Signaling, Control, File Transfer

**Ngày:** 2026-06-24  
**Trạng thái:** Accepted

**Quyết định:**  
Tất cả non-video communication dùng gRPC over TLS 1.3.

**Lý do:**
- Strongly-typed via Protocol Buffers → shared schema Android + Windows
- Bidirectional streaming cho control events (low overhead)
- HTTP/2 multiplexing → một connection cho nhiều streams
- TLS built-in cho transport security
- Code generation tự động cho cả Kotlin và C#

**Tradeoff:**
- Overhead hơn raw WebSocket cho single-message
- gRPC-kotlin cần coroutines integration cẩn thận

**Thay thế đã loại:**
- REST/HTTP: Không hỗ trợ tốt bidirectional streaming
- WebSocket + JSON: Không strongly-typed, kém performance
- MQTT: Overkill, thêm broker dependency

---

## ADR-003: mDNS cho LAN Discovery

**Ngày:** 2026-06-24  
**Trạng thái:** Accepted

**Quyết định:**  
Dùng mDNS (Multicast DNS, RFC 6762) để auto-discover Android device trên LAN.

**Lý do:**
- Zero-configuration: không cần server, không cần biết IP
- Native Android support (NsdManager)
- Standard protocol, Windows support qua thư viện
- Service type `_eyelink._tcp.local.` → unique namespace

**Tradeoff:**
- Một số router chặn multicast → cần manual IP fallback
- IPv6 multicast khác IPv4 → cần test cả hai

**Thay thế đã loại:**
- Broadcast UDP: Không reliable, bị chặn nhiều hơn
- QR code only: Cần camera, không tự động
- Central discovery server: Thêm dependency, không offline

---

## ADR-004: ECDH P-256 cho Key Exchange

**Ngày:** 2026-06-24  
**Trạng thái:** Accepted

**Quyết định:**  
Dùng ECDH Elliptic Curve Diffie-Hellman (P-256/secp256r1) cho initial key exchange khi pairing.

**Lý do:**
- Smaller key size vs RSA với security tương đương (256-bit EC ≈ 3072-bit RSA)
- Native support trên Android (JCA) và Windows (ECDiffieHellman)
- Perfect Forward Secrecy: session key mới mỗi lần pair
- NIST P-256 được FIPS 186-4 approve

**Thay thế đã loại:**
- RSA 2048: Key lớn hơn, chậm hơn, không PFS
- X25519: Tốt hơn nhưng Android API < 33 thiếu native support

---

## ADR-005: AES-256-GCM cho File Chunk Encryption

**Ngày:** 2026-06-24  
**Trạng thái:** Accepted

**Quyết định:**  
Mã hóa từng file chunk bằng AES-256-GCM với IV ngẫu nhiên 12 byte per chunk.

**Lý do:**
- GCM mode cung cấp cả confidentiality + integrity (AEAD)
- Hardware acceleration trên Android (ARMv8 AES instruction) và Windows (AES-NI)
- IV per-chunk tránh IV reuse attack
- File key = HKDF(session_key, file_id) → isolate per file

**Thay thế đã loại:**
- AES-CBC: Không có integrity check, cần HMAC riêng
- ChaCha20-Poly1305: Tốt hơn trên non-AES-NI hardware nhưng ít support hơn

---

## ADR-006: SIPSorcery cho Windows WebRTC

**Ngày:** 2026-06-24  
**Trạng thái:** Accepted (với rủi ro)

**Quyết định:**  
Dùng SIPSorcery (open source, pure C#) cho WebRTC stack trên Windows.

**Lý do:**
- Pure .NET → không cần native DLL, dễ deploy
- .NET 9 compatible
- Maintained (active GitHub)

**Rủi ro:**
- Không hỗ trợ H.265 hardware decode
- Chưa battle-tested cho high-bitrate streaming
- Có thể cần đóng góp fix nếu gặp bug

**Fallback:**
- Nếu SIPSorcery không đủ performance → xem xét WebRTC.Native (Chromium bindings)

---

## ADR-007: Hilt cho Android Dependency Injection

**Ngày:** 2026-06-24  
**Trạng thái:** Accepted

**Quyết định:**  
Dùng Hilt (Google) làm DI framework cho Android.

**Lý do:**
- Official Google recommendation cho Android
- Tích hợp tốt với ViewModel, WorkManager, Navigation
- Compile-time validation → phát hiện lỗi sớm

**Thay thế đã loại:**
- Koin: Runtime DI, chậm hơn, ít type-safe
- Dagger 2 thuần: Boilerplate nhiều hơn Hilt

---

## ADR-008: Room Database cho Android Persistent State

**Ngày:** 2026-06-24  
**Trạng thái:** Accepted

**Quyết định:**  
Dùng Room (Jetpack) để lưu: paired devices, transfer history, settings.

**Lý do:**
- Compile-time SQL verification
- Flow integration cho reactive queries
- Official Jetpack library, well-maintained

**Schema:**
```
DeviceEntity(id, name, address, publicKey, sessionToken, lastConnected)
TransferEntity(id, deviceId, fileName, size, status, chunksDone, sha256)
SettingsEntity(key, value)
```
