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
import jakarta.persistence.Version;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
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

    // Scope (F1.2b): all = true là mọi Shop/Warehouse, khi đó danh sách ID rỗng (CHECK trong DB).
    @Column(nullable = false)
    private boolean shopScopeAll;

    // Cột uuid[]: cả danh sách nằm trong một ô, không phải bảng con như @ElementCollection. Hibernate 7 tự ánh xạ
    // List<UUID> sang mảng của PostgreSQL, không cần @JdbcTypeCode (đã đo: bỏ annotation, validate và test vẫn xanh).
    @Column(nullable = false)
    private List<UUID> shopScopeIds = new ArrayList<>();

    @Column(nullable = false)
    private boolean warehouseScopeAll;

    @Column(nullable = false)
    private List<UUID> warehouseScopeIds = new ArrayList<>();

    // Optimistic locking (rest-api.md): Hibernate tăng ở mỗi lần ghi và ghi bằng UPDATE ... WHERE version = ?.
    // Code của mình không bao giờ gán (Jakarta Persistence 3.2 §2.5). Kiểu long: Member mới bắt đầu từ 0.
    @Version
    private long version;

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

    // Người tạo Workspace: Role OWNER, Scope là tất cả (F1.1c). Đường duy nhất tạo ra OWNER ở G1.
    public static Member owner(UUID id, UUID workspaceId, UUID accountId) {
        Member owner = new Member(id, workspaceId, accountId);
        owner.roles.add(Role.OWNER);
        owner.setScopes(Scope.ALL, Scope.ALL);
        return owner;
    }

    // Member thêm vào Workspace đã có (G1: fixture của test; G2: lời mời).
    // Lỗi ở đây là lỗi của nơi gọi (API đã kiểm và trả 400/409 trước), nên IllegalArgumentException.
    public static Member join(UUID id, UUID workspaceId, UUID accountId, Set<Role> roles,
                              Scope shopScope, Scope warehouseScope) {
        if (roles.isEmpty()) {
            throw new IllegalArgumentException("A Member must have at least one Role");
        }
        // G1 không gán OWNER sau khi tạo Workspace (quyết định G1-05); DB cũng chỉ cho một OWNER mỗi Workspace.
        if (roles.contains(Role.OWNER)) {
            throw new IllegalArgumentException("OWNER can only be granted by creating the Workspace");
        }
        Member member = new Member(id, workspaceId, accountId);
        member.roles.addAll(roles);
        member.setScopes(shopScope, warehouseScope);
        return member;
    }

    // Thay toàn bộ Role và Scope (PUT, F1.2a, F1.2b). Hibernate tự tăng version khi commit nếu có gì thật sự đổi.
    // Không đổi trạng thái OWNER: nơi gọi đã kiểm và trả 409 (quyết định G1-05), ở đây chỉ chặn bug.
    public void change(Set<Role> roles, Scope shopScope, Scope warehouseScope) {
        if (roles.isEmpty()) {
            throw new IllegalArgumentException("A Member must have at least one Role");
        }
        if (roles.contains(Role.OWNER) != isOwner()) {
            throw new IllegalArgumentException("OWNER cannot be granted or removed");
        }
        // retainAll rồi addAll, không clear rồi addAll: collection của Hibernate chỉ đánh dấu "bẩn" khi nội dung đổi
        // thật. clear() luôn đánh dấu bẩn, nên body trùng trạng thái hiện tại vẫn tăng version.
        this.roles.retainAll(roles);
        this.roles.addAll(roles);
        setScopes(shopScope, warehouseScope);
    }

    public boolean isOwner() {
        return roles.contains(Role.OWNER);
    }

    private Member(UUID id, UUID workspaceId, UUID accountId) {
        this.id = id;
        this.workspaceId = workspaceId;
        this.accountId = accountId;
    }

    // Scope là record trong code, bốn cột trong DB.
    private void setScopes(Scope shopScope, Scope warehouseScope) {
        this.shopScopeAll = shopScope.all();
        this.shopScopeIds = new ArrayList<>(shopScope.ids());
        this.warehouseScopeAll = warehouseScope.all();
        this.warehouseScopeIds = new ArrayList<>(warehouseScope.ids());
    }

    public UUID getWorkspaceId() {
        return workspaceId;
    }

    public UUID getAccountId() {
        return accountId;
    }

    public long getVersion() {
        return version;
    }

    public Scope getShopScope() {
        return new Scope(shopScopeAll, shopScopeIds);
    }

    public Scope getWarehouseScope() {
        return new Scope(warehouseScopeAll, warehouseScopeIds);
    }

    // Trả bản sao, xếp theo thứ tự enum, không trả collection của Hibernate.
    public Set<Role> getRoles() {
        EnumSet<Role> copy = EnumSet.noneOf(Role.class);
        copy.addAll(roles);
        return copy;
    }
}
