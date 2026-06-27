# BUGS.md — EyeDispLink

> Lưu toàn bộ bug đã gặp, nguyên nhân gốc rễ, và cách xử lý.

---

## Template

```
### BUG-XXX: [Tiêu đề ngắn gọn]

**Ngày:** YYYY-MM-DD
**Phase:** [Phase nào]
**Mức độ:** Critical / High / Medium / Low
**Trạng thái:** Open / Fixed / Won't Fix

**Triệu chứng:**
[Mô tả chính xác điều gì xảy ra]

**Nguyên nhân gốc rễ:**
[Root cause, không đoán]

**Giải pháp:**
[Code fix cụ thể]

**Bài học:**
[Ghi nhớ để tránh lặp lại]
```

---

## Known Gotchas (Pre-documented)

### BUG-001: Android 14+ FOREGROUND_SERVICE_MEDIA_PROJECTION

**Ngày:** 2026-06-24 (pre-documented)  
**Phase:** Phase 1 / Phase 3  
**Mức độ:** Critical  
**Trạng thái:** Pre-mitigated

**Triệu chứng:**  
`startForeground()` crash với `MissingForegroundServiceTypeException` trên Android 14+.

**Nguyên nhân gốc rễ:**  
Android 14 (API 34) yêu cầu khai báo `android:foregroundServiceType` trong manifest và truyền vào `startForeground(id, notification, type)`.

**Giải pháp:**
```xml
<!-- AndroidManifest.xml -->
<service
    android:name=".services.ScreenCaptureService"
    android:foregroundServiceType="mediaProjection"
    android:exported="false" />
```
```kotlin
// ScreenCaptureService.kt
startForeground(
    NOTIFICATION_ID,
    notification,
    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
)
```

**Bài học:**  
Luôn set foregroundServiceType cả manifest lẫn code cho Android 14+.

---

### BUG-002: gRPC .NET maxReceiveMessageSize

**Ngày:** 2026-06-24 (pre-documented)  
**Phase:** Phase 2  
**Mức độ:** High  
**Trạng thái:** Pre-mitigated

**Triệu chứng:**  
`StatusCode.ResourceExhausted: Received message exceeds the maximum configured message size` khi nhận file chunk > 4MB.

**Nguyên nhân gốc rễ:**  
gRPC .NET default `MaxReceiveMessageSize` = 4MB.

**Giải pháp:**
```csharp
// GrpcChannelFactory.cs
var channel = GrpcChannel.ForAddress(address, new GrpcChannelOptions
{
    MaxReceiveMessageSize = 16 * 1024 * 1024, // 16MB
    MaxSendMessageSize = 16 * 1024 * 1024
});
```

**Bài học:**  
File chunk size = 1MB, limit = 16MB để có buffer.

---

### BUG-003: WebRTC ICE candidate race condition

**Ngày:** 2026-06-24 (pre-documented)  
**Phase:** Phase 3  
**Mức độ:** High  
**Trạng thái:** Pre-mitigated

**Triệu chứng:**  
Connection fail ngẫu nhiên, ICE candidates gửi trước khi remote SDP được set.

**Nguyên nhân gốc rễ:**  
`addIceCandidate()` phải được gọi sau `setRemoteDescription()`. Nếu gọi trước → silent fail hoặc exception.

**Giải pháp:**  
Buffer ICE candidates nhận được trước khi SDP exchange xong:
```kotlin
// Android
private val pendingIceCandidates = mutableListOf<IceCandidate>()
private var remoteDescSet = false

fun onIceCandidateReceived(candidate: IceCandidate) {
    if (remoteDescSet) {
        peerConnection.addIceCandidate(candidate)
    } else {
        pendingIceCandidates.add(candidate)
    }
}

fun onRemoteDescriptionSet() {
    remoteDescSet = true
    pendingIceCandidates.forEach { peerConnection.addIceCandidate(it) }
    pendingIceCandidates.clear()
}
```

**Bài học:**  
Always buffer ICE candidates until remote SDP is applied.

---

### BUG-004: Android MediaProjection Token Single-Use

**Ngày:** 2026-06-24 (pre-documented)  
**Phase:** Phase 3  
**Mức độ:** High  
**Trạng thái:** Pre-mitigated

