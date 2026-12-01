package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import com.zaxxer.hikari.HikariDataSource;

import io.github.hoangduoc0603.commercehub.workspace.application.CurrentWorkspace;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

// N11 tầng 2, phần Spring: hook đặt đúng Workspace cho cả JPA và JdbcClient, qua PgBouncer transaction.
// Pool chỉ có MỘT connection:
// - mọi transaction chắc chắn dùng lại cùng một connection, đúng tình huống dễ lẫn Workspace nhất;
// - hook lỡ mượn connection khác, hoặc connection bị rò, thì lỗi sau 2 giây thay vì âm thầm chạy sai.
// Cấu hình khác các lớp test kia nên lớp này có context và container riêng.
@SpringBootTest(properties = {
        "spring.datasource.hikari.maximum-pool-size=1",
        "spring.datasource.hikari.connection-timeout=2000"
})
@Import(TestcontainersConfiguration.class)
class WorkspaceTransactionListenerTests {

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    EntityManager entityManager;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DataSource dataSource;

    TransactionTemplate transaction;

    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();

    @BeforeEach
    void createTransactionTemplate() {
        transaction = new TransactionTemplate(transactionManager);
    }

    @Test
    void N11_jpaAndJdbcClientSeeOnlyCurrentWorkspace() {
        int pidA = CurrentWorkspace.callIn(a, () -> transaction.execute(status -> {
            insertWorkspaceWithJdbc(a);
            assertThat(workspacesSeenByJpa()).containsExactly(a);
            assertThat(workspacesSeenByJdbc()).containsExactly(a);
            // Đóng điểm chưa xác minh của ADR-0012: JPA và JdbcClient dùng cùng một connection trong transaction.
            assertThat(pidSeenByJpa()).isEqualTo(pidSeenByJdbc());
            return pidSeenByJpa();
        }));
        int pidB = CurrentWorkspace.callIn(b, () -> transaction.execute(status -> {
            // Không có WHERE: giả lập truy vấn quên lọc. Dòng của A đã commit nhưng B không thấy.
            assertThat(workspacesSeenByJpa()).isEmpty();
            assertThat(workspacesSeenByJdbc()).isEmpty();
            // Lần này ghi bằng JPA: WITH CHECK chỉ cho qua khi connection của Hibernate đã được đặt Workspace B.
            insertWorkspaceWithJpa(b);
            assertThat(workspacesSeenByJdbc()).containsExactly(b);
            return pidSeenByJpa();
        }));
        // Cùng PID: A và B thật sự chạy trên cùng một server connection.
        assertThat(pidB).isEqualTo(pidA);
    }

    @Test
    void N11_readOnlyTransactionAlsoGetsWorkspace() {
        CurrentWorkspace.callIn(a, () -> transaction.execute(status -> insertWorkspaceWithJdbc(a)));

        // set_config không ghi vào bảng nào nên chạy được trong transaction chỉ đọc.
        transaction.setReadOnly(true);
        List<UUID> seen = CurrentWorkspace.callIn(a, () -> transaction.execute(status -> workspacesSeenByJpa()));
        assertThat(seen).containsExactly(a);
    }

    @Test
    void N11_outsideWorkspaceReadsGlobalTableButNoWorkspaceRows() {
        CurrentWorkspace.callIn(a, () -> transaction.execute(status -> insertWorkspaceWithJdbc(a)));

        CurrentWorkspace.callOutside(() -> transaction.execute(status -> {
            // Bảng toàn cục, không có RLS: dùng bình thường.
            UUID accountId = UUID.randomUUID();
            jdbc.sql("insert into account (id, subject, email) values (?, ?, 'n11@shop.vn')")
                    .param(accountId).param(accountId.toString()).update();
            assertThat(jdbc.sql("select count(*) from account where id = ?")
                    .param(accountId).query(Integer.class).single()).isOne();
            // Cùng connection vừa phục vụ A, nhưng giá trị của A đã hết cùng transaction trước.
            assertThat(workspacesSeenByJpa()).isEmpty();
            assertThat(workspacesSeenByJdbc()).isEmpty();
            return null;
        }));
    }

    @Test
    void N11_transactionWithoutDeclarationFailsWithoutLeakingConnection() throws SQLException {
        assertThatIllegalStateException()
                .isThrownBy(() -> transaction.execute(status -> workspacesSeenByJpa()))
                .withMessageStartingWith("No Workspace declared");
        // Connection đang được mượn phải là 0. Số này là 1 nếu việc kiểm nằm ở afterBegin (connection đã mượn mà không trả).
        assertThat(activeConnections()).isZero();
    }

    // EntityManager chạy trên connection của Hibernate. Native query vì entity Workspace tới bước 7 mới có.
    // @SuppressWarnings: getResultList() của native query trả List không có kiểu.
    @SuppressWarnings("unchecked")
    private List<UUID> workspacesSeenByJpa() {
        return entityManager.createNativeQuery("select workspace_id from workspace", UUID.class).getResultList();
    }

    private List<UUID> workspacesSeenByJdbc() {
        return jdbc.sql("select workspace_id from workspace").query(UUID.class).list();
    }

    private int pidSeenByJpa() {
        return (Integer) entityManager.createNativeQuery("select pg_backend_pid()", Integer.class).getSingleResult();
    }

    private int pidSeenByJdbc() {
        return jdbc.sql("select pg_backend_pid()").query(Integer.class).single();
    }

    private int insertWorkspaceWithJdbc(UUID workspaceId) {
        return jdbc.sql("insert into workspace (workspace_id, name) values (?, 'N11')").param(workspaceId).update();
    }

    private void insertWorkspaceWithJpa(UUID workspaceId) {
        entityManager.createNativeQuery("insert into workspace (workspace_id, name) values (:id, 'N11')")
                .setParameter("id", workspaceId)
                .executeUpdate();
    }

    // DataSource là proxy của datasource-micrometer, nên phải unwrap mới tới pool Hikari.
    private int activeConnections() throws SQLException {
        return dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean().getActiveConnections();
    }
}
