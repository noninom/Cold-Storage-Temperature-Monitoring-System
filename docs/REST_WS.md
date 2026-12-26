# REST + WebSocket server (T-REST/WS) – hướng dẫn tích hợp

Package: `com.coldstorage.server.api` (module `server`). Theo đúng `docs/API.md` v1.0.1. **Không dùng Javalin**: HTTP/1.1 + WebSocket (RFC 6455) viết trên `ServerSocket`, chỉ cần Jackson, SLF4J, DataSource (đều đã có trong pom).

## Thành phần

| Lớp | Việc |
|---|---|
| `ApiServer` | Lắng nghe `HTTP_PORT` (mặc định 8080, bind `HTTP_BIND_HOST`=0.0.0.0), định tuyến `/api/v1/**` và `/ws` |
| `RestController` | Toàn bộ endpoint MVP, validate, phân quyền ADMIN/VIEWER, định dạng lỗi |
| `ApiRepository` | Toàn bộ SQL (sensors + latest reading + ngưỡng + số alert mở; readings `date_bin`; alerts; ack có khóa dòng) |
| `WebSocketHub` | `/ws?token=`, hàng đợi gửi riêng từng client, pong, đóng 4401 khi token sai |

Xác thực dùng `AuthService` của BE (`com.coldstorage.server.auth`): `login`, `verifyToken`, JWT HS256 8 giờ, BCrypt. `WebSocketHub` implement `com.coldstorage.server.realtime.RealtimePublisher`, cùng cổng mà `TcpServer`/`SessionRegistry` đã dùng cho `sensor.status`. `ReadingMessageHandler` phát `reading.new` sau khi lưu reading mới.

## Nối vào `ServerApplication` (sau khi Flyway xong, trước hoặc sau TCP đều được)

```java
ApiServer api = new ApiServer(ApiConfig.fromEnv(), dataSource, authService, Clock.systemUTC());
api.start();
RealtimePublisher events = api.events();              // đưa cho TcpServer, ReadingMessageHandler, AlertEngine (T3)
api.onThresholdChanged(sensorId -> alertEngine.reloadThreshold(sensorId));  // khi T3 có cache ngưỡng
// khi tắt server: api.close();
```

Biến môi trường: `JWT_SECRET` (**bắt buộc, ≥ 32 byte**, do `AuthService` kiểm tra), `HTTP_PORT`, `HTTP_BIND_HOST`. `ServerApplication` đã nối sẵn `ApiServer`.

## BE (T2/T3/T4) phải phát sự kiện này

| Khi nào | Gọi |
|---|---|
| Lưu xong 1 reading (kể cả khi ACK) | `events.publish("reading.new", Map.of(...))` (đã làm trong `ReadingMessageHandler`) |
| Sensor đổi ONLINE/OFFLINE (đồng thời UPDATE `sensors.status`, `last_seen_at`) | `events.publish("sensor.status", Map.of("sensorId", id, "status", "OFFLINE", "lastSeenAt", ts.toString()))` |
| INSERT alert mới | `events.publish("alert.raised", api.repository().findAlert(alertId).orElseThrow())` |
| Alert tự RESOLVED | `events.publish("alert.updated", api.repository().findAlert(alertId).orElseThrow())` |

Ack qua REST tự phát `alert.updated`. `publish` không chặn và không ném lỗi, gọi ở đâu cũng được. Trường `temperature`/`humidity` có thể là `BigDecimal` hoặc số; `measuredAt` là chuỗi ISO-8601 UTC.

## Quyết định cần biết

- `acknowledgedBy` trả **username** (chuỗi), vì `API.md` chỉ ví dụ `null`. FE parse chuỗi.
- `PUT /sensors/{id}/threshold`: `minTemp`, `maxTemp` bắt buộc; `breachCount`, `hysteresis` không gửi thì giữ giá trị cũ.
- Lỗi thêm ngoài `API.md`: 405 `METHOD_NOT_ALLOWED`, 413 (body > 64 KB).
- `/sensors/{id}/readings` trả 400 nếu > 2000 điểm (đúng 2000 thì được).
- `GET /health`: `connectedSensors` = số sensor `status='ONLINE'` trong DB; DB lỗi → `status: DEGRADED`, `db: DOWN`.
- Chưa làm (mục "Mở rộng"): `POST /sensors`, `PUT /sensors/{id}`; không phục vụ file tĩnh `web/` (FE là JavaFX).
- Chỉ còn một hệ auth (`AuthService`). Lỗi auth từ `AuthException` được đổi sang `{"error":{"code","message"}}` cùng mã HTTP; WebSocket token sai đóng 4401.
- Ngoài `pom.xml`: có thể bỏ dependency `javalin` nếu BE chưa dùng (không bắt buộc).

## Kiểm tra

```powershell
mvn -B -ntp verify                                  # cần Docker cho ApiIntegrationTest (tự skip nếu không có)
mvn -pl server "-Dtest=ApiIntegrationTest" test     # 24 test trên PostgreSQL 16
```

Chạy thật + thử bằng PowerShell:

```powershell
$env:JWT_SECRET="doi-chuoi-nay-thanh-bi-mat-dai"; $env:ADMIN_USERNAME="admin"; $env:ADMIN_PASSWORD="admin123"
# (chạy server như bình thường), rồi:
$r = Invoke-RestMethod -Method Post http://localhost:8080/api/v1/auth/login -ContentType application/json -Body '{"username":"admin","password":"admin123"}'
$h = @{Authorization="Bearer $($r.token)"}
Invoke-RestMethod http://localhost:8080/api/v1/sensors -Headers $h | ConvertTo-Json -Depth 6
Invoke-RestMethod http://localhost:8080/api/v1/dashboard/summary -Headers $h
```
