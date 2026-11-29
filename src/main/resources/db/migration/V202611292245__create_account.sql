-- G1-02 bước 3: bảng account (F1.1a, BR-01). Bảng toàn cục: Account tồn tại độc lập với mọi Workspace (GLOSSARY),
-- nên không có workspace_id và không có RLS (spec G1, mục "workspace (JPA)").
-- Chạy bằng workspace_migrator sau SET ROLE workspace_owner (spring.flyway.init-sqls): mọi object thuộc workspace_owner.
-- Migration đã merge thì KHÔNG sửa: muốn đổi thì thêm file mới (db-migration.md, mục "Bất biến sau khi merge").

-- Quyền cho runtime: bảng và sequence mà workspace_owner tạo từ nay về sau tự có quyền cho workspace_app, nên
-- migration sau không cần nhớ GRANT. Chỉ DML: workspace_app không TRUNCATE, không DDL. Phải đứng trước CREATE TABLE.
ALTER DEFAULT PRIVILEGES FOR ROLE workspace_owner
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO workspace_app;
ALTER DEFAULT PRIVILEGES FOR ROLE workspace_owner
    GRANT USAGE, SELECT ON SEQUENCES TO workspace_app;

-- CR Database của CNPG không quản lý quyền, nên PUBLIC giữ quyền TEMPORARY mặc định. Runtime không cần bảng tạm.
-- Chỉ owner database thu hồi được, nên lệnh này chạy dưới SET ROLE workspace_owner.
REVOKE TEMPORARY ON DATABASE workspace FROM PUBLIC;

CREATE TABLE account (
    -- Khóa đại diện: UUIDv7 sinh trong service (ADR-0009, "còn lại là UUIDv7"). Bảng khác (member, ticket 03), API
    -- và event tham chiếu Account qua cột này, không qua subject.
    id         uuid        PRIMARY KEY,
    -- Khóa tự nhiên: claim sub của JWT Keycloak. Một realm (ADR-0008) nên sub là duy nhất trên toàn hệ thống.
    -- text, không uuid: định dạng sub là việc của IdP, service không giả định.
    subject    text        NOT NULL,
    -- Email đã chuẩn hóa (bỏ khoảng trắng hai đầu, chữ thường, BR-01) do domain làm ở bước 5.
    -- KHÔNG có CHECK chuẩn hóa: lower() của PostgreSQL theo collation khác toLowerCase của Java ở vài ký tự Unicode,
    -- lệch thì email hợp lệ ra 500. Chuẩn hóa chỉ có một chủ là domain.
    -- KHÔNG UNIQUE (quyết định G1-02): BR-01 do Keycloak giữ lúc đăng ký. Admin xóa user rồi người đó đăng ký lại cùng
    -- email thì sub mới, email cũ; có UNIQUE ở đây thì GET /v1/me của họ lỗi mãi.
    email      text        NOT NULL,
    -- Thời điểm tạo Account (lần gọi GET /v1/me đầu tiên). DEFAULT để câu INSERT ... ON CONFLICT ở bước 6 không phải
    -- truyền giá trị.
    created_at timestamptz NOT NULL DEFAULT now(),
    -- Một sub một Account. Bước 6 dựa vào ràng buộc này cho INSERT ... ON CONFLICT (subject) khi request đồng thời.
    -- Tên tường minh để thông báo lỗi đọc ra ngay ý nghĩa.
    CONSTRAINT account_subject_key UNIQUE (subject)
);
