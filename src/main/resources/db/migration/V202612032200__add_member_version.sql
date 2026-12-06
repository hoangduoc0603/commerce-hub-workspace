-- G1-05 bước 2: version của Member cho ETag/If-Match (F1.2a, rest-api.md mục ETag và If-Match).
-- JPA @Version tự tăng cột này ở mỗi lần ghi và ghi bằng UPDATE ... WHERE version = ?.
-- DEFAULT là hằng số: PostgreSQL 11+ chỉ ghi vào catalog, không viết lại bảng; dòng cũ đọc ra 0 (db-migration.md).
-- Vẫn lấy ACCESS EXCLUSIVE trong chốc lát; lock_timeout 5 s của Job migrate giới hạn thời gian chờ.
-- NOT NULL: Hibernate coi entity có version NULL là chưa lưu.
ALTER TABLE member ADD COLUMN version bigint NOT NULL DEFAULT 0;
