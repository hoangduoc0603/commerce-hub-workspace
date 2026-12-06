package io.github.hoangduoc0603.commercehub.workspace.application.port.out;

import io.github.hoangduoc0603.commercehub.workspace.domain.Member;
import io.github.hoangduoc0603.commercehub.workspace.domain.Workspace;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

// Mọi method phải chạy trong transaction.
public interface WorkspaceRepository {

    // Thêm Workspace mới cùng Owner. Trùng ID thì lỗi, không ghi đè.
    void add(Workspace workspace, Member owner);

    List<UUID> findWorkspaceIdsByAccountId(UUID accountId);

    // Số Workspace mà Account sở hữu, đếm qua mọi Workspace (BR-03).
    long countOwnedByAccountId(UUID accountId);

    Optional<Workspace> findById(UUID workspaceId);

    Optional<Member> findMember(UUID workspaceId, UUID accountId);

    // Thêm Member vào Workspace đã có. Account đã là Member thì lỗi (UNIQUE), không ghi đè.
    void addMember(Member member);

    // Mọi Member của Workspace, kèm Role, sắp theo ID (UUIDv7: thứ tự tạo).
    List<Member> findMembers(UUID workspaceId);

    // Ghi ngay mọi thay đổi đang chờ của transaction. Sau lệnh này Member đã sửa mang version mới;
    // version cũ không khớp DB thì ném lỗi optimistic lock ngay tại đây.
    void flush();
}
