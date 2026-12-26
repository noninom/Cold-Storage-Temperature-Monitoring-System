# Cold Storage Temperature Monitoring System

Đồ án môn **Lập Trình Mạng**: hệ thống giám sát nhiệt độ kho lạnh bằng Java.
Các cảm biến giả lập gửi nhiệt độ/độ ẩm qua **TCP** về server; server lưu **PostgreSQL**, phát hiện bất thường và đẩy realtime lên **web dashboard** qua **WebSocket**.

```
Sensor Simulator --TCP:9000--> Server (ThreadPool) --> PostgreSQL
                                  |
                                  +-- REST + WebSocket :8080 --> Web Dashboard / Desktop Client (JavaFX)
```

## Cấu trúc repo

```
docs/        Đặc tả (nguồn chuẩn): PROTOCOL.md, API.md, DB_SCHEMA.md, CONVENTIONS.md
server/      TCP server, alert engine, REST/WebSocket, Flyway migration
simulator/   Giả lập n cảm biến (TCP client)
client/      Desktop client JavaFX 21 (JDK 17) — REST + WebSocket theo docs/API.md
web/         Dashboard tĩnh do server phục vụ (tham khảo)
deploy/      docker-compose.yml, .env.example
```

## Yêu cầu cài đặt

- JDK 17
- Maven 3.9+
- Docker Desktop (Docker Compose v2)
- Git

## Bắt đầu nhanh

**1. Fork và clone**

Fork repo trên GitHub, rồi clone **vào thư mục có tên tự đặt** (tên repo kết thúc bằng dấu chấm, trên Windows thư mục như vậy dễ lỗi):

```bash
git clone https://github.com/<tên-github-của-bạn>/Cold-Storage-Temperature-Monitoring-System..git cold-storage
cd cold-storage
git remote add upstream https://github.com/CALLMEKANEKI/Cold-Storage-Temperature-Monitoring-System..git
```

**2. Chạy PostgreSQL**

```bash
cd deploy
cp .env.example .env          # PowerShell: Copy-Item .env.example .env
docker compose up -d
docker compose ps             # cột STATUS phải là "healthy"
```

Vào thử database:

```bash
docker exec -it coldstorage-postgres psql -U coldstorage -d coldstorage
```

Nếu cổng 5432 đã bị chiếm, đổi `POSTGRES_PORT` trong `deploy/.env`.

**3. Build**

```bash
mvn -q verify                  # ở thư mục gốc repo
```

**4. Chạy**

```bash
mvn -q -pl server exec:java
mvn -q -pl simulator exec:java
mvn -pl client javafx:run   # desktop client JavaFX, mặc định dùng dữ liệu giả
```

