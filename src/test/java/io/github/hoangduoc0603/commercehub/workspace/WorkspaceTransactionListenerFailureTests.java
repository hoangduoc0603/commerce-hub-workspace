package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.sql.DataSource;

import com.zaxxer.hikari.HikariDataSource;

import io.github.hoangduoc0603.commercehub.workspace.application.CurrentWorkspace;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

// N11: set_config lỗi SAU khi transaction đã mở. Hook phải tự dọn, vì Spring không dọn khi afterBegin ném exception.
// Lớp riêng, không gộp vào WorkspaceTransactionListenerTests: @MockitoSpyBean tạo context riêng, và REQUIRES_NEW cần
// hai connection cùng lúc (pool một connection thì transaction trong chờ connection của transaction ngoài tới timeout).
@SpringBootTest(properties = {
        "spring.datasource.hikari.maximum-pool-size=2",
        "spring.datasource.hikari.connection-timeout=2000"
})
@Import(TestcontainersConfiguration.class)
class WorkspaceTransactionListenerFailureTests {

    // Ba kiểu lỗi, mỗi kiểu để PostgreSQL ở một trạng thái khác nhau. Exception kèm theo là lỗi gốc mà nơi gọi phải thấy.
    enum Failure {
        // Lỗi trong JVM, câu SQL chưa gửi đi: phía PostgreSQL không có lỗi nào.
        JAVA_ERROR(IllegalStateException.class),
        // PostgreSQL báo lỗi: transaction bị hủy (aborted), chỉ còn rollback được.
        SQL_ERROR(BadSqlGrammarException.class),
        // Mất kết nối: rollback cũng lỗi theo.
        CONNECTION_LOST(DataAccessResourceFailureException.class);

        final Class<? extends Throwable> expected;

        Failure(Class<? extends Throwable> expected) {
            this.expected = expected;
        }
    }

    // Spy: bean JdbcClient thật, chỉ câu set_config bị thay. Hook nhận đúng bean này. Spring reset spy sau mỗi test.
    @MockitoSpyBean
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    DataSource dataSource;

    TransactionTemplate transaction;

    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();

    @BeforeEach
    void createTransactionTemplate() {
        transaction = new TransactionTemplate(transactionManager);
    }

    @ParameterizedTest
    @EnumSource
    void N11_failedSetConfigReleasesConnectionAndThread(Failure failure) throws SQLException {
        AtomicBoolean bodyRan = new AtomicBoolean();
        breakSetConfig(failure);

        // Nơi gọi thấy lỗi gốc, không phải lỗi rollback (CONNECTION_LOST).
        assertThatThrownBy(() -> CurrentWorkspace.callIn(a, () -> transaction.execute(status -> {
            bodyRan.set(true);
            return null;
        }))).isInstanceOf(failure.expected);

        // Transaction chưa có Workspace thì code nghiệp vụ không được chạy.
        assertThat(bodyRan).isFalse();
        // Connection đã về pool.
        assertThat(activeConnections()).isZero();
        // Luồng sạch: không còn transaction dở để lần sau tham gia nhầm.
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        assertThat(TransactionSynchronizationManager.getResourceMap()).isEmpty();

        // Hết lỗi thì chính luồng này chạy tiếp được, với Workspace khác.
        reset(jdbc);
        int inserted = CurrentWorkspace.callIn(b, () -> transaction.execute(status -> insertWorkspace(b)));
        assertThat(inserted).isOne();
    }

    @Test
    void N11_failedSetConfigInRequiresNewKeepsOuterTransaction() throws SQLException {
        TransactionTemplate requiresNew = new TransactionTemplate(transactionManager);
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        CurrentWorkspace.callIn(a, () -> transaction.execute(status -> {
            insertWorkspace(a);
            breakSetConfig(Failure.SQL_ERROR);
            // Không kiểm kiểu exception: Spring khôi phục transaction ngoài hai lần, nên lỗi của lần hai thay lỗi gốc.
            // Lỗi gốc nằm trong log ERROR của hook.
            assertThatThrownBy(() -> requiresNew.execute(inner -> null)).isInstanceOf(RuntimeException.class);
            reset(jdbc);
            // Transaction ngoài được khôi phục: vẫn đúng connection và Workspace A nên thấy dòng chưa commit của mình.
            assertThat(countWorkspaces()).isOne();
            return null;
        }));

        // Cả hai connection đã về pool, và transaction ngoài đã commit.
        assertThat(activeConnections()).isZero();
        int committed = CurrentWorkspace.callIn(a, () -> transaction.execute(status -> countWorkspaces()));
        assertThat(committed).isOne();
    }

    // Chỉ thay câu set_config của hook; mọi câu khác vẫn chạy thật.
    private void breakSetConfig(Failure failure) {
        doAnswer(invocation -> switch (failure) {
            case JAVA_ERROR -> throw new IllegalStateException("set_config failed before reaching PostgreSQL");
            // Câu thay thế cũng có đúng một tham số (?), nên hook gọi .param(...) như thường.
            // JdbcClient mới, không phải spy, nhưng vẫn dùng connection của transaction (DataSourceUtils).
            case SQL_ERROR -> JdbcClient.create(dataSource)
                    .sql("select set_config('app.workspace_id', ?, true) from no_such_table");
            // Tự ngắt server connection của mình: giống database restart hoặc failover.
            case CONNECTION_LOST -> JdbcClient.create(dataSource)
                    .sql("select pg_terminate_backend(pg_backend_pid())::text where ?::text is not null");
        }).when(jdbc).sql(startsWith("select set_config"));
    }

    private int insertWorkspace(UUID workspaceId) {
        return jdbc.sql("insert into workspace (workspace_id, name) values (?, 'N11')").param(workspaceId).update();
    }

    private int countWorkspaces() {
        return jdbc.sql("select count(*) from workspace").query(Integer.class).single();
    }

    // DataSource là proxy của datasource-micrometer, nên phải unwrap mới tới pool Hikari.
    private int activeConnections() throws SQLException {
        return dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean().getActiveConnections();
    }
}
