-- G1-04 bước 2: Idempotency-Key cho POST /v1/workspaces (F1.1c). Chuẩn: rest-api.md mục "Idempotency-Key" (repo docs).
-- Bảng toàn cục theo Account: KHÔNG có workspace_id, KHÔNG có RLS. Lúc gửi POST /v1/workspaces chưa có Workspace nào,
-- nên key thuộc người gọi (quyết định G1-04; cùng lý do với bảng phiên của BFF trong ghi chú ADR-0010). Service khác
-- có Workspace trong context thì dùng workspace_id và RLS như mọi bảng.
-- workspace_app có quyền DML nhờ ALTER DEFAULT PRIVILEGES ở migration đầu.

CREATE TABLE idempotency_key (
    account_id   uuid        NOT NULL,
    -- Phần bên trong ngoặc kép của header. App kiểm định dạng (ASCII, 1–255 ký tự) trước khi tới đây.
    key          text        NOT NULL,
    -- SHA-256 của method, path và request đã chuẩn hóa: so để phân biệt gửi lại (trả response cũ) với dùng sai key (422).
    request_hash bytea       NOT NULL,
    -- HTTP status của response đã lưu. Không có trạng thái "đang xử lý": dòng chưa commit thì request khác không thấy.
    status       smallint    NOT NULL,
    -- Body của response lần đầu, trả lại nguyên vẹn khi gửi lại.
    response     jsonb       NOT NULL,
    -- Giờ của database: job dọn cũng so bằng now(), không phụ thuộc đồng hồ của pod.
    created_at   timestamptz NOT NULL DEFAULT now(),
    -- Key là phạm vi của Account: hai Account trùng key không ảnh hưởng nhau. Cũng là lưới cuối khi hai request cùng
    -- key lọt qua advisory lock: transaction sau vi phạm khóa chính và rollback cả Workspace.
    CONSTRAINT idempotency_key_pkey PRIMARY KEY (account_id, key),
    -- Xóa Account (F1.1e, Giai đoạn 4) thì key của Account đó không còn nghĩa.
    CONSTRAINT idempotency_key_account_id_fkey
        FOREIGN KEY (account_id) REFERENCES account (id) ON DELETE CASCADE,
    CONSTRAINT idempotency_key_request_hash_check CHECK (octet_length(request_hash) = 32),
    -- Chỉ lưu 2xx: lỗi làm transaction rollback, không còn gì để lưu.
    CONSTRAINT idempotency_key_status_check CHECK (status BETWEEN 200 AND 299)
);
-- Cho job dọn key quá 24 giờ (bước 6): lọc theo created_at, không phải quét cả bảng. Bảng mới, chưa có dữ liệu, nên
-- không cần CONCURRENTLY.
CREATE INDEX idempotency_key_created_at_idx ON idempotency_key (created_at);
