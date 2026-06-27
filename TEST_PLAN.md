# TEST_PLAN.md — EyeDispLink

> Version: 1.0.0 | 2026-06-24

---

## 1. LAN Discovery Tests

| ID | Test Case | Input | Expected | Priority |
|---|---|---|---|---|
| T-LD-01 | Android advertise mDNS | App start, WiFi on | `_eyelink._tcp.local.` visible on network | P0 |
| T-LD-02 | Windows discover device | Android advertising | Device appears in list ≤ 2s | P0 |
| T-LD-03 | Multiple devices | 3 Android devices | All 3 shown, distinct | P0 |
| T-LD-04 | Device offline detection | Android app killed | Device removed from list ≤ 10s | P1 |
| T-LD-05 | mDNS blocked router | Router blocks multicast | Manual IP fallback works | P1 |
| T-LD-06 | Manual IP connect | Enter 192.168.1.x | gRPC connects successfully | P0 |

---

## 2. Pairing Tests

| ID | Test Case | Input | Expected | Priority |
|---|---|---|---|---|
| T-PR-01 | First-time pair | Initiate from Windows | PIN shown on Android, input on Windows | P0 |
| T-PR-02 | Correct PIN | Enter valid 6-digit PIN | Paired successfully, token stored both sides | P0 |
| T-PR-03 | Wrong PIN | Enter incorrect PIN | Rejected, retry allowed (max 3) | P0 |
| T-PR-04 | PIN timeout | Wait > 60s | PIN expired, must regenerate | P1 |
| T-PR-05 | Already paired reconnect | Reopen app | Auto-connect, no PIN required | P0 |
| T-PR-06 | Revoke pairing | Remove device Windows | Android rejects further connections | P1 |
| T-PR-07 | ECDH key exchange | Wireshark capture | No plaintext key visible on wire | P0 |
| T-PR-08 | QR code pairing | Scan QR from Windows | Auto-fill PIN, pair success | P2 |

---

## 3. File Transfer Tests

| ID | Test Case | Input | Expected | Priority |
|---|---|---|---|---|
| T-FT-01 | Small file A→W | 1KB .txt | Received identical, SHA-256 match | P0 |
| T-FT-02 | Medium file A→W | 10MB .mp4 | Received identical, < 5s on LAN | P0 |
| T-FT-03 | Large file A→W | 500MB .zip | Received identical, progress shown | P0 |
| T-FT-04 | Small file W→A | 1KB .txt | Received on Android Downloads/ | P0 |
| T-FT-05 | Large file W→A | 500MB | Received identical | P0 |
| T-FT-06 | Resume transfer | Kill app mid-transfer, restart | Resumes from last chunk, no re-send | P1 |
| T-FT-07 | Concurrent transfers | 3 files simultaneously | All complete, no corruption | P1 |
| T-FT-08 | Encrypted on wire | Wireshark during transfer | Payload unreadable, AES-GCM overhead only | P0 |
| T-FT-09 | Disk full Android | Android storage full | Clear error message, no crash | P1 |
| T-FT-10 | SHA-256 tamper | Corrupt 1 byte mid-transfer | Chunk rejected, transfer failed gracefully | P0 |
| T-FT-11 | Drag & drop Windows | Drop file onto app | Transfer starts immediately | P2 |

---

## 4. Screen Streaming Tests

| ID | Test Case | Input | Expected | Priority |
|---|---|---|---|---|
| T-SS-01 | Start stream | Tap "Start" Android | Screen visible on Windows ≤ 3s | P0 |
| T-SS-02 | Stream quality LAN | 1080p device, gigabit LAN | 1080p30 stable, latency < 100ms | P0 |
| T-SS-03 | Stream quality WiFi | 5GHz WiFi | 1080p30 stable, latency < 150ms | P0 |
| T-SS-04 | Adaptive bitrate | Throttle bandwidth to 1Mbps | Auto-downscale, no freeze | P1 |
| T-SS-05 | Stream rotation | Rotate Android device | Windows view rotates ≤ 500ms | P1 |
| T-SS-06 | Stop/restart stream | Stop then start again | New stream starts correctly | P0 |
| T-SS-07 | Background service | Press Home on Android | Stream continues | P0 |
| T-SS-08 | Notification control | Pull down notification | Stop button works | P1 |
| T-SS-09 | High-motion content | Play 60fps video on Android | Viewer smooth, no macro-blocking | P1 |
| T-SS-10 | Memory leak | Stream 30 min | RAM stable, no monotonic increase | P1 |
| T-SS-11 | CPU usage | Stream 10 min | CPU < 30% Android, < 15% Windows | P2 |
| T-SS-12 | Battery drain | Stream 1 hour | < 20% battery drain | P2 |

