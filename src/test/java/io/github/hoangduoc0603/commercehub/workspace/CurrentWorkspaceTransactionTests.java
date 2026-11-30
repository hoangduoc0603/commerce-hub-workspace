package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.hoangduoc0603.commercehub.workspace.application.CurrentWorkspace;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

// Không đổi Workspace khi transaction đang mở (N11). Dùng JpaTransactionManager thật của app, không giả trạng thái.
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class CurrentWorkspaceTransactionTests {

    @Autowired
    PlatformTransactionManager transactionManager;

    // Mở và đóng transaction bằng code, nên test thấy rõ khai báo nằm ngoài hay nằm trong transaction.
    TransactionTemplate transaction;

    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();

    @BeforeEach
    void createTransactionTemplate() {
        transaction = new TransactionTemplate(transactionManager);
    }

    @Test
    void N11_switchingWorkspaceInsideTransactionIsRejected() {
        // AtomicBoolean: lambda không gán được biến cục bộ thường.
        AtomicBoolean ran = new AtomicBoolean();
        CurrentWorkspace.callIn(a, () -> transaction.execute(status -> {
            assertThatIllegalStateException()
                    .isThrownBy(() -> CurrentWorkspace.callIn(b, () -> {
                        ran.set(true);
                        return null;
                    }))
                    .withMessage("Cannot switch Workspace while a transaction is active");
            return null;
        }));
        // Bị từ chối TRƯỚC khi chạy: không câu lệnh nào kịp chạy với Workspace sai.
        assertThat(ran).isFalse();
    }

    @Test
    void N11_leavingWorkspaceInsideTransactionIsRejected() {
        // "Không thuộc Workspace" cũng là đổi: từ bước 4, PostgreSQL vẫn đang lọc theo A.
        CurrentWorkspace.callIn(a, () -> transaction.execute(status -> {
            assertThatIllegalStateException().isThrownBy(() -> CurrentWorkspace.callOutside(() -> null));
            return null;
        }));
    }

    @Test
    void N11_sameWorkspaceInsideTransactionIsAllowed() {
        UUID seen = CurrentWorkspace.callIn(a, () -> transaction.execute(
                status -> CurrentWorkspace.callIn(a, CurrentWorkspace::id)));
        assertThat(seen).isEqualTo(a);
    }

    @Test
    void N11_switchingBetweenTransactionsIsAllowed() {
        // Mẫu của bước 7 và của job nền: mỗi Workspace một transaction, nối tiếp nhau.
        UUID first = CurrentWorkspace.callIn(a, () -> transaction.execute(status -> CurrentWorkspace.id()));
        UUID second = CurrentWorkspace.callIn(b, () -> transaction.execute(status -> CurrentWorkspace.id()));
        assertThat(first).isEqualTo(a);
        assertThat(second).isEqualTo(b);
    }
}
