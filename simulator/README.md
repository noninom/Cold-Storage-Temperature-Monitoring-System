# Sensor Simulator

Giả lập nhiều cảm biến kho lạnh. Mỗi sensor có một kết nối TCP riêng tới server, nói đúng giao thức trong [`../docs/PROTOCOL.md`](../docs/PROTOCOL.md): `AUTH`, `SENSOR_DATA` theo chu kỳ, `HEARTBEAT`, tự kết nối lại theo backoff (1s, 2s, 4s, 8s, 16s, 30s, jitter ±20%).

## Chạy

Cần server đang chạy và database đã có dữ liệu seed (sensor `S-001` đến `S-005`, xem `docs/DB_SCHEMA.md`).

```bash
# từ thư mục gốc repo, qua Maven
mvn -q -pl simulator exec:java -Dexec.args="--host localhost --sensors 5"

# hoặc đóng gói jar để chép sang máy khác (máy đó chỉ cần JDK 17)
mvn -pl simulator -Pdist -DskipTests package
java -jar simulator/target/simulator-1.0.0-SNAPSHOT.jar --host 192.168.1.10 --sensors 5
```

| Tùy chọn | Mặc định | Ý nghĩa |
|---|---|---|
| `--host` | `localhost` (hoặc biến `SERVER_HOST`) | Địa chỉ server |
| `--port` | `9000` (hoặc biến `SERVER_PORT`) | Cổng TCP của server |
| `--sensors` | `5` | Số sensor |
| `--start` | `1` | Số thứ tự sensor đầu tiên (`6` bắt đầu từ `S-006`) |
| `--interval-ms` | `2000` | Chu kỳ gửi số đo, tối thiểu 100 |

Tên sensor là `S-001`, token là `demo-token-s001` (khớp `V2__seed_demo_data.sql`). Sensor 4 và 5 là kho mát (khoảng 4°C), còn lại là kho đông (khoảng -20°C). Đặt biến môi trường `SIM_LOG_LEVEL=DEBUG` để xem từng message.

## Lệnh gây lỗi khi đang chạy (gõ vào console của simulator)

`<id>` là `S-001`, `1` hoặc `all`.

| Lệnh | Tác dụng | Server kỳ vọng |
|---|---|---|
| `list` | Trạng thái, số message đã gửi/ACK từng sensor | |
| `heat <id> <deltaC> <giây>` | Cộng thêm nhiệt độ trong một khoảng thời gian | `HIGH_TEMP` sau 2 số đo vượt ngưỡng |
| `spike <id> <deltaC>` | Một số đo nhảy vọt | `DATA_ANOMALY` (SPIKE) nếu chênh quá 10°C |
| `offline <id> <giây>` | Ngắt kết nối rồi nằm im, sau đó kết nối lại | `SENSOR_OFFLINE` (sau khi server nhận ra), rồi resolve khi AUTH lại |
| `silent <id> <giây>` | Giữ kết nối nhưng không gửi gì | Quá 30 giây: server đóng kết nối |
| `bad <id> json` | Gửi dòng không phải JSON | `INVALID_JSON` |
| `bad <id> version` | Gửi `v = 2` | `UNSUPPORTED_VERSION` (fatal) |
| `bad <id> type` | Gửi type lạ | `UNKNOWN_TYPE` |
| `bad <id> range` | Gửi `temperature = 75` | `VALUE_OUT_OF_RANGE` |
| `quit` | Dừng simulator | |

Ví dụ kịch bản demo: `heat 1 8 20` rồi chờ cảnh báo, `offline 2 40` rồi chờ `SENSOR_OFFLINE`.

## Chạy trên hai máy khác nhau

1. Máy server: lấy địa chỉ IP (`ipconfig`), mở tường lửa cổng 9000 (xem README gốc), kiểm tra server lắng nghe mọi interface.
2. Máy simulator: `java -jar ... --host <IP máy server>`.
3. Đồng bộ đồng hồ hai máy trước khi chạy: server từ chối `ts` lệch quá 5 phút về tương lai (`INVALID_TIMESTAMP`).
4. Nếu chạy simulator trên nhiều máy cùng lúc, dùng `--start` khác nhau (ví dụ máy A `--start 1 --sensors 5`, máy B `--start 6 --sensors 5`). Hai simulator dùng chung một `sensorId` sẽ đá nhau: phiên mới thay thế phiên cũ.

## Test tải

Seed sẵn 5 sensor. Để thử 50 sensor, nạp thêm dữ liệu rồi chạy:

```bash
docker exec -i coldstorage-postgres psql -U coldstorage -d coldstorage < deploy/seed-load-test.sql
java -jar simulator/target/simulator-1.0.0-SNAPSHOT.jar --sensors 50 --interval-ms 1000
```

## Phát triển

- Mã nằm trong `src/main/java/com/coldstorage/simulator/`: `SensorClient` (một sensor), `Simulator` (cả nhóm), `MessageFactory` (dựng message), `ReadingGenerator` (số đo), `Backoff`, `CommandProcessor` (lệnh console).
- Test: `mvn -pl simulator test`. Các test tích hợp dùng một server giả trên cổng ngẫu nhiên, không cần database hay mạng ngoài.
- Thông báo hiển thị khi chạy cố ý dùng tiếng Anh để không lỗi font trên console Windows.
