package io.github.hoangduoc0603.commercehub.workspace.domain;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

// Một Account tham gia một Workspace, có một hoặc nhiều Role (F1.2a) và Scope (F1.2b).
@Entity
@Table(name = "member")
public class Member {

    @Id
    private UUID id;

    // Phải ghi rõ name: referencedColumnName bên dưới tìm theo tên này.
    @Column(name = "workspace_id", nullable = false, updatable = false)
    private UUID workspaceId;

    @Column(nullable = false, updatable = false)
    private UUID accountId;

    // Scope {all}. Hai cột mảng ID chưa ánh xạ, DB tự điền '{}'; ticket 05 sẽ ánh xạ.
    @Column(nullable = false)
    private boolean shopScopeAll;

    @Column(nullable = false)
    private boolean warehouseScopeAll;

    // Mỗi Role là một dòng trong member_role. Hai @JoinColumn khớp FK ghép (workspace_id, member_id).
    @ElementCollection
    @CollectionTable(name = "member_role", joinColumns = {
            @JoinColumn(name = "workspace_id", referencedColumnName = "workspace_id"),
            @JoinColumn(name = "member_id", referencedColumnName = "id")
    })
    @Column(name = "role", nullable = false)
    // Lưu tên Role. Mặc định Hibernate lưu số thứ tự: đổi thứ tự enum là dữ liệu cũ sai nghĩa.
    @Enumerated(EnumType.STRING)
    private Set<Role> roles = new HashSet<>();

    protected Member() {
    }

    // Người tạo Workspace: Role OWNER, Scope là tất cả (F1.1c).
    public static Member owner(UUID id, UUID workspaceId, UUID accountId) {
        Member owner = new Member();
        owner.id = id;
        owner.workspaceId = workspaceId;
        owner.accountId = accountId;
        owner.shopScopeAll = true;
        owner.warehouseScopeAll = true;
        owner.roles.add(Role.OWNER);
        return owner;
    }

    // Trả bản sao, xếp theo thứ tự enum, không trả collection của Hibernate.
    public Set<Role> getRoles() {
        EnumSet<Role> copy = EnumSet.noneOf(Role.class);
        copy.addAll(roles);
        return copy;
    }
}
