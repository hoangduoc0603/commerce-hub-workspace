-- G1-03 bước 6: hai hàm tra cứu chéo Workspace (F1.1c, BR-03, ADR-0010).
-- Vì sao cần: lúc hỏi "Account này có những Workspace nào" thì chưa có Workspace để đặt, nên RLS trả 0 dòng.
-- Chuẩn: db-migration.md, mục RLS. Hàm chỉ trả ID hoặc số đếm, không trả tên, email hay dữ liệu khác.
-- Flyway chạy cả file trong MỘT transaction: lỗi ở đâu thì mọi thay đổi, kể cả GRANT, đều được hoàn tác.

-- 1. Đang là workspace_owner (chủ bảng). BYPASSRLS chỉ bỏ qua policy, không thay cho GRANT, nên workspace_lookup vẫn
--    cần SELECT. Chỉ cấp đúng các cột mà hai hàm dùng: hàm viết sai cũng không đọc được cột khác.
GRANT SELECT (id, workspace_id, account_id) ON member TO workspace_lookup;
GRANT SELECT (workspace_id, member_id, role) ON member_role TO workspace_lookup;

-- 2. Từ PostgreSQL 15, role thường không tạo được object trong schema public. Cấp tạm, thu hồi ở phần 5.
GRANT CREATE ON SCHEMA public TO workspace_lookup;

-- 3. Hàm thuộc role đang tạo nó, và SECURITY DEFINER chạy bằng quyền của chủ hàm. workspace_migrator là thành viên của
--    workspace_lookup nên SET ROLE được.
SET ROLE workspace_lookup;

-- Mọi Workspace mà Account là Member. Dùng index member_account_id_idx. Không hứa thứ tự: nơi gọi tự sắp xếp.
CREATE FUNCTION lookup_workspace_ids(p_account_id uuid)
    RETURNS SETOF uuid
    LANGUAGE sql
    -- Chỉ đọc, và trong một câu lệnh thì cùng tham số cho cùng kết quả.
    STABLE
    -- Chạy bằng quyền của chủ hàm (workspace_lookup), không phải người gọi (workspace_app).
    SECURITY DEFINER
    -- Cố định nơi tìm bảng, không dùng search_path của người gọi. pg_temp phải ghi rõ và đứng CUỐI: không ghi thì
    -- PostgreSQL tìm bảng trong schema tạm TRƯỚC tiên, và bảng tạm trùng tên sẽ thay bảng thật.
    SET search_path = public, pg_temp
AS $$
    -- UNIQUE (workspace_id, account_id): mỗi Workspace xuất hiện nhiều nhất một lần.
    SELECT m.workspace_id
    FROM member m
    WHERE m.account_id = p_account_id
$$;

-- Số Workspace mà Account sở hữu (BR-03), tức số Workspace mà Member của Account có Role OWNER. Chưa có trạng thái
-- Workspace; khi làm F1.1e (xóa Workspace), hàm phải bỏ qua Workspace đã xóa.
CREATE FUNCTION lookup_owned_workspace_count(p_account_id uuid)
    -- count(*) trả bigint.
    RETURNS bigint
    LANGUAGE sql
    STABLE
    SECURITY DEFINER
    SET search_path = public, pg_temp
AS $$
    -- Không đếm trùng: khóa chính của member_role là (workspace_id, member_id, role), nên mỗi Member có nhiều nhất một
    -- dòng OWNER. JOIN đủ hai cột như FK ghép, dù member.id đã duy nhất.
    SELECT count(*)
    FROM member m
    JOIN member_role r ON r.workspace_id = m.workspace_id AND r.member_id = m.id
    WHERE m.account_id = p_account_id
      AND r.role = 'OWNER'
$$;

-- 4. Hàm mới mặc định cho PUBLIC (mọi role) gọi, kể cả role thêm sau này. Thu hồi trước, rồi chỉ cấp cho runtime.
--    Vẫn đang là workspace_lookup, tức chủ hàm. Cùng transaction với CREATE nên không có lúc nào hàm mở cho mọi role.
REVOKE EXECUTE ON FUNCTION lookup_workspace_ids(uuid) FROM PUBLIC;
REVOKE EXECUTE ON FUNCTION lookup_owned_workspace_count(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION lookup_workspace_ids(uuid) TO workspace_app;
GRANT EXECUTE ON FUNCTION lookup_owned_workspace_count(uuid) TO workspace_app;

-- 5. Trở lại chủ schema để thu hồi quyền tạm. Thiếu SET ROLE thì REVOKE chạy bằng workspace_lookup: không báo lỗi,
--    nhưng quyền CREATE còn nguyên. Ghi rõ workspace_owner thay vì RESET ROLE: RESET ROLE đưa về role đăng nhập
--    (workspace_migrator). Giữa các migration, Flyway tự đưa role về workspace_owner.
SET ROLE workspace_owner;
REVOKE CREATE ON SCHEMA public FROM workspace_lookup;
