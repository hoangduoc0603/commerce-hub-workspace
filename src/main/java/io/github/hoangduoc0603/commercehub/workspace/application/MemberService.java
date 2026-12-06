package io.github.hoangduoc0603.commercehub.workspace.application;

import io.github.hoangduoc0603.commercehub.workspace.application.port.out.AccountRepository;
import io.github.hoangduoc0603.commercehub.workspace.application.port.out.IdGenerator;
import io.github.hoangduoc0603.commercehub.workspace.application.port.out.WorkspaceRepository;
import io.github.hoangduoc0603.commercehub.workspace.domain.Member;
import io.github.hoangduoc0603.commercehub.workspace.domain.Role;
import io.github.hoangduoc0603.commercehub.workspace.domain.Scope;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

// Use case của Member (F1.2a, F1.2b). Mọi thay đổi Member đi qua class này, để ticket 07 phát MemberChanged ở một chỗ.
@Service
public class MemberService {
    private static final Logger log = LoggerFactory.getLogger(MemberService.class);

    private final WorkspaceRepository workspaces;
    private final AccountRepository accounts;
    private final IdGenerator ids;
    private final TransactionTemplate transaction;

    public MemberService(WorkspaceRepository workspaces, AccountRepository accounts, IdGenerator ids,
                         TransactionTemplate transaction) {
        this.workspaces = workspaces;
        this.accounts = accounts;
        this.ids = ids;
        this.transaction = transaction;
    }

    // Thêm một Account vào Workspace. G1 không có HTTP cho việc này: chỉ fixture của test gọi (quyết định G1-05);
    // lời mời ở G2 dùng lại và tự kiểm quyền người mời. Tự khai báo Workspace, vì nơi gọi không đi qua filter.
    public MemberView add(UUID workspaceId, UUID accountId, Set<Role> roles, Scope shopScope, Scope warehouseScope) {
        // Kiểm bất biến TRƯỚC khi mở transaction: sai thì không mượn connection.
        Member member = Member.join(ids.next(), workspaceId, accountId, roles, shopScope, warehouseScope);
        MemberView added = CurrentWorkspace.callIn(workspaceId, () -> transaction.execute(status -> {
            workspaces.addMember(member);
            return MemberView.of(member);
        }));
        // Chỉ ID: không ghi Role, Scope hay email vào log.
        log.info("Member added workspaceId={} accountId={}", workspaceId, accountId);
        return added;
    }

    // Mọi Member của Workspace mà filter đã khai báo (mọi Member đọc được, quyết định G1-05).
    // Rỗng khi id khác Workspace của header: RLS không cho thấy Workspace đó, nơi gọi trả 404 thay vì danh sách rỗng.
    public Optional<List<MemberView>> list(UUID workspaceId) {
        return transaction.execute(status -> workspaces.findById(workspaceId).map(workspace ->
                // Đổi sang record khi transaction còn mở.
                workspaces.findMembers(workspaceId).stream().map(MemberView::of).toList()));
    }

    // Owner thay toàn bộ Role và Scope của một Member (F1.2a, F1.2b). Rỗng khi người gọi không phải Owner, hoặc
    // Account đích không phải Member: cùng một 404, không cho người không có quyền biết Member đích có hay không.
    // Filter đã khai báo Workspace của header; id khác header thì RLS không thấy Member nào, cũng rỗng.
    // expectedVersions là các version trong If-Match; null khi client không gửi (rest-api.md mục ETag).
    public Optional<MemberView> change(UUID workspaceId, String callerSubject, UUID accountId, Set<Role> roles,
                                       Scope shopScope, Scope warehouseScope, @Nullable Set<Long> expectedVersions) {
        Optional<MemberView> changed = transaction.execute(status -> accounts.findBySubject(callerSubject)
                .flatMap(caller -> workspaces.findMember(workspaceId, caller.getId()))
                .filter(Member::isOwner)
                .flatMap(owner -> workspaces.findMember(workspaceId, accountId))
                .map(member -> {
                    // Precondition SAU 404 (RFC 9110 §13.2.1): người không có quyền không dò được Member qua 412.
                    // TRƯỚC luật nghiệp vụ (409): precondition xét trước khi thực hiện thao tác (§13.2.2).
                    if (expectedVersions == null) {
                        throw new PreconditionRequiredException();
                    }
                    // So với version vừa đọc trong chính transaction ghi. Khe giữa lúc đọc và lúc ghi do @Version
                    // chặn (bước 6).
                    if (!expectedVersions.contains(member.getVersion())) {
                        throw new PreconditionFailedException();
                    }
                    // Kiểm ở đây, không để Member.change ném IllegalArgumentException: đây là lỗi của client (409).
                    if (roles.contains(Role.OWNER) != member.isOwner()) {
                        throw new OwnerRoleImmutableException();
                    }
                    long before = member.getVersion();
                    member.change(roles, shopScope, warehouseScope);
                    // Không flush thì UPDATE chỉ chạy lúc commit, view bên dưới còn mang version cũ.
                    workspaces.flush();
                    // Ghi cả version trước và sau: before = after là body trùng trạng thái, không có gì bị đổi.
                    // Chỉ ID và version: không ghi Role, Scope vào log.
                    log.info("Member change workspaceId={} accountId={} version={}->{}",
                            workspaceId, accountId, before, member.getVersion());
                    return MemberView.of(member);
                }));
        return changed;
    }

    // Một Member dùng được sau khi transaction đóng. version là nguồn của ETag "<version>" (rest-api.md).
    public record MemberView(UUID accountId, Set<Role> roles, Scope shopScope, Scope warehouseScope, long version) {
        static MemberView of(Member member) {
            return new MemberView(member.getAccountId(), member.getRoles(), member.getShopScope(),
                    member.getWarehouseScope(), member.getVersion());
        }
    }
}
