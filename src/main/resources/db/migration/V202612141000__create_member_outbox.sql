-- Case 5: transactional outbox cho MemberChanged (ADR-0005 đổi từ dual-write sang outbox, F1.2a, N11).
-- Use case ghi một dòng ở đây trong CÙNG transaction với thay đổi Member; relay (MemberOutboxRelay) đọc, gửi lên
-- workspace.members, rồi xóa dòng đã được broker ack. Commit thì chắc chắn có dòng, rollback thì không có dòng nào.
--
-- Bảng toàn cục, KHÔNG có workspace_id, KHÔNG có RLS: relay gửi event của mọi Workspace trong một lần quét, chạy ngoài
-- Workspace (CurrentWorkspace.callOutside). Có workspace_id thì RLS FORCE trả 0 dòng cho relay; muốn đọc được phải cấp
-- BYPASSRLS cho workspace_app, tức mở cả bảng member. workspace_id vẫn nằm trong payload. Chỉ code của service đọc
-- bảng này, không có endpoint nào trả nó ra (RlsCatalogTests ghi lý do).
-- workspace_app có quyền DML và dùng sequence nhờ ALTER DEFAULT PRIVILEGES ở migration đầu.

CREATE TABLE member_outbox (
    -- Thứ tự relay đọc. Chỉ dùng để sắp xếp và xóa, KHÔNG dùng làm mốc "đã gửi tới id N": id cấp lúc INSERT, còn dòng
    -- chỉ hiện ra lúc COMMIT, nên transaction commit muộn có id nhỏ hơn dòng đã gửi (test ADR0005_eventOfTransaction...).
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    -- Kafka key "workspaceId:accountId": cùng Member thì cùng partition, giữ thứ tự version.
    event_key   text        NOT NULL,
    -- MemberChanged đúng như sẽ nằm trên dây.
    payload     jsonb       NOT NULL,
    -- Trace của request đã gây ra event (N12). Relay gửi muộn, ở thread khác: không lưu thì trace bị đứt.
    traceparent text,
    -- Giờ của database. Nguồn của metric độ trễ outbox (dòng cũ nhất chờ bao lâu).
    created_at  timestamptz NOT NULL DEFAULT now()
);