---

## 5. Remote Control Tests

| ID | Test Case | Input | Expected | Priority |
|---|---|---|---|---|
| T-RC-01 | Tap | Click on Windows viewer | Correct element tapped on Android | P0 |
| T-RC-02 | Swipe | Drag mouse on Windows viewer | Swipe gesture on Android | P0 |
| T-RC-03 | Scroll | Mouse wheel on Windows | Scroll on Android | P0 |
| T-RC-04 | Text input | Type on Windows keyboard | Text appears in Android focused field | P0 |
| T-RC-05 | Back button | Press Backspace/Esc | Android Back action | P0 |
| T-RC-06 | Home button | Win key or Home hotkey | Android Home action | P1 |
| T-RC-07 | Pinch-to-zoom | Ctrl+scroll on Windows | Pinch gesture on Android | P1 |
| T-RC-08 | Long press | Right-click on Windows | Long press on Android | P1 |
| T-RC-09 | Coordinate accuracy | Tap specific pixel | Tapped element matches ± 5px | P0 |
| T-RC-10 | Control latency LAN | Measure tap→response | < 30ms | P0 |
| T-RC-11 | Rapid input | Type 100 chars fast | No dropped characters | P1 |
| T-RC-12 | Edge of screen | Click corner pixels | Correctly mapped, no out-of-bounds | P1 |

---

## 6. Connection Management Tests

| ID | Test Case | Input | Expected | Priority |
|---|---|---|---|---|
| T-CM-01 | Auto-reconnect | Kill WiFi for 5s, restore | Reconnects automatically ≤ 10s | P0 |
| T-CM-02 | Max reconnect attempts | Keep WiFi off | After 5 attempts, UI shows "Disconnected" | P1 |
| T-CM-03 | Switch network | From WiFi to hotspot | Reconnect with new IP | P1 |
| T-CM-04 | Heartbeat timeout | Block port 50051 silently | Detected within 10s keepalive | P0 |
| T-CM-05 | Multi-device | 2 Windows connect same Android | Rejected or managed session | P1 |
| T-CM-06 | App crash recovery | Force-stop Android app | Service restarts, reconnect | P1 |

---

## 7. Security Tests

| ID | Test Case | Input | Expected | Priority |
|---|---|---|---|---|
| T-SC-01 | Unpaired connection | Connect without pairing | Rejected with AUTH_DENIED | P0 |
| T-SC-02 | TLS enforcement | Downgrade to HTTP/plain | Connection refused | P0 |
| T-SC-03 | Replay attack | Replay session token | Rejected (timestamp validation) | P0 |
| T-SC-04 | File content encryption | Inspect packet dump | AES-GCM ciphertext only | P0 |
| T-SC-05 | DTLS WebRTC | Inspect WebRTC traffic | SRTP encrypted | P0 |
| T-SC-06 | PIN brute force | 10 wrong PINs | Account locked / exponential backoff | P1 |
| T-SC-07 | Man-in-the-middle | ARP spoof on LAN | Cert mismatch, connection refused | P1 |

---

## 8. Performance Benchmarks

| Metric | Target | Measurement Method |
|---|---|---|
| Stream start latency | < 3s | Time from tap to first frame |
| Video latency (LAN) | < 100ms | Display video timestamp comparison |
| Control latency (LAN) | < 30ms | Tap-to-visual-feedback timer |
| File throughput (LAN) | > 80 Mbps | Transfer 1GB, measure time |
| Android RAM (streaming) | < 200MB | Android Profiler |
| Windows RAM (viewing) | < 300MB | Task Manager |
| Android CPU (streaming) | < 30% | Android Profiler |
| Battery drain per hour | < 15% | Settings battery stats |

---

## 9. Test Execution Environment

### Setup
```
Android:  Pixel 7 (API 34) + Samsung Galaxy A52 (API 31)
Windows:  Windows 11 22H2, .NET 9 Runtime
Network:  LAN: Gigabit Ethernet; WiFi: 802.11ax (WiFi 6)
Tools:    Wireshark, Android Profiler, Windows Performance Monitor
```

### Automation
- Unit tests: `./gradlew test` (Android) + `dotnet test` (Windows)
- E2E: Manual per test case above (Phase 1–8 target)
- Future: Espresso + UI Automation for regression suite

---

## 10. Pass/Fail Criteria

**Release blocker (must pass):** All P0 tests  
**Release target (should pass):** All P0 + P1 tests  
**Nice to have:** P2 tests
