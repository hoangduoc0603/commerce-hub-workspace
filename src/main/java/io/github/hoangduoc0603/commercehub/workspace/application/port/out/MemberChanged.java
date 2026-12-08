package io.github.hoangduoc0603.commercehub.workspace.application.port.out;

import io.github.hoangduoc0603.commercehub.workspace.domain.Member;
import io.github.hoangduoc0603.commercehub.workspace.domain.Role;
import io.github.hoangduoc0603.commercehub.workspace.domain.Scope;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

// Trạng thái ĐẦY ĐỦ của một Member sau thay đổi, kèm version (spec G1 mục "Danh mục event G1"). Jackson ghi record này
// thành JSON trên topic workspace.members: tên component là tên trường trên dây, đổi tên là đổi contract với mọi service
// đọc topic (MemberChangedEventTests canh). Role và Scope dùng thẳng kiểu domain: tên enum và {all, ids} cũng là contract.
// Không mang email hay tên (N11): service khác chỉ cần biết ai có quyền gì.
public record MemberChanged(
        // Envelope phẳng: cùng cấp với dữ liệu, không bọc trong "data".
        UUID eventId,
        Instant occurredAt,
        UUID workspaceId,
        UUID accountId,
        // sub của JWT: service khác so với token để biết người gọi là Account nào (quyết định ticket 02).
        String subject,
        Set<Role> roles,
        Scope shopScope,
        Scope warehouseScope,
        // Version của dòng member. Consumer chỉ áp bản có version lớn hơn bản đang giữ.
        long memberVersion) {

    // Gọi trong transaction, sau khi version của Member đã là version sẽ commit.
    public static MemberChanged of(UUID eventId, Instant occurredAt, Member member, String subject) {
        return new MemberChanged(eventId, occurredAt, member.getWorkspaceId(), member.getAccountId(), subject,
                member.getRoles(), member.getShopScope(), member.getWarehouseScope(), member.getVersion());
    }

    // Key Kafka: mọi thay đổi của một Member vào cùng partition, giữ thứ tự; compaction giữ bản cuối của từng Member.
    // Không phải component nên Jackson không ghi vào JSON.
    public String key() {
        return workspaceId + ":" + accountId;
    }
}
