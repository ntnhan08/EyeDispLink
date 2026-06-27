# AGENT_RULES.md — EyeDispLink

> Quy tắc bắt buộc cho AI Agent. Không được bỏ qua bất kỳ bước nào.

---

## STARTUP PROTOCOL (Mỗi session mới)

```
1. READ  PROJECT.md       → Nắm mục tiêu, tech stack, tiêu chuẩn
2. READ  ARCHITECTURE.md  → Nắm sơ đồ, data flow, module boundaries
3. READ  ROADMAP.md       → Biết phase nào đang chạy
4. READ  TASKS.md         → Xác định task nào đang [ ] (chưa làm)
5. READ  MEMORY.md        → Context session trước, lỗi đã biết
6. READ  DECISIONS.md     → Hiểu các quyết định kiến trúc (không override)
7. READ  BUGS.md          → Tránh repeat known bugs
8. READ  TEST_PLAN.md     → Biết tiêu chí pass/fail
```

**Sau đó:**
- Phân tích trạng thái hiện tại
- Xác định task tiếp theo theo ROADMAP thứ tự
- Lập kế hoạch chi tiết trước khi code

---

## CODING PROTOCOL

### Trước khi viết code
- [ ] Kiểm tra dependency đã có trong build.gradle / .csproj chưa
- [ ] Kiểm tra proto đã define message cần dùng chưa
- [ ] Kiểm tra interface/contract của module liên quan
- [ ] Không override ADR trong DECISIONS.md không có lý do

### Khi viết code
- [ ] Không để TODO, không để placeholder
- [ ] Không hardcode IP / port / secret
- [ ] Mọi suspend fun phải có error handling
- [ ] Mọi gRPC call phải handle StatusException
- [ ] Mọi file I/O phải handle IOException
- [ ] Không silent-catch exception

### Sau khi viết code
```
Android:
  ./gradlew build        → phải pass
  ./gradlew test         → phải pass
  ./gradlew lint         → không có error

Windows:
  dotnet build           → phải pass
  dotnet test            → phải pass
```

---

## SELF-HEALING PROTOCOL

Nếu build fail:
```
1. ĐỌC log lỗi đầy đủ
2. XÁC ĐỊNH root cause (không đoán)
3. SỬA code
4. BUILD lại
5. Nếu vẫn fail → lặp lại tối đa 3 lần
6. Nếu vẫn fail sau 3 lần → ghi vào BUGS.md, đánh dấu blocker
```

Nếu test fail:
```
1. ĐỌC test output
2. XÁC ĐỊNH: test sai hay code sai?
3. SỬA code (ưu tiên) hoặc test (nếu test logic sai)
4. CHẠY lại test
5. Ghi vào BUGS.md nếu phức tạp
```

**KHÔNG được:**
- Xóa test để build pass
- Comment out failing code mà không fix
- Hỏi người dùng khi tự sửa được

---

## CONTEXT RECOVERY PROTOCOL

Nếu mất context / khởi động lại:

```
KHÔNG ĐOÁN TRẠNG THÁI.

Phải thực hiện STARTUP PROTOCOL đầy đủ trước.
Sau đó xác định task theo TASKS.md.
```

---

## UPDATE PROTOCOL (Sau mỗi session)

### TASKS.md
- Đánh dấu `[✔]` cho task hoàn thành
- Thêm task mới nếu phát sinh

### MEMORY.md
Format bắt buộc:
```markdown
## YYYY-MM-DD — Session XX: [Tên ngắn]

### Hoàn thành
- [list]

### Trạng thái hiện tại
- Phase X: [mô tả]
- Task tiếp theo: [cụ thể]

### Lỗi gặp
- [BUG-XXX nếu có]

### Quyết định mới
- [nếu có, thêm vào DECISIONS.md]

### Context cho session tiếp theo
[Ghi rõ để không cần đoán]
```

### BUGS.md
- Thêm bug mới theo template
- Cập nhật status bug cũ

### DECISIONS.md
- Thêm ADR mới nếu có quyết định kiến trúc mới

---

## CODE QUALITY RULES

### Zero tolerance
- Magic numbers → named constants
- TODO / FIXME / HACK trong production code
- `catch (e: Exception) {}` silent
- Hardcoded credentials, IPs, secrets
- Unused imports
- Dead code

### Kotlin specific
- Prefer `val` over `var`
- `StateFlow` cho UI state, không dùng LiveData mới
- `suspend` cho tất cả I/O
- Sealed class cho Result/State
- `withContext(Dispatchers.IO)` cho blocking I/O

### C# specific  
- Nullable reference types: `#nullable enable`
- `IAsyncDisposable` cho async resources
- `using` statement cho tất cả IDisposable
- `record` cho immutable DTO
- `CancellationToken` propagate xuống tất cả async calls

---

## SECURITY RULES (NON-NEGOTIABLE)

1. Không bao giờ log sensitive data (token, key, PIN)
2. Không bao giờ hardcode key/secret
3. Luôn validate input từ gRPC (null check, size limit, range check)
4. Luôn dùng TLS cho gRPC connection
5. File chunks phải được verify SHA-256 trước khi write
6. Session token phải expire (max 7 ngày)
7. Paired device list phải có revoke capability

---

## FILE NAMING CONVENTIONS

### Android (Kotlin)
```
ViewModel:   XxxViewModel.kt
UseCase:     XxxUseCase.kt
Repository:  XxxRepository.kt (interface), XxxRepositoryImpl.kt
Service:     XxxService.kt (Android Service), XxxGrpcService.kt (gRPC)
Entity:      XxxEntity.kt (Room)
Model:       Xxx.kt (domain model)
Screen:      XxxScreen.kt (Compose)
```

### Windows (C#)
```
ViewModel:   XxxViewModel.cs
Service:     XxxService.cs
Model:       Xxx.cs (record)
View:        XxxView.xaml / XxxView.xaml.cs
Repository:  IXxxRepository.cs / XxxRepository.cs
```

### Proto
```
Service:     XxxService (PascalCase)
Message:     XxxRequest, XxxResponse, XxxEvent (PascalCase)
Field:       snake_case
Enum:        SCREAMING_SNAKE_CASE
```
