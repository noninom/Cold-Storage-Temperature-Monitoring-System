Bạn là reviewer. Review PR thêm REST + WebSocket cho server (package `com.coldstorage.server.api`). Chỉ review diff của PR, `docs/API.md` v1.0.1, `docs/DB_SCHEMA.md`, `docs/REST_WS.md`. Không mở rộng sang TCP/Alert.

Kiểm tra 10 tiêu chí, mỗi tiêu chí ghi ĐẠT / KHÔNG ĐẠT / KHÔNG ĐÁNH GIÁ ĐƯỢC kèm file:dòng, rồi tách "chặn merge" và "không chặn":
1. Mỗi endpoint MVP trong API.md mục 2 có đủ: đường dẫn, method, quyền (công khai / đăng nhập / ADMIN), mã trạng thái và JSON đúng tên trường.
2. Định dạng lỗi `{"error":{"code","message"}}` và mã 400/401/403/404/409/500 đúng bảng mục 1.
3. Bảo mật: không lộ `auth_token` sensor và `password_hash`; JWT HS256 kiểm tra chữ ký, hạn, từ chối alg khác; so sánh chữ ký hằng thời gian; không log token (kể cả query `?token=` của WebSocket); SQL chỉ dùng PreparedStatement (liệt kê mọi chỗ ghép chuỗi SQL và nói rõ có nhận input người dùng không).
4. `/sensors/{id}/readings`: khoảng nửa mở `[from,to)`, `interval` raw/1m/5m/1h, giới hạn 2000 điểm, thống nhất cấu trúc `points`.
5. `PUT threshold`: ràng buộc minTemp<maxTemp, breachCount 1..10, hysteresis>=0, không vượt kiểu NUMERIC của DB; gọi listener; ghi `updated_by`.
6. `POST /alerts/{id}/ack`: đúng bảng chuyển trạng thái (DATA_ANOMALY→RESOLVED, còn lại→ACKNOWLEDGED), 409 khi không phải ACTIVE, an toàn khi gọi đồng thời, phát `alert.updated`.
7. WebSocket: bắt tay RFC 6455, mask client, ping/pong, close 4401 khi token sai, hàng đợi riêng từng client (client chậm không chặn `publish`), dọn client khi ngắt, giới hạn kích thước khung.
8. HTTP tự viết: giới hạn header/body, keep-alive, timeout rảnh, lỗi request sai định dạng không làm sập server, không rò thread/socket khi tắt (`close()`).
9. Test: unit (JWT, parser HTTP, khung WS, config) và `ApiIntegrationTest` (Testcontainers `postgres:16`, `disabledWithoutDocker`); không có test phụ thuộc thời gian thật dễ flaky; liệt kê endpoint/nhánh chưa có test.
10. Quy ước: SLF4J (không System.out/printStackTrace), try-with-resources, không `new Thread` ngoài chỗ có chú thích lý do, tiếng Việt nhất quán, PR template đủ mục, không sửa V1/V2.

Cuối bài: (a) kết luận APPROVE / CHANGES REQUESTED; (b) danh sách lệnh sửa gửi người viết, mỗi mục ghi rõ nhánh nào cần push; (c) những gì K cần tự chạy (`mvn -B -ntp verify` có/không Docker, thử PowerShell với server thật). Không tự suy đoán kết quả build; ghi KHÔNG ĐÁNH GIÁ ĐƯỢC nếu chưa chạy.