**Triệu chứng:**  
Sau khi stop và restart streaming, MediaProjection crash hoặc không capture được.

**Nguyên nhân gốc rễ:**  
`MediaProjection` intent từ `onActivityResult` chỉ dùng được **một lần**. Sau khi `stop()`, token bị invalidate.

**Giải pháp:**  
Mỗi lần cần restart streaming → phải request lại `startActivityForResult` với `MediaProjectionManager.createScreenCaptureIntent()`.

**Bài học:**  
Không cache MediaProjection token. Thiết kế flow restart phải launch activity lại.

---

### BUG-005: Windows D3DImage thread affinity

**Ngày:** 2026-06-24 (pre-documented)  
**Phase:** Phase 3  
**Mức độ:** Medium  
**Trạng thái:** Pre-mitigated

**Triệu chứng:**  
`InvalidOperationException: The calling thread cannot access this object` khi update D3DImage từ WebRTC callback thread.

**Nguyên nhân gốc rễ:**  
WPF D3DImage phải được update trên UI thread (Dispatcher).

**Giải pháp:**
```csharp
Application.Current.Dispatcher.InvokeAsync(() =>
{
    _d3dImage.Lock();
    // update texture
    _d3dImage.AddDirtyRect(new Int32Rect(0, 0, width, height));
    _d3dImage.Unlock();
}, DispatcherPriority.Render);
```

**Bài học:**  
WebRTC callbacks đến trên thread pool → luôn marshal sang UI thread cho WPF operations.

---

### BUG-006: grpc-kotlin version catalog key mismatch

**Ngày:** 2026-06-25  
**Phase:** Phase 1  
**Mức độ:** High  
**Trạng thái:** Pre-mitigated

**Triệu chứng:**  
`Unresolved reference: grpcKotlin` trong app/build.gradle.kts.

**Nguyên nhân gốc rễ:**  
Version catalog key `grpc-kotlin` được truy cập qua `libs.versions.grpcKotlin` (camelCase auto-conversion). Tuy nhiên trong protobuf plugin config dùng string interpolation trực tiếp: `${libs.versions.grpcKotlin.get()}` có thể fail nếu key không match.

**Giải pháp:**  
Đảm bảo trong `libs.versions.toml`:
```toml
[versions]
grpc-kotlin = "1.4.1"   # key là grpc-kotlin
```
Và trong build.gradle.kts dùng:
```kotlin
artifact = "io.grpc:protoc-gen-grpc-kotlin:${libs.versions.grpcKotlin.get()}:jdk8@jar"
```
Gradle auto-converts `grpc-kotlin` → `grpcKotlin` accessor. Nếu vẫn fail, hardcode version string.

---

### BUG-007: Android gRPC Server port conflict

**Ngày:** 2026-06-25  
**Phase:** Phase 1 / Phase 3  
**Mức độ:** Medium  
**Trạng thái:** Open

**Triệu chứng:**  
`BindException: Address already in use` nếu ConnectionService restart khi port 50051 chưa released.

**Nguyên nhân gốc rễ:**  
gRPC ServerBuilder bind port — nếu service bị kill và restart nhanh, OS chưa release port.

**Giải pháp:**  
```kotlin
server = ServerBuilder.forPort(port)
    .addService(eyeLinkServiceImpl)
    .build()
    
// Trong onDestroy:
server?.shutdown()
server?.awaitTermination(5, TimeUnit.SECONDS)
// Nếu không terminate: server?.shutdownNow()
```
Thêm retry logic với 3 attempts nếu bind fail.

---

### BUG-008: Windows App.Services not exposed

**Ngày:** 2026-06-25  
**Phase:** Phase 1  
**Mức độ:** Medium  
**Trạng thái:** Open — cần fix session tiếp theo

**Triệu chứng:**  
`StreamPage.xaml.cs` gọi `(Application.Current as App)?.Services` nhưng `App` class không expose `Services` property.

**Giải pháp:**  
Thêm vào App.xaml.cs:
```csharp
public IServiceProvider? Services { get; private set; }

protected override void OnStartup(StartupEventArgs e)
{
    var services = new ServiceCollection();
    ConfigureServices(services);
    _serviceProvider = services.BuildServiceProvider();
    Services = _serviceProvider;  // Expose
    ...
}
```