Client JavaFX (F1–F2, PR #7/#10):

- Màn Login có ô nhập địa chỉ server `host:port` (mặc định `localhost:8080`, **luôn nhớ địa chỉ người dùng nhập** kể cả khi tick "Dùng dữ liệu giả") để demo từ máy thứ hai qua LAN; mật khẩu không điền sẵn, không lưu vào Preferences.
- Tick "Dùng dữ liệu giả" dùng `FakeDashboardApi` đọc `client/src/main/resources/fake/*.json` (JSON mẫu từ `docs/API.md`), tự phát sự kiện realtime (hiển thị "Realtime giả lập"). Bỏ tick để dùng `HttpDashboardApi` (REST `sendAsync` + WebSocket, **chưa kiểm thử với server thật**, sẽ làm ở FE-3).
- Mọi phương thức `DashboardApi` trả `CompletableFuture<T>`; view cập nhật qua `Platform.runLater`, không `join()`/`get()` trên JavaFX Application Thread.
- 5 màn: Tổng quan, Chi tiết cảm biến, Lịch sử số đo, Cảnh báo, Cấu hình ngưỡng. Bảng Tổng quan hiển thị đủ ngưỡng nhiệt độ và số cảnh báo đang mở; `latestReading = null` hiện `--`.

Lệnh chạy đầy đủ sẽ được cập nhật khi server và simulator có code.

## Cổng và biến môi trường

Server đọc cấu hình từ **biến môi trường** (không tự đọc file `.env`). Khi chạy trong IDE, thêm các dòng `KEY=VALUE` trong `deploy/.env` vào mục Environment variables của Run Configuration.

| Biến | Mặc định | Ý nghĩa |
|---|---|---|
| `TCP_PORT` | `9000` | Cổng TCP cho sensor |
| `HTTP_PORT` | `8080` | Cổng REST, WebSocket và dashboard |
| `POSTGRES_HOST` | `localhost` | Host PostgreSQL |
| `POSTGRES_PORT` | `5432` | Cổng PostgreSQL |
| `POSTGRES_DB` | `coldstorage` | Tên database |
| `POSTGRES_USER` | `coldstorage` | User database |
| `POSTGRES_PASSWORD` | (bắt buộc) | Mật khẩu database |
| `ADMIN_USERNAME`, `ADMIN_PASSWORD` | xem `.env.example` | Bắt buộc khi bảng `users` trống; mật khẩu lưu dưới dạng BCrypt hash |
| `VIEWER_USERNAME`, `VIEWER_PASSWORD` | xem `.env.example` | Tài khoản viewer tùy chọn; phải cung cấp đồng thời cả hai biến |
| `JWT_SECRET` | (bắt buộc) | Khóa ký JWT HS256, tối thiểu 32 byte; token hết hạn sau 8 giờ |

## Chạy demo trên nhiều máy

- TCP Server lắng nghe trên mọi interface mạng, cổng mặc định 9000.
- Các máy tham gia demo cần có kết nối mạng và truy cập được địa chỉ IP của máy Server.
- Simulator chạy trên máy khác cần sử dụng địa chỉ IP của máy Server để kết nối TCP.
- Cho phép cổng TCP 9000 qua Windows Firewall trên mạng dùng để demo nếu cần.
- Kiểm tra log Server để xác nhận sensorId và địa chỉ remote IP:port sau khi AUTH thành công.
- Đồng bộ giờ (Windows: Settings > Time & language > Sync now) trước khi demo.

## Kiểm thử Authentication

Khởi động PostgreSQL và thiết lập các biến môi trường database.
Thiết lập thêm `JWT_SECRET` và thông tin admin nếu bảng `users` trống.

Terminal 1 - Khởi động TCP Server:

```powershell
$env:TCP_PORT = "19000"
mvn -pl server exec:java
```

Terminal 2 - Chạy script kiểm thử với dữ liệu demo từ migration V2:

```powershell
.\server\scripts\test-database-auth.ps1 -Port 19000
```

Nếu server chạy trên cổng khác, truyền cổng tương ứng qua tham số `-Port`.

## Kiểm thử lưu readings

Bật Docker Desktop để chạy integration test với Testcontainers PostgreSQL 16.

```powershell
mvn -pl server "-Dtest=ReadingPersistenceIntegrationTest" test
```

Integration test tự tạo PostgreSQL riêng và được bỏ qua khi Docker không khả dụng.

## Kiểm thử Auth người dùng

- Server tạo admin khi khởi động nếu bảng `users` trống.
- Tạo thêm viewer nếu cấu hình đầy đủ hai biến môi trường tương ứng.
- Không tạo lại hoặc ghi đè tài khoản khi bảng `users` đã có dữ liệu.
- JWT sử dụng HS256 và hết hạn sau 8 giờ.
- Không lưu mật khẩu dạng plaintext hoặc log mật khẩu và JWT.

Bật Docker Desktop để chạy đầy đủ unit test và integration test:

```powershell
mvn -B -ntp -pl server "-Dtest=PasswordHasherTest,AuthServiceTest,AuthIntegrationTest" test
```

Integration test sử dụng PostgreSQL 16 riêng thông qua Testcontainers
và được bỏ qua khi Docker không khả dụng.

Các lớp AuthService và UserRepository được cung cấp để tích hợp
REST API và WebSocket trong các task liên quan.

## Kiểm thử Heartbeat và Session Timeout

- Sensor phải gửi AUTH trong vòng 5 giây sau khi kết nối.
- AUTH thành công cập nhật trạng thái ONLINE.
- HEARTBEAT hoặc SENSOR_DATA hợp lệ cập nhật last_seen_at
  và gia hạn phiên.
- Session timeout sau 30 giây không nhận message hợp lệ.
- Thời hạn nhận hoàn chỉnh một dòng message là 30 giây.
- Khi trùng sensorId, phiên mới thay thế phiên cũ.
- Khi timeout, server đóng socket, cập nhật OFFLINE
  và gọi callback AlertService.

Chạy kiểm thử TCP Heartbeat:

```powershell
mvn -B -ntp -pl server "-Dtest=HeartbeatIntegrationTest" test
```

Bật Docker Desktop để kiểm thử trạng thái sensor trên PostgreSQL:

```powershell
mvn -B -ntp -pl server "-Dtest=HeartbeatDatabaseIntegrationTest" test
```

Các test sử dụng timeout rút ngắn để giảm thời gian kiểm thử.
Giá trị timeout khi chạy server vẫn tuân theo PROTOCOL.md.

Phần lưu và xử lý cảnh báo SENSOR_OFFLINE thực tế
sẽ được triển khai trong task Alert Engine (T3).

### Tich hop RealtimePublisher

- Interface: com.coldstorage.server.realtime.RealtimePublisher.
- Nhan publisher qua constructor cua TcpServer va SessionRegistry.
- Phat sensor.status sau khi DB cap nhat trang thai thanh cong.
- Payload gom sensorId, status va lastSeenAt.
- Khong phat lap khi heartbeat hoac thay the phien trung.
- NoOpRealtimePublisher duoc dung khi chua tich hop WebSocket.
- REST, WebSocket va reading.new do Lead tich hop.

## Kiểm thử Alert Engine (T3)

Alert Engine đánh giá nhiệt độ theo ngưỡng riêng của từng sensor.

- HIGH_TEMP: nhiệt độ vượt ngưỡng tối đa đủ số lần liên tiếp.
- LOW_TEMP: nhiệt độ thấp hơn ngưỡng tối thiểu đủ số lần liên tiếp.
- WARNING khi mức vượt ngưỡng dưới 5°C; CRITICAL khi từ 5°C trở lên.
- Tự resolve cảnh báo khi nhiệt độ phục hồi theo hysteresis.
- SENSOR_OFFLINE được sinh khi phiên hết hạn và tự resolve khi AUTH thành công trở lại.
- Chỉ đánh giá ngưỡng đối với reading mới lưu và có timestamp trong 60 giây gần nhất.
- Reset bộ đếm khi sensor offline hoặc cấu hình ngưỡng thay đổi.
- Bỏ qua SQLSTATE 23505 khi đã có cảnh báo mở cùng loại.
- Giữ nguyên thông tin acknowledge khi cảnh báo tự resolve.

### Tích hợp realtime

- AlertEngine triển khai AlertService và ThresholdChangeListener.
- AlertEngine nhận RealtimePublisher qua constructor.
- Phát alert.raised khi tạo cảnh báo mới.
- Phát alert.updated khi cảnh báo tự resolve.
- Payload sử dụng định dạng đối tượng cảnh báo trong docs/API.md.
- REST gọi callback làm mới cache sau khi cập nhật ngưỡng thành công.
- Sử dụng REST/WebSocket do Lead triển khai, không tạo WebSocket riêng.
- Không thay đổi database schema hoặc TCP protocol.

### Chạy kiểm thử T3

Bật Docker Desktop để chạy đầy đủ integration test:

```powershell
mvn -B -ntp -pl server "-Dtest=AlertEngineTest,AlertEngineIntegrationTest,AlertRealtimeIntegrationTest" test
```

Các nhóm kiểm thử:

- AlertEngineTest: 15 unit test.
- AlertEngineIntegrationTest: 7 integration test trên PostgreSQL 16.
- AlertRealtimeIntegrationTest: 2 integration test cho HTTP PUT và WebSocket.

Test vector 10, 11 và phần cảnh báo của vector 12 đã được triển khai.
Integration test tự tạo database riêng bằng Testcontainers.
Test timeout sử dụng thời gian rút ngắn; timeout production vẫn là 30 giây.

## Quy trình làm việc

1. Nhận task trong Notion (chỉ nhận task có tên mình ở Assignee).
2. Tạo nhánh từ `main` mới nhất: `feature/<module>-<mô-tả>`.
3. Code, test, commit nhỏ.
4. Push lên **fork** của bạn, mở Pull Request về `main` của repo gốc, điền PR template.
5. Dán link PR vào task, đổi Status sang **Review**. Chỉ Lead merge.

Quy ước chi tiết: [`docs/CONVENTIONS.md`](docs/CONVENTIONS.md).

**Đồng bộ nhánh FE hiện tại (26/12/2026):**

| Nhánh | PR | Nội dung |
|---|---|---|
| `feature/client-framework` | #7 | F1 khung client: `DashboardApi` async, `FakeDashboardApi` đọc JSON resources, `HttpDashboardApi` (chưa test server thật) |
| `feature/client-login-dashboard` | #10 | F2 Login + Dashboard (đã merge `#7` và `main`); là nền để tách FE-3/FE-4 |

Khi nhận task FE mới, tạo nhánh từ `feature/client-login-dashboard` (đã đồng bộ `main`), chạy `mvn -B -ntp verify` trước khi code; sau khi #7/#10 merge vào `main` thì `git fetch upstream && git merge upstream/main`.

## Tài liệu (nguồn chuẩn)

- [`docs/PROTOCOL.md`](docs/PROTOCOL.md): giao thức TCP sensor ↔ server
- [`docs/API.md`](docs/API.md): REST + WebSocket cho dashboard
- [`docs/DB_SCHEMA.md`](docs/DB_SCHEMA.md): thiết kế DB (migration Flyway nằm ở `server/src/main/resources/db/migration/`)
- [`docs/CONVENTIONS.md`](docs/CONVENTIONS.md): quy ước code và Git

Spec đã chốt v1.0. Muốn đổi giao thức/API/schema phải tạo PR sửa file tương ứng trong `docs/` và báo cả nhóm.
