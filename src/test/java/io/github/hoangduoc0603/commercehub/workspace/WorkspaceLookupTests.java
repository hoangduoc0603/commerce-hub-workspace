package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import io.github.hoangduoc0603.commercehub.workspace.application.CurrentWorkspace;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

// Hai hàm tra cứu chéo Workspace (F1.1c, BR-03, ADR-0010), gọi bằng workspace_app qua PgBouncer, đúng như pod runtime.
// Mỗi test dùng UUID ngẫu nhiên vì các lớp test có thể dùng chung một database.
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class WorkspaceLookupTests {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    TransactionTemplate transaction;

    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();
    private final UUID lan = UUID.randomUUID();
    private final UUID minh = UUID.randomUUID();

    // Lan sở hữu A (kèm Role MANAGER) và chỉ là MANAGER ở B. Minh sở hữu B.
    @BeforeEach
    void createTwoWorkspaces() {
        transaction = new TransactionTemplate(transactionManager);
        createAccount(lan);
        createAccount(minh);
        createWorkspace(a);
        createWorkspace(b);
        addMember(a, lan, "OWNER", "MANAGER");
        addMember(b, lan, "MANAGER");
        addMember(b, minh, "OWNER");
    }

    @Test
    void N11_lookupReturnsWorkspacesOfOneAccountOnly() {
        assertThat(workspaceIds(lan)).containsExactlyInAnyOrder(a, b);
        assertThat(workspaceIds(minh)).containsExactly(b);
        assertThat(workspaceIds(UUID.randomUUID())).isEmpty();
    }

    @Test
    void BR03_lookupCountsOnlyOwnedWorkspaces() {
        // Lan: A tính một lần dù có hai Role; B không tính vì Lan không phải OWNER.
        assertThat(ownedWorkspaces(lan)).isOne();
        assertThat(ownedWorkspaces(minh)).isOne();
        assertThat(ownedWorkspaces(UUID.randomUUID())).isZero();
    }

    @Test
    void N11_lookupDoesNotOpenTablesToCaller() {
        CurrentWorkspace.callOutside(() -> transaction.execute(status -> {
            assertThat(lookupWorkspaceIds(lan)).containsExactlyInAnyOrder(a, b);
            // Cùng transaction, ngay sau khi gọi hàm: quyền của workspace_lookup chỉ có trong thân hàm. Đọc thẳng bảng
            // thì vẫn là workspace_app và vẫn chịu RLS.
            assertThat(jdbc.sql("select count(*) from member").query(Integer.class).single()).isZero();
            return null;
        }));
    }

    private List<UUID> workspaceIds(UUID accountId) {
        return CurrentWorkspace.callOutside(() -> transaction.execute(status -> lookupWorkspaceIds(accountId)));
    }

    private List<UUID> lookupWorkspaceIds(UUID accountId) {
        return jdbc.sql("select * from lookup_workspace_ids(?)").param(accountId).query(UUID.class).list();
    }

    private long ownedWorkspaces(UUID accountId) {
        return CurrentWorkspace.callOutside(() -> transaction.execute(status ->
                jdbc.sql("select lookup_owned_workspace_count(?)").param(accountId).query(Long.class).single()));
    }

    private void createAccount(UUID accountId) {
        CurrentWorkspace.callOutside(() -> transaction.execute(status ->
                jdbc.sql("insert into account (id, subject, email) values (?, ?, 'n11@shop.vn')")
                        .param(accountId).param(accountId.toString()).update()));
    }

    private void createWorkspace(UUID workspaceId) {
        CurrentWorkspace.callIn(workspaceId, () -> transaction.execute(status ->
                jdbc.sql("insert into workspace (workspace_id, name) values (?, 'N11')").param(workspaceId).update()));
    }

    private void addMember(UUID workspaceId, UUID accountId, String... roles) {
        CurrentWorkspace.callIn(workspaceId, () -> transaction.execute(status -> {
            UUID memberId = UUID.randomUUID();
            jdbc.sql("""
                    insert into member (id, workspace_id, account_id, shop_scope_all, warehouse_scope_all)
                    values (?, ?, ?, true, true)""")
                    .param(memberId).param(workspaceId).param(accountId).update();
            for (String role : roles) {
                jdbc.sql("insert into member_role (workspace_id, member_id, role) values (?, ?, ?)")
                        .param(workspaceId).param(memberId).param(role).update();
            }
            return null;
        }));
    }
}
