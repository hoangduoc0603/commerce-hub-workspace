-- G1-03 bước 1: Workspace, Member, Role (F1.1c, F1.2a, F1.2b) và cô lập bằng RLS (N11, BR-04, ADR-0010).
-- Chạy bằng workspace_migrator sau SET ROLE workspace_owner, nên mọi bảng thuộc workspace_owner. workspace_app có
-- quyền DML nhờ ALTER DEFAULT PRIVILEGES ở migration đầu.
-- Mỗi bảng có workspace_id bật ENABLE, FORCE và tạo POLICY ngay trong file này (db-migration.md).

CREATE TABLE workspace (
    -- Khóa chính mang tên workspace_id (không phải id): mọi bảng theo Workspace dùng chung một mẫu policy.
    -- UUIDv7 do service sinh (ADR-0009).
    workspace_id uuid        PRIMARY KEY,
    -- Domain kiểm độ dài 1–100 sau khi bỏ khoảng trắng (bước 7). Không lặp lại bằng CHECK: PostgreSQL và Java đếm
    -- ký tự Unicode khác nhau.
    name         text        NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now()
);
-- Bật RLS. Có RLS mà chưa có policy thì không dòng nào được phép.
ALTER TABLE workspace ENABLE ROW LEVEL SECURITY;
-- Áp RLS cho cả chủ bảng. Thiếu dòng này, workspace_owner thấy mọi Workspace.
ALTER TABLE workspace FORCE ROW LEVEL SECURITY;
-- Không có TO: áp cho mọi role. USING lọc dòng cũ khi đọc, sửa, xóa; WITH CHECK kiểm dòng mới khi thêm, sửa.
-- current_setting(..., true): tham số chưa từng đặt thì trả NULL, không ném lỗi.
-- nullif(..., ''): connection từng đặt tham số trả '' sau transaction; ''::uuid sẽ lỗi, nên đổi '' thành NULL.
-- So sánh với NULL không bao giờ là true: thiếu Workspace thì thấy 0 dòng và không ghi được.
CREATE POLICY workspace_isolation ON workspace FOR ALL
    USING (workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid)
    WITH CHECK (workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid);

CREATE TABLE member (
    id                  uuid        PRIMARY KEY,
    workspace_id        uuid        NOT NULL,
    account_id          uuid        NOT NULL,
    -- Scope (F1.2b): all = true là mọi Shop/Warehouse; all = false thì chỉ các ID trong mảng, mảng rỗng là không có gì.
    -- Không có FK: Shop và Warehouse nằm ở database của service khác. Không DEFAULT cho *_all: nơi ghi phải chọn rõ.
    shop_scope_all      boolean     NOT NULL,
    shop_scope_ids      uuid[]      NOT NULL DEFAULT '{}',
    warehouse_scope_all boolean     NOT NULL,
    warehouse_scope_ids uuid[]      NOT NULL DEFAULT '{}',
    created_at          timestamptz NOT NULL DEFAULT now(),
    -- id vốn đã duy nhất. FK ghép của bảng con cần một UNIQUE đúng cặp cột này để tham chiếu.
    CONSTRAINT member_workspace_id_id_key UNIQUE (workspace_id, id),
    -- Mỗi Account có nhiều nhất một Member trong một Workspace (domain model).
    CONSTRAINT member_workspace_id_account_id_key UNIQUE (workspace_id, account_id),
    CONSTRAINT member_workspace_id_fkey FOREIGN KEY (workspace_id) REFERENCES workspace (workspace_id),
    -- account là bảng toàn cục, không có workspace_id, nên FK một cột là đúng.
    CONSTRAINT member_account_id_fkey FOREIGN KEY (account_id) REFERENCES account (id),
    -- Không cho trạng thái mâu thuẫn: "tất cả" nhưng vẫn kèm danh sách.
    CONSTRAINT member_shop_scope_check CHECK (NOT shop_scope_all OR cardinality(shop_scope_ids) = 0),
    CONSTRAINT member_warehouse_scope_check CHECK (NOT warehouse_scope_all OR cardinality(warehouse_scope_ids) = 0)
);
-- Cho hàm "Workspace của một Account" (bước 6): tìm theo account_id trên mọi Workspace. Hai UNIQUE ở trên bắt đầu bằng
-- workspace_id nên không hợp với truy vấn này. Bảng mới, chưa có dữ liệu, nên không cần CONCURRENTLY.
CREATE INDEX member_account_id_idx ON member (account_id);
ALTER TABLE member ENABLE ROW LEVEL SECURITY;
ALTER TABLE member FORCE ROW LEVEL SECURITY;
CREATE POLICY workspace_isolation ON member FOR ALL
    USING (workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid)
    WITH CHECK (workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid);

CREATE TABLE member_role (
    workspace_id uuid NOT NULL,
    member_id    uuid NOT NULL,
    role         text NOT NULL,
    -- Một Member giữ nhiều Role, mỗi Role một dòng. Hai cột đầu cũng là index cho FK bên dưới.
    CONSTRAINT member_role_pkey PRIMARY KEY (workspace_id, member_id, role),
    -- FK ghép: PostgreSQL kiểm FK mà bỏ qua RLS. FK chỉ có member_id sẽ cho dòng của A trỏ tới Member của B.
    CONSTRAINT member_role_member_fkey
        FOREIGN KEY (workspace_id, member_id) REFERENCES member (workspace_id, id),
    -- Định danh Role theo GLOSSARY. Dùng text + CHECK, không dùng kiểu enum: bỏ một giá trị enum phải tạo lại kiểu.
    CONSTRAINT member_role_role_check
        CHECK (role IN ('OWNER', 'MANAGER', 'OPERATOR', 'WAREHOUSE_KEEPER', 'ACCOUNTANT'))
);
-- Nhiều nhất một OWNER mỗi Workspace. Index chỉ chứa dòng OWNER nên các Role khác không bị giới hạn. Nó không bảo đảm
-- có ÍT NHẤT một OWNER: bước 7 tạo Workspace, Member và Role OWNER trong cùng transaction.
CREATE UNIQUE INDEX member_role_single_owner_key ON member_role (workspace_id) WHERE role = 'OWNER';
ALTER TABLE member_role ENABLE ROW LEVEL SECURITY;
ALTER TABLE member_role FORCE ROW LEVEL SECURITY;
CREATE POLICY workspace_isolation ON member_role FOR ALL
    USING (workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid)
    WITH CHECK (workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid);
