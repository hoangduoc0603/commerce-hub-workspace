package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import java.util.function.Function;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

// N11 tầng 2, phần SQL: RLS trên schema thật, qua PgBouncer transaction, chưa có hook của Spring.
// Dùng Connection riêng và tự quản lý transaction, KHÔNG dùng @Transactional: test chỉ kiểm PostgreSQL và PgBouncer,
// nên vẫn giữ nguyên ý nghĩa sau khi có hook ở bước 4.
// Mỗi test dùng UUID ngẫu nhiên vì các lớp test có thể dùng chung một database.
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class WorkspaceIsolationTests {

    @Autowired
    PostgreSQLContainer postgres;

    // PostgreSQLContainer cũng là GenericContainer, nên phải chỉ rõ tên bean.
    @Autowired
    @Qualifier("pgbouncer")
    GenericContainer<?> pgbouncer;

    @Test
    void N11_workspacesDoNotMixOnSameServerConnection() throws SQLException {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        try (Connection clientA = appViaPgBouncer(); Connection clientB = appViaPgBouncer()) {
            // A commit xong thì PgBouncer mới giao server connection duy nhất đó cho B.
            int pidA = inWorkspace(clientA, a, jdbc -> {
                insertWorkspace(jdbc, a);
                return backendPid(jdbc);
            });
            int pidB = inWorkspace(clientB, b, jdbc -> {
                assertThat(countWorkspace(jdbc, a)).isZero();
                insertWorkspace(jdbc, b);
                // Cố ý không có WHERE: giả lập code quên lọc. RLS vẫn chỉ trả dòng của B.
                assertThat(jdbc.sql("select workspace_id from workspace").query(UUID.class).list())
                        .containsExactly(b);
                return backendPid(jdbc);
            });
            // Không có dòng này, test có thể xanh chỉ vì A và B chạy trên hai server connection khác nhau.
            assertThat(pidB).isEqualTo(pidA);
        }
    }

    @Test
    void N11_outsideTransactionSeesNoRows() throws SQLException {
        UUID a = UUID.randomUUID();
        try (Connection clientA = appViaPgBouncer(); Connection clientB = appViaPgBouncer()) {
            int pidA = inWorkspace(clientA, a, jdbc -> {
                insertWorkspace(jdbc, a);
                // Đối chứng: dòng thật sự tồn tại. Thiếu nó thì kết quả 0 dòng bên dưới không chứng minh được gì.
                assertThat(countWorkspace(jdbc, a)).isOne();
                return backendPid(jdbc);
            });
            // autoCommit = true: không có transaction do test mở, mỗi câu lệnh là một transaction riêng.
            JdbcClient jdbc = jdbc(clientB);
            assertThat(backendPid(jdbc)).isEqualTo(pidA);
            assertThat(countWorkspace(jdbc, a)).isZero();
        }
    }

    @Test
    void N11_withCheckRejectsWritingAnotherWorkspace() throws SQLException {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        try (Connection client = appViaPgBouncer()) {
            // Đang ở Workspace A nhưng ghi dòng của B.
            assertThatThrownBy(() -> inWorkspace(client, a, jdbc -> insertWorkspace(jdbc, b)))
                    // Spring bọc lỗi JDBC; thông báo gốc của PostgreSQL nằm ở rootCause.
                    .rootCause()
                    .hasMessageContaining("new row violates row-level security policy for table \"workspace\"");
        }
    }

    @Test
    void N11_settingBecomesEmptyStringAfterTransaction() throws SQLException {
        // Nối thẳng để có session mới: server connection sau PgBouncer có thể đã được test khác đặt tham số.
        // Vẫn là workspace_app, vì superuser "test" bỏ qua RLS.
        try (Connection direct = DriverManager.getConnection(
                postgres.getJdbcUrl(), "workspace_app", TestcontainersConfiguration.APP_PASSWORD)) {
            JdbcClient jdbc = jdbc(direct);
            // coalesce phân biệt NULL (chưa từng đặt) với chuỗi rỗng (đã đặt, transaction đã kết thúc).
            String currentSetting = "select coalesce(current_setting('app.workspace_id', true), '<null>')";
            assertThat(jdbc.sql(currentSetting).query(String.class).single()).isEqualTo("<null>");

            inWorkspace(direct, UUID.randomUUID(), WorkspaceIsolationTests::backendPid);

            assertThat(jdbc.sql(currentSetting).query(String.class).single()).isEmpty();
            // Đây là lỗi mà nullif trong policy phải tránh.
            assertThatThrownBy(() -> jdbc.sql("select current_setting('app.workspace_id', true)::uuid")
                    .query(UUID.class).single())
                    .rootCause()
                    .hasMessageContaining("invalid input syntax for type uuid: \"\"");
            // Policy có nullif nên không lỗi mà trả 0 dòng.
            assertThat(jdbc.sql("select count(*) from workspace").query(Integer.class).single()).isZero();
        }
    }

    @Test
    void N11_tableOwnerIsAlsoFiltered() throws SQLException {
        UUID a = UUID.randomUUID();
        try (Connection client = appViaPgBouncer();
             Connection migrator = DriverManager.getConnection(
                     postgres.getJdbcUrl(), "workspace_migrator", TestcontainersConfiguration.MIGRATOR_PASSWORD)) {
            inWorkspace(client, a, jdbc -> insertWorkspace(jdbc, a));

            // workspace_owner là NOLOGIN: đăng nhập bằng migrator rồi SET ROLE, đúng cách Flyway làm. Phải nối thẳng,
            // vì PgBouncer transaction không giữ SET ROLE giữa các câu lệnh.
            JdbcClient owner = jdbc(migrator);
            owner.sql("set role workspace_owner").update();
            assertThat(owner.sql("select current_user").query(String.class).single()).isEqualTo("workspace_owner");
            assertThat(countWorkspace(owner, a)).isZero();
            // Đối chứng: đặt đúng Workspace thì owner thấy dòng đó. Dùng biến riêng: assertThat(inWorkspace(...)) không
            // biên dịch được vì kiểu trả về T làm overload assertThat mơ hồ.
            int visibleInContext = inWorkspace(migrator, a, jdbc -> countWorkspace(jdbc, a));
            assertThat(visibleInContext).isOne();
        }
    }

    @Test
    void N11_memberRoleCannotReferenceMemberOfAnotherWorkspace() throws SQLException {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID memberOfB = UUID.randomUUID();
        try (Connection client = appViaPgBouncer()) {
            inWorkspace(client, a, jdbc -> insertWorkspace(jdbc, a));
            inWorkspace(client, b, jdbc -> {
                // account là bảng toàn cục, không có RLS, nên ghi được trong Workspace bất kỳ.
                UUID accountId = UUID.randomUUID();
                jdbc.sql("insert into account (id, subject, email) values (?, ?, 'n11@shop.vn')")
                        .param(accountId).param(accountId.toString()).update();
                insertWorkspace(jdbc, b);
                return jdbc.sql("""
                        insert into member (id, workspace_id, account_id, shop_scope_all, warehouse_scope_all)
                        values (?, ?, ?, true, true)""")
                        .param(memberOfB).param(b).param(accountId).update();
            });

            // workspace_id = A nên WITH CHECK cho qua. Chỉ FK ghép phát hiện memberOfB không thuộc A.
            assertThatThrownBy(() -> inWorkspace(client, a, jdbc -> jdbc.sql("""
                    insert into member_role (workspace_id, member_id, role) values (?, ?, 'MANAGER')""")
                    .param(a).param(memberOfB).update()))
                    .rootCause()
                    .hasMessageContaining("violates foreign key constraint \"member_role_member_fkey\"");
        }
    }

    // workspace_single trong pgbouncer.ini có pool_size=1: mọi client lần lượt dùng chung một server connection.
    // Không mở hai transaction cùng lúc qua đây: transaction thứ hai chờ transaction đầu, test sẽ treo.
    private Connection appViaPgBouncer() throws SQLException {
        String url = "jdbc:postgresql://%s:%d/workspace_single".formatted(
                pgbouncer.getHost(), pgbouncer.getMappedPort(TestcontainersConfiguration.PGBOUNCER_PORT));
        return DriverManager.getConnection(url, "workspace_app", TestcontainersConfiguration.APP_PASSWORD);
    }

    // Phiên bản viết tay của hook ở bước 4: mở transaction, đặt Workspace, chạy việc, rồi commit hoặc rollback.
    private static <T> T inWorkspace(Connection connection, UUID workspaceId, Function<JdbcClient, T> work)
            throws SQLException {
        // JDBC mở transaction ở câu lệnh kế tiếp, tức là set_config và công việc nằm cùng transaction.
        connection.setAutoCommit(false);
        try {
            JdbcClient jdbc = jdbc(connection);
            // true: giá trị chỉ sống trong transaction này. Dùng hàm, không dùng SET LOCAL, vì SET không nhận tham số bind.
            jdbc.sql("select set_config('app.workspace_id', ?, true)")
                    .param(workspaceId.toString())
                    .query(String.class)
                    .single();
            T result = work.apply(jdbc);
            connection.commit();
            return result;
        } catch (RuntimeException | Error ex) {
            // Error gồm cả AssertionError: assert đỏ trong transaction cũng phải rollback.
            connection.rollback();
            throw ex;
        } finally {
            connection.setAutoCommit(true);
        }
    }

    // JdbcClient chạy trên đúng Connection đưa vào. true = suppressClose: JdbcClient không đóng Connection sau mỗi câu;
    // try-with-resources của test mới đóng.
    private static JdbcClient jdbc(Connection connection) {
        return JdbcClient.create(new SingleConnectionDataSource(connection, true));
    }

    // PID của tiến trình PostgreSQL phục vụ server connection: cùng PID là cùng connection thật sau PgBouncer.
    private static int backendPid(JdbcClient jdbc) {
        return jdbc.sql("select pg_backend_pid()").query(Integer.class).single();
    }

    private static int insertWorkspace(JdbcClient jdbc, UUID workspaceId) {
        return jdbc.sql("insert into workspace (workspace_id, name) values (?, 'N11')").param(workspaceId).update();
    }

    private static int countWorkspace(JdbcClient jdbc, UUID workspaceId) {
        return jdbc.sql("select count(*) from workspace where workspace_id = ?")
                .param(workspaceId).query(Integer.class).single();
    }
}
