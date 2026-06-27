# TASKS.md — EyeDispLink

> Cập nhật: 2026-06-25 | Trạng thái: Phase 1 COMPLETE

---

## PHASE 1 — Foundation

### Project Structure
- [✔] Tạo thư mục project
- [✔] PROJECT.md
- [✔] ARCHITECTURE.md
- [✔] ROADMAP.md
- [✔] TASKS.md
- [✔] MEMORY.md
- [✔] DECISIONS.md (8 ADRs)
- [✔] BUGS.md (5 pre-documented gotchas)
- [✔] TEST_PLAN.md (40+ test cases)
- [✔] AGENT_RULES.md
- [✔] README.md

### Shared Protocol
- [✔] shared/proto/eyelink.proto (PairingService, StreamingService, ControlService, FileTransferService, SystemService)

### Android Skeleton
- [✔] app/build.gradle.kts (all dependencies)
- [✔] gradle/libs.versions.toml (version catalog)
- [✔] settings.gradle.kts
- [✔] AndroidManifest.xml (all permissions + services + providers)
- [✔] EyeLinkApplication.kt (Hilt @HiltAndroidApp)
- [✔] di/AppModule.kt (DatabaseModule, NetworkModule, RepositoryModule)
- [✔] di/DataStoreModule.kt
- [✔] presentation/MainActivity.kt + NavGraph
- [✔] presentation/theme/Theme.kt

### Android Domain Layer
- [✔] domain/model/Models.kt (Device, ConnectionState, FileTransfer, Result, AppError)
- [✔] domain/repository/Repositories.kt (interfaces)
- [✔] domain/usecase/UseCases.kt

### Android Data Layer
- [✔] data/local/Database.kt (Room: DeviceEntity, FileTransferEntity, DAOs, EyeLinkDatabase)
- [✔] data/repository/Repositories.kt (DeviceRepositoryImpl, FileTransferRepositoryImpl, SettingsRepositoryImpl)

### Android Core Layer
- [✔] core/crypto/CryptoManager.kt (ECDH P-256, AES-256-GCM, HKDF, PIN, SHA-256)
- [✔] core/grpc/GrpcChannelFactory.kt
- [✔] core/grpc/GrpcInterceptors.kt (SessionToken, Logging)
- [✔] core/network/MdnsDiscovery.kt (MdnsDiscovery + MdnsAdvertiser)
- [✔] core/webrtc/ScreenCaptureSession.kt (WebRTC PeerConnection, H.264, ICE buffer)

### Android Services
- [✔] services/ScreenCaptureService.kt (Foreground, MediaProjection, Android 14+ compat)
- [✔] services/ConnectionService.kt (gRPC lifecycle, heartbeat, auto-reconnect, WebRTC signaling)

### Android Features
- [✔] features/pairing/PairingViewModel.kt + PairingScreen.kt
- [✔] features/streaming/StreamingScreen.kt + StreamingViewModel
- [✔] features/filetransfer/FileTransferScreen.kt + FileTransferViewModel
- [✔] features/settings/SettingsScreen.kt + SettingsViewModel
- [✔] features/remotecontrol/EyeLinkAccessibilityService.kt

### Android Resources
- [✔] res/xml/accessibility_service_config.xml
- [✔] res/xml/file_paths.xml
- [✔] res/values/strings.xml

### Android Tests
- [✔] test/UnitTests.kt (CryptoManager, Models, UseCases)

---

## PHASE 2 — File Transfer (gRPC server side needed)

- [ ] Android: gRPC server stub (receive UploadFile from Windows)
- [ ] Android: file chunk receive + decrypt + verify + save to Downloads
- [ ] Windows: FileTransfer E2E test 100MB LAN
- [ ] Resume transfer E2E test

---

## PHASE 3 — Screen Streaming (signaling server)

- [✔] Android: ScreenCaptureSession WebRTC client
- [✔] Android: ScreenCaptureService foreground
- [✔] Windows: StreamingService (SIPSorcery)
- [ ] Android: gRPC signaling server (ReceiveSDP endpoint)
- [ ] E2E: SDP offer/answer flow test on real device
- [ ] ABR: REMB bandwidth estimation integration

---

## PHASE 4 — Remote Control (Android gRPC server)

- [✔] Android: AccessibilityService (gestures, keys, system actions)
- [✔] Windows: RemoteControlService (WPF input → gRPC stream)
- [ ] Android: gRPC server ControlStream endpoint
- [ ] E2E: tap/swipe test on real device

---

## PHASE 5 — Internet

- [ ] STUN server config (both sides)
- [ ] TURN server config + credentials
- [ ] NAT traversal test

---

## PHASE 6 — Security Hardening

- [ ] TLS 1.3 mutual auth gRPC (cert generation)
- [ ] Certificate pinning Android + Windows
- [ ] Input validation all gRPC handlers
- [ ] Rate limiting control events
- [ ] Audit log

---

## PHASE 7 — Performance

- [ ] H.265 encoder detection
- [ ] Frame skip adaptive
- [ ] Memory pool VideoFrame
- [ ] Battery profiling

---

## PHASE 8 — Release

- [ ] Android R8 ProGuard rules
- [ ] Android release signing
- [ ] Windows MSIX package
- [ ] Full TEST_PLAN.md regression
- [ ] Version 1.0.0-release tag

---

## FIXED THIS SESSION

- [✔] Android: gRPC Server (EyeLinkGrpcServer.kt + GrpcServerModule.kt)
- [✔] Android: proto grpcKotlin version key fix
- [✔] Windows: NavigateCommand + OnNavigationRequested in MainViewModel
- [✔] Windows: App.xaml.cs expose Services property + register pages
- [✔] Windows: SettingsViewModel.cs split to standalone file
- [✔] Android: proguard-rules.pro, themes.xml, colors.xml, data_extraction_rules.xml
- [✔] Windows: AppStyles.xaml, ValueConverters.cs

## REMAINING (Next session)

- [ ] ConnectionService: inject SettingsRepository (for device name in mDNS advertise)
- [ ] Android drawables: ic_screen_share, ic_link, ic_stop (vector XML)
- [ ] Android: ./gradlew generateProto + lint check
- [ ] Windows: dotnet build EyeDispLink.sln --configuration Release
- [ ] Phase 2 E2E: send 100MB file Android ↔ Windows LAN
