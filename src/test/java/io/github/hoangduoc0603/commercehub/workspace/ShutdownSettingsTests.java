package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.context.LifecycleProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

// Kiểm giá trị Boot đã bind, không kiểm chuỗi trong application.yaml: đặt sai chỗ thì test đỏ (zero-downtime.md).
// Không đo thời gian dừng thật: việc đó làm khi rollout dưới tải.
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ShutdownSettingsTests {

    @Autowired
    LifecycleProperties lifecycle;

    @Test
    void shutdownPhaseTimeoutIsTwentySeconds() {
        assertThat(lifecycle.getTimeoutPerShutdownPhase()).isEqualTo(Duration.ofSeconds(20));
    }
}
