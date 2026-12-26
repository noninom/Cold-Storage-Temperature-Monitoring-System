-- Dữ liệu cho test tải: thêm S-006 đến S-055 (token demo-token-s006 ... demo-token-s055).
-- CHỈ chạy tay khi cần test tải, KHÔNG đưa vào migration của Flyway.
-- Chạy: docker exec -i coldstorage-postgres psql -U coldstorage -d coldstorage < deploy/seed-load-test.sql
-- Dọn:  DELETE FROM sensors WHERE name LIKE 'Load test %';  (thresholds, readings, alerts xóa theo)

INSERT INTO sensors (id, name, location, auth_token)
SELECT 'S-' || lpad(n::text, 3, '0'),
       'Load test ' || n,
       'Load test',
       'demo-token-s' || lpad(n::text, 3, '0')
FROM generate_series(6, 55) AS n
ON CONFLICT (id) DO NOTHING;

INSERT INTO thresholds (sensor_id)
SELECT id FROM sensors
WHERE id NOT IN (SELECT sensor_id FROM thresholds);
