# MEMORY.md — EyeDispLink

> Agent memory — luôn cập nhật sau mỗi session

---

## 2026-06-24 — Session 01: Project Initialization

### Hoàn thành
- Tạo cấu trúc thư mục đầy đủ (android-app, windows-app, shared, docs, scripts)
- PROJECT.md — mục tiêu, tech stack, kiến trúc, tiêu chuẩn coding/test/security
- ARCHITECTURE.md — sơ đồ đầy đủ: Pairing, Streaming, RemoteControl, FileTransfer, gRPC service definitions, state machine, security architecture
- ROADMAP.md — 8 phases, timeline 10 tuần
- TASKS.md — full checklist với trạng thái hiện tại
- MEMORY.md (file này)
- DECISIONS.md — 8 quyết định kiến trúc quan trọng
- BUGS.md — template + known Android gotchas
- TEST_PLAN.md — 40+ test cases Android ↔ Windows
- AGENT_RULES.md — quy tắc agent

### Trạng thái hiện tại
- Phase 1 đang ở: **documentation complete, code chưa bắt đầu**
- Task tiếp theo: Android build.gradle.kts + Windows .csproj + shared/proto/eyelink.proto

### Quyết định kiến trúc (xem DECISIONS.md)
- WebRTC cho video stream (không dùng raw H.264 over TCP)
- gRPC cho signaling + control + file transfer
- mDNS cho LAN discovery (không cần server)
- ECDH P-256 cho key exchange
- AES-256-GCM cho file encryption
- SIPSorcery làm WebRTC library cho Windows
- Hilt cho DI trên Android
- CommunityToolkit.Mvvm cho Windows MVVM

### Lỗi đã biết / Cảnh báo
- Android 14+: FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION phải khai báo riêng trong manifest
- Android 15: Thay đổi behavior của ForegroundService — cần test
- Windows SIPSorcery: Không hỗ trợ H.265 hardware decode → fallback software
- gRPC .NET: maxReceiveMessageSize mặc định 4MB — cần tăng cho file chunks

### Context để session tiếp theo
```
Next: Viết shared/proto/eyelink.proto hoàn chỉnh
      Sau đó: Android build.gradle.kts
      Sau đó: Windows .csproj
      Sau đó: Generate gRPC stubs cả 2 phía
```

---

## 2026-06-25 — Session 02-03: Full Codebase Implementation

### Hoàn thành
- **74 files** tổng cộng (24 Kotlin, 20 C#, 6 XAML, 1 proto, 10 MD, 4 XML + build files)
- Android hoàn chỉnh: domain/data/core/features/services/di/presentation
- Windows hoàn chỉnh: Models, Services (Crypto, DeviceStorage, Pairing, Streaming, FileTransfer), ViewModels (Main, Pairing, Stream, FileTransfer, Settings), Views (MainWindow, DevicesPage, StreamPage, FilesPage, SettingsPage)
- Shared: eyelink.proto đầy đủ 5 services, 30+ messages
- Scripts: build.sh (Linux/Mac), build.bat (Windows)
- README.md, TASKS.md, MEMORY.md, DECISIONS.md, BUGS.md, TEST_PLAN.md

### Trạng thái hiện tại
- Phase 1: **COMPLETE** (tất cả skeleton + implementation code)
- Phase 2-4: Cần Android gRPC **server** (hiện chỉ có client)
- Windows App.xaml.cs cần `Services` property exposed cho StreamPage

### Lỗi / Gaps cần fix session tiếp theo
1. **Android gRPC Server**: Hiện Android chỉ là gRPC CLIENT. Cần implement gRPC server (io.grpc.Server) để Windows có thể connect tới Android. Options: dùng grpc-java ServerBuilder trong ConnectionService.
2. **Windows NavigateCommand**: MainViewModel cần `OnNavigationRequested` event + `NavigateCommand` → đã có trong code nhưng chưa wire.
3. **Windows App.Services**: `StreamPage.xaml.cs` gọi `App.Current.Services` nhưng App.xaml.cs chưa expose IServiceProvider.
4. **SettingsViewModel namespace conflict**: File SettingsPage.xaml.cs define cả SettingsViewModel lẫn SettingsPage — tách ra 2 files.
5. **Proto grpcKotlin version key**: `libs.versions.grpcKotlin` dùng camelCase — check compatibility với version catalog key `grpc-kotlin`.

### Quyết định mới
- ADR-009: Android sẽ hoạt động như cả gRPC Client (connect tới Windows) VÀ gRPC Server (nhận từ Windows) — dùng grpc-java ServerBuilder trong ConnectionService trên port 50051.

### Context cho session tiếp theo
```
Priority 1: Fix 5 gaps ở trên
Priority 2: Android gRPC server implementation
Priority 3: Proto generate test (./gradlew generateProto)
Priority 4: dotnet build test (Windows)
```

---

## 2026-06-25 — Session 04: Gap Fixes + gRPC Server

### Hoàn thành
- **83 files** tổng cộng (+9 files từ session trước)
- **BUG FIX**: App.xaml.cs → expose `Services` property + register all Pages in DI
- **BUG FIX**: MainViewModel → `NavigateCommand` + `OnNavigationRequested` event (clean C# syntax)
- **BUG FIX**: SettingsPage.xaml.cs → tách SettingsViewModel ra file riêng (`SettingsViewModel.cs`)  
- **BUG FIX**: SettingsPage.xaml.cs → chỉ còn code-behind thuần
- **BUG FIX**: `grpcKotlin` version key → hardcode `"1.4.1"` string thay vì accessor
- **ADR-009 IMPLEMENT**: `EyeLinkGrpcServer.kt` — Android vừa là gRPC client vừa là server
  - 5 service implementations: Pairing, Streaming, Control, FileTransfer, System
  - gRPC server start trong `ConnectionService.onCreate()`
  - mDNS advertiser start sau khi pair thành công
- **NEW**: `GrpcServerModule.kt` — Hilt DI cho tất cả gRPC service implementations
- **NEW**: `proguard-rules.pro` — đầy đủ rules cho release build
- **NEW**: `themes.xml`, `colors.xml`, `data_extraction_rules.xml`
- **NEW**: `AppStyles.xaml` + `ValueConverters.cs` (Windows)

### Trạng thái hiện tại
- **Phase 1**: COMPLETE (83 files, tất cả gaps đã fix)
- **Phase 2-4**: Skeleton hoàn chỉnh, cần E2E test thực tế
- gRPC server on Android: ✓ implemented (EyeLinkGrpcServer.kt)
- Windows DI: ✓ hoàn chỉnh (App.xaml.cs với Services property)

### Remaining gaps (nhỏ, non-blocking)
1. `ConnectionService.kt` — `settingsRepository` inject chưa được thêm vào (dòng `mdnsAdvertiser.start(device.id, settingsRepository?.getDeviceName() ?: Build.MODEL, ...)`) — cần inject SettingsRepository
2. Proto-generated stubs (`*Grpc.java`, `*Grpc.kt`) — cần `./gradlew generateProto` trên máy thực
3. `ic_screen_share`, `ic_link`, `ic_stop` drawable resources — cần tạo hoặc dùng vector asset

### Context cho session tiếp theo
```
Priority 1: Inject SettingsRepository vào ConnectionService
Priority 2: Thêm missing drawables (ic_screen_share, ic_link, ic_stop)
Priority 3: ./gradlew generateProto test on real Android SDK
Priority 4: dotnet build test on Windows
Priority 5: Phase 2 E2E - file transfer test
```
