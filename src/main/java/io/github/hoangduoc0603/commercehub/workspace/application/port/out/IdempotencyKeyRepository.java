package io.github.hoangduoc0603.commercehub.workspace.application.port.out;

import io.github.hoangduoc0603.commercehub.workspace.application.IdempotentRequest;
import io.github.hoangduoc0603.commercehub.workspace.application.WorkspaceService.MyWorkspace;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

// Key của POST /v1/workspaces, theo Account (G1-04). Mọi method phải chạy trong transaction của lệnh tạo Workspace.
public interface IdempotencyKeyRepository {

    // pg_try_advisory_xact_lock trên (accountId, key): false khi transaction khác đang giữ. Không chờ.
    // Khóa tự nhả khi transaction kết thúc, nên không có unlock.
    boolean tryLock(UUID accountId, String key);

    Optional<StoredResponse> find(UUID accountId, String key);

    // Trùng (accountId, key) thì lỗi khóa chính: không ghi đè response đã lưu.
    void save(UUID accountId, IdempotentRequest request, MyWorkspace response);

    // Xóa dòng có created_at cũ hơn age, theo giờ của database. Trả số dòng đã xóa.
    int deleteOlderThan(Duration age);

    record StoredResponse(byte[] requestHash, MyWorkspace response) {
    }
}
