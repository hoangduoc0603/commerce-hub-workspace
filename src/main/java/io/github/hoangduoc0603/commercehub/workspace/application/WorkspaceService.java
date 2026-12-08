package io.github.hoangduoc0603.commercehub.workspace.application;

import io.github.hoangduoc0603.commercehub.workspace.application.port.out.AccountRepository;
import io.github.hoangduoc0603.commercehub.workspace.application.port.out.IdempotencyKeyRepository;
import io.github.hoangduoc0603.commercehub.workspace.application.port.out.IdempotencyKeyRepository.StoredResponse;
import io.github.hoangduoc0603.commercehub.workspace.application.port.out.IdGenerator;
import io.github.hoangduoc0603.commercehub.workspace.application.port.out.MemberChanged;
import io.github.hoangduoc0603.commercehub.workspace.application.port.out.MemberEventPublisher;
import io.github.hoangduoc0603.commercehub.workspace.application.port.out.WorkspaceRepository;
import io.github.hoangduoc0603.commercehub.workspace.domain.Account;
import io.github.hoangduoc0603.commercehub.workspace.domain.Member;
import io.github.hoangduoc0603.commercehub.workspace.domain.Role;
import io.github.hoangduoc0603.commercehub.workspace.domain.Workspace;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Arrays;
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
    private final IdempotencyKeyRepository idempotencyKeys;
    private final IdGenerator ids;
    private final MemberEventPublisher events;
    private final TransactionTemplate transaction;

    public WorkspaceService(AccountService accountService, AccountRepository accounts,
                            WorkspaceRepository workspaces, IdempotencyKeyRepository idempotencyKeys,
                            IdGenerator ids, MemberEventPublisher events, TransactionTemplate transaction) {
        this.accountService = accountService;
        this.accounts = accounts;
        this.workspaces = workspaces;
        this.idempotencyKeys = idempotencyKeys;
        this.ids = ids;
        this.events = events;
        this.transaction = transaction;
    }

    // Tạo Workspace, người gọi thành Owner (F1.1c). Chưa có Account thì tạo luôn.
    // idempotency null: không có header Idempotency-Key, không chống gửi lại (G1-04).
    public MyWorkspace create(String subject, String email, String name, @Nullable IdempotentRequest idempotency) {
        UUID workspaceId = ids.next();
        MyWorkspace result = CurrentWorkspace.callIn(workspaceId, () -> transaction.execute(status -> {
            // me() tham gia transaction này: lỗi ở đâu thì Account, Workspace, Member và key đều không được lưu.
            Account account = accountService.me(subject, email);
            // Khóa key TRƯỚC khóa dòng Account: request trùng nhận 409 ngay, không xếp hàng chờ request đầu.
            if (idempotency != null && !idempotencyKeys.tryLock(account.getId(), idempotency.key())) {
                throw new IdempotencyKeyInUseException();
            }
            accounts.lockById(account.getId()).orElseThrow(); // Khóa dòng Account tới khi transaction kết thúc.
            // Tra key SAU khi khóa Account: request trùng đang chờ khóa sẽ thấy key mà request trước vừa commit.
            // Và TRƯỚC khi kiểm BR-03: gửi lại lệnh tạo Workspace thứ 5 không phải là tạo Workspace thứ 6.
            if (idempotency != null) {
                Optional<StoredResponse> stored = idempotencyKeys.find(account.getId(), idempotency.key());
                if (stored.isPresent()) {
                    // Khác fingerprint: client dùng lại key cho request khác. Không trả response cũ (draft §2.6).
                    if (!Arrays.equals(stored.get().requestHash(), idempotency.fingerprint())) {
                        throw new IdempotencyKeyReusedException();
                    }
                    return stored.get().response();
                }
            }
            if (workspaces.countOwnedByAccountId(account.getId()) >= MAX_OWNED_WORKSPACES) {
                throw new WorkspaceLimitReachedException(MAX_OWNED_WORKSPACES);
            }
            Workspace workspace = new Workspace(workspaceId, name);
            Member owner = Member.owner(ids.next(), workspaceId, account.getId());
            workspaces.add(workspace, owner);
            // Owner mới là một Member mới (G1-07). Replay của Idempotency-Key đã return ở trên: không phát lại.
            events.publish(MemberChanged.of(ids.next(), Instant.now(), owner, account.getSubject()));
            MyWorkspace created = MyWorkspace.of(workspace, owner);
            if (idempotency != null) {
                // Cùng transaction với Workspace: có cả hai hoặc không có gì (rest-api.md).
                idempotencyKeys.save(account.getId(), idempotency, created);
            }
            return created;
        }));
        // Tới đây là đã commit. Chỉ ghi ID, không ghi tên do người dùng nhập.
        if (result.id().equals(workspaceId)) {
            log.info("Workspace created id={}", workspaceId);
        } else {
            log.info("Workspace creation replayed by Idempotency-Key id={}", result.id());
        }
        return result;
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
