-- Bốn role và database của workspace cho Testcontainers (G1-02 bước 3), chép theo hello-roles.sql.
-- Đây là bản mẫu cho ticket 06: gitops/infra/pg-main/workspace.yaml (CR DatabaseRole, Database) phải khai đúng các
-- role, thuộc tính và CONNECTION LIMIT này; sửa một bên thì sửa bên kia. Test chỉ có giá trị khi quyền giống lab.
-- Testcontainers chạy script một lần, bằng superuser "test" của container, trên database "workspace".
-- Mật khẩu chỉ dùng cho test (lab dùng SealedSecret).

-- Owner schema và bảng. NOLOGIN: migration làm việc bằng SET ROLE workspace_owner (spring.flyway.init-sqls).
CREATE ROLE workspace_owner NOLOGIN;

-- Chỉ sở hữu hàm SECURITY DEFINER tra cứu chéo Workspace (_lookup, ticket 03). BYPASSRLS chỉ superuser cấp được;
-- ở lab cấp qua CR.
CREATE ROLE workspace_lookup NOLOGIN BYPASSRLS;

-- Job Flyway. Là thành viên nên SET ROLE workspace_owner được. CONNECTION LIMIT 2: Flyway 1 kết nối, chừa 1 cho
-- Job chồng nhau (giống hello trên lab).
CREATE ROLE workspace_migrator LOGIN PASSWORD 'workspace_migrator_test' CONNECTION LIMIT 2 IN ROLE workspace_owner, workspace_lookup;

-- Runtime. Không thuộc role nào ở trên: chỉ có quyền DML mà migration cấp.
CREATE ROLE workspace_app LOGIN PASSWORD 'workspace_app_test' CONNECTION LIMIT 10;

-- CR Database tạo database với owner workspace_owner. PostgreSQL 15+: schema public thuộc pg_database_owner, nên
-- workspace_owner tạo được bảng trong public, còn workspace_app thì không.
ALTER DATABASE workspace OWNER TO workspace_owner;
