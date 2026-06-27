# ROADMAP.md — EyeDispLink

> Version: 1.0.0 | 2026-06-24

---

## Phase 1 — Foundation (Tuần 1-2)

### 1.1 Project Skeleton
- [ ] Android project setup (Kotlin, Compose, build.gradle.kts)
- [ ] Windows project setup (.NET 9, WPF, .csproj)
- [ ] Shared proto definitions
- [ ] CI script skeleton (build + test)

### 1.2 LAN Discovery
- [ ] Android: mDNS Responder (`_eyelink._tcp`)
- [ ] Windows: mDNS Discoverer (NsdManager equivalent)
- [ ] Manual IP input fallback

### 1.3 Device Pairing
- [ ] ECDH P-256 key exchange
- [ ] PIN generation + UI (Android)
- [ ] PIN input + verify (Windows)
- [ ] Session token generation
- [ ] Paired device storage (Room + Windows DPAPI)

---

## Phase 2 — File Transfer (Tuần 3)

- [ ] Proto: FileChunk, FileTransferResult, TransferStatusRequest
- [ ] Android: FileUploadService, FileDownloadService
- [ ] Windows: FileTransferService, progress UI
- [ ] AES-256-GCM chunk encryption
- [ ] SHA-256 chunk verification
- [ ] Resume transfer (QueryTransferStatus → skip received chunks)
- [ ] Drag & drop support (Windows)

---

## Phase 3 — Screen Streaming (Tuần 4-5)

- [ ] Android: MediaProjection setup + Foreground Service
- [ ] Android: MediaCodec H.264 hardware encoder
- [ ] Android: WebRTC PeerConnection + VideoTrack
- [ ] Windows: WebRTC PeerConnection (SIPSorcery)
- [ ] Windows: H.264 decode → D3DImage render
- [ ] gRPC signaling: SDP exchange + ICE candidate exchange
- [ ] Adaptive bitrate: REMB-based bandwidth estimation
- [ ] Frame rate control (30fps / 60fps modes)

---

## Phase 4 — Remote Control (Tuần 6)

- [ ] Proto: ControlEvent (Touch, Key, Scroll, Gesture)
- [ ] Windows: Mouse/keyboard capture → ControlEvent
- [ ] Android: AccessibilityService setup
- [ ] Android: GestureDescription injection (touch/scroll)
- [ ] Android: KeyEvent injection
- [ ] Coordinate normalization (viewport-relative float)
- [ ] Multi-touch simulation (pinch-to-zoom)

---

## Phase 5 — Internet Connection (Tuần 7)

- [ ] STUN server integration (ICE candidate gathering)
- [ ] TURN server fallback (relay)
- [ ] NAT traversal testing
- [ ] Connection quality indicator (RTT, packet loss)
- [ ] Internet relay option in Settings

---

## Phase 6 — Security Hardening (Tuần 8)

- [ ] TLS 1.3 mutual authentication (gRPC)
- [ ] Certificate pinning
- [ ] DTLS enforcement on WebRTC
- [ ] Input sanitization (all gRPC handlers)
- [ ] Rate limiting (control events, file chunks)
- [ ] Audit log (paired devices, session events)
- [ ] Anti-screenshot (FLAG_SECURE on sensitive screens)

---

## Phase 7 — Performance Optimization (Tuần 9)

- [ ] H.265/HEVC encoder fallback (if device supports)
- [ ] Frame skip on lag detection
- [ ] Memory pool for video frames
- [ ] gRPC keep-alive tuning
- [ ] Room DB query optimization
- [ ] Startup time < 2s (cold start)
- [ ] Battery usage profiling

---

## Phase 8 — Release Build (Tuần 10)

- [ ] Android: ProGuard / R8 rules
- [ ] Android: Release signing config
- [ ] Windows: Publish self-contained exe
- [ ] Windows: MSIX packaging
- [ ] End-to-end regression test (TEST_PLAN.md full suite)
- [ ] README.md final
- [ ] Version bump: 1.0.0-release

---

## Milestone Timeline

```
Week 1-2:  Phase 1 (Foundation)
Week 3:    Phase 2 (File Transfer)
Week 4-5:  Phase 3 (Streaming)
Week 6:    Phase 4 (Remote Control)
Week 7:    Phase 5 (Internet)
Week 8:    Phase 6 (Security)
Week 9:    Phase 7 (Performance)
Week 10:   Phase 8 (Release)
```
