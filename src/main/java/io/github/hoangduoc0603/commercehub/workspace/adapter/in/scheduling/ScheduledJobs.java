package io.github.hoangduoc0603.commercehub.workspace.adapter.in.scheduling;

import io.github.hoangduoc0603.commercehub.workspace.application.IdempotencyKeyCleanup;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

// Job nền của service. Chỉ bật ở pod phục vụ request: profile migrate (Job PreSync) không có web server, và scheduler
// giữ JVM sống nên Job không thoát (application-migrate.yaml, MigrateProfileTests kiểm). Điều kiện tắt cả
// @EnableScheduling, vì @Import của một @Configuration bị bỏ qua cũng bị bỏ qua.
// Không dùng @Profile("!migrate"), cùng lý do với SecurityConfig: lý do thật là "không web thì không job nền".
@ConditionalOnWebApplication(type = Type.SERVLET)
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class ScheduledJobs {

    private final IdempotencyKeyCleanup idempotencyKeyCleanup;

    ScheduledJobs(IdempotencyKeyCleanup idempotencyKeyCleanup) {
        this.idempotencyKeyCleanup = idempotencyKeyCleanup;
    }

    // Cron theo giờ đồng hồ (phút 0 mỗi giờ), không dùng fixedDelay: pod khởi động lại thường xuyên (deploy) thì
    // fixedDelay/initialDelay đếm lại từ đầu và job có thể không bao giờ chạy. Lỗi thì scheduler log rồi chạy lần sau.
    @Scheduled(cron = "@hourly")
    void deleteExpiredIdempotencyKeys() {
        idempotencyKeyCleanup.deleteExpired();
    }
}
