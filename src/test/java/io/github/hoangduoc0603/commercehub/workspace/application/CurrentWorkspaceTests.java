package io.github.hoangduoc0603.commercehub.workspace.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.io.IOException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.Test;

// Unit test thuần Java: không Spring, không Docker. Phần liên quan transaction ở CurrentWorkspaceTransactionTests.
class CurrentWorkspaceTests {

    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();

    @Test
    void N11_readingWithoutDeclarationFails() {
        assertThatIllegalStateException().isThrownBy(CurrentWorkspace::declared)
                .withMessageStartingWith("No Workspace declared");
        assertThatIllegalStateException().isThrownBy(CurrentWorkspace::id)
                .withMessageStartingWith("No Workspace declared");
    }

    @Test
    void N11_callInBindsWorkspaceOnlyInsideTheCall() {
        UUID seen = CurrentWorkspace.callIn(a, CurrentWorkspace::id);
        assertThat(seen).isEqualTo(a);
        // Ra khỏi khối là hết giá trị, không cần finally { remove(); } như ThreadLocal.
        assertThatIllegalStateException().isThrownBy(CurrentWorkspace::declared);
    }

    @Test
    void N11_callOutsideIsDeclaredButHasNoId() {
        Optional<UUID> declared = CurrentWorkspace.callOutside(CurrentWorkspace::declared);
        assertThat(declared).isEmpty();
        // Code cần Workspace mà chạy ở chế độ này là bug: báo lỗi thay vì trả null.
        assertThatIllegalStateException()
                .isThrownBy(() -> CurrentWorkspace.callOutside(CurrentWorkspace::id))
                .withMessageStartingWith("Not inside a Workspace");
    }

    @Test
    void N11_nestedCallRestoresOuterWorkspace() {
        CurrentWorkspace.callIn(a, () -> {
            UUID inner = CurrentWorkspace.callIn(b, CurrentWorkspace::id);
            assertThat(inner).isEqualTo(b);
            // Khối trong kết thúc thì giá trị của khối ngoài có hiệu lực lại.
            assertThat(CurrentWorkspace.id()).isEqualTo(a);
            return null;
        });
    }

    @Test
    void N11_bindingIsClearedAndExceptionTypeIsKeptWhenWorkFails() {
        // IOException là checked exception: đi qua callIn vẫn giữ nguyên kiểu, không bị bọc.
        assertThatExceptionOfType(IOException.class).isThrownBy(() -> CurrentWorkspace.callIn(a, () -> {
            throw new IOException("boom");
        }));
        assertThatIllegalStateException().isThrownBy(CurrentWorkspace::declared);
    }

    @Test
    void N11_otherThreadDoesNotInheritWorkspace() throws Exception {
        // Executor chạy việc trên luồng khác. Luồng đó chưa khai báo nên báo lỗi, không dùng nhầm Workspace của ai.
        Callable<Boolean> declaredInOtherThread = () -> {
            try {
                CurrentWorkspace.declared();
                return true;
            } catch (IllegalStateException ex) {
                return false;
            }
        };
        boolean inherited = CurrentWorkspace.callIn(a, () -> {
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                return executor.submit(declaredInOtherThread).get();
            }
        });
        assertThat(inherited).isFalse();
    }

    @Test
    void N11_nullWorkspaceIsRejected() {
        assertThatNullPointerException().isThrownBy(() -> CurrentWorkspace.callIn(null, () -> "never"))
                .withMessage("workspaceId");
    }
}
