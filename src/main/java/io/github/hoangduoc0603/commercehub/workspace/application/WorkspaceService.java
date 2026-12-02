package io.github.hoangduoc0603.commercehub.workspace.application;

import io.github.hoangduoc0603.commercehub.workspace.application.port.out.AccountRepository;
import io.github.hoangduoc0603.commercehub.workspace.application.port.out.IdGenerator;
import io.github.hoangduoc0603.commercehub.workspace.application.port.out.WorkspaceRepository;
import io.github.hoangduoc0603.commercehub.workspace.domain.Account;
import io.github.hoangduoc0603.commercehub.workspace.domain.Member;
import io.github.hoangduoc0603.commercehub.workspace.domain.Role;
import io.github.hoangduoc0603.commercehub.workspace.domain.Workspace;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

// Dùng TransactionTemplate thay cho @Transactional: phải khai báo Workspace trước, rồi mới mở transaction.
@Service
public class WorkspaceService {
    private static final Logger log = LoggerFactory.getLogger(WorkspaceService.class);

    // BR-03. Hạn mức riêng cho từng Account (PA-4) chưa có.
    private static final int MAX_OWNED_WORKSPACES = 5;

    private final AccountService accountService;
    private final AccountRepository accounts;
    private final WorkspaceRepository workspaces;
    private final IdGenerator ids;
    private final TransactionTemplate transaction;

    public WorkspaceService(AccountService accountService, AccountRepository accounts,
                            WorkspaceRepository workspaces, IdGenerator ids, TransactionTemplate transaction) {
        this.accountService = accountService;
        this.accounts = accounts;
        this.workspaces = workspaces;
        this.ids = ids;
        this.transaction = transaction;
    }

    // Tạo Workspace, người gọi thành Owner (F1.1c). Chưa có Account thì tạo luôn.
    public MyWorkspace create(String subject, String email, String name) {
        UUID workspaceId = ids.next();
        MyWorkspace created = CurrentWorkspace.callIn(workspaceId, () -> transaction.execute(status -> {
            // me() tham gia transaction này: lỗi ở đâu thì Account, Workspace và Member đều không được lưu.
            Account account = accountService.me(subject, email);
            accounts.lockById(account.getId()).orElseThrow(); // Khóa dòng Account tới khi transaction kết thúc.
            if (workspaces.countOwnedByAccountId(account.getId()) >= MAX_OWNED_WORKSPACES) {
                throw new WorkspaceLimitReachedException(MAX_OWNED_WORKSPACES);
            }
            Workspace workspace = new Workspace(workspaceId, name);
            Member owner = Member.owner(ids.next(), workspaceId, account.getId());
            workspaces.add(workspace, owner);
            return MyWorkspace.of(workspace, owner);
        }));
        // Tới đây là đã commit. Chỉ ghi ID, không ghi tên do người dùng nhập.
        log.info("Workspace created id={}", workspaceId);
        return created;
    }

    // Các Workspace mà người gọi là Member. Chỉ đọc: chưa có Account thì trả danh sách rỗng.
    public List<MyWorkspace> findMine(String subject) {
        // Giai đoạn 1: chưa biết Workspace nào, chỉ lấy ID.
        Optional<Memberships> memberships = CurrentWorkspace.callOutside(() -> transaction.execute(status ->
                accounts.findBySubject(subject).map(account -> new Memberships(
                        account.getId(), workspaces.findWorkspaceIdsByAccountId(account.getId())))));

        // Giai đoạn 2: đọc từng Workspace dưới RLS, mỗi Workspace một transaction.
        return memberships.stream()
                .flatMap(found -> found.workspaceIds().stream()
                        .flatMap(workspaceId -> findOne(workspaceId, found.accountId()).stream()))
                .toList();
    }

    // Rỗng khi Workspace hoặc Member vừa bị xóa giữa hai giai đoạn: bỏ qua mục đó.
    private Optional<MyWorkspace> findOne(UUID workspaceId, UUID accountId) {
        return CurrentWorkspace.callIn(workspaceId, () -> transaction.execute(status -> read(workspaceId, accountId)));
    }

    // Cho filter X-Workspace-Id (BR-04). Chỉ đọc: chưa có Account thì không là Member, không tạo Account.
    public boolean isMember(String subject, UUID workspaceId) {
        return CurrentWorkspace.callIn(workspaceId, () -> transaction.execute(status ->
                accounts.findBySubject(subject)
                        .flatMap(account -> workspaces.findMember(workspaceId, account.getId()))
                        .isPresent()));
    }

    // Chạy trong Workspace mà filter đã khai báo, không tự callIn: id khác Workspace đó thì RLS trả 0 dòng.
    public Optional<MyWorkspace> findById(UUID id, String subject) {
        return transaction.execute(status -> accounts.findBySubject(subject)
                .flatMap(account -> read(id, account.getId())));
    }

    // Phải gọi trong transaction.
    private Optional<MyWorkspace> read(UUID workspaceId, UUID accountId) {
        return workspaces.findById(workspaceId).flatMap(workspace ->
                workspaces.findMember(workspaceId, accountId)
                        // Đổi sang record khi transaction còn mở, vì roles được nạp lười.
                        .map(member -> MyWorkspace.of(workspace, member)));
    }

    private record Memberships(UUID accountId, List<UUID> workspaceIds) {
    }

    // Một Workspace và Role của người gọi trong đó. Dùng được sau khi transaction đóng.
    public record MyWorkspace(UUID id, String name, Set<Role> roles) {
        static MyWorkspace of(Workspace workspace, Member member) {
            return new MyWorkspace(workspace.getId(), workspace.getName(), member.getRoles());
        }
    }
}
