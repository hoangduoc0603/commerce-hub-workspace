package io.github.hoangduoc0603.commercehub.workspace.adapter.in.scheduling;

import io.github.hoangduoc0603.commercehub.workspace.adapter.out.messaging.MemberOutboxRelay;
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
    private final MemberOutboxRelay memberOutboxRelay;

    ScheduledJobs(IdempotencyKeyCleanup idempotencyKeyCleanup, MemberOutboxRelay memberOutboxRelay) {
        this.idempotencyKeyCleanup = idempotencyKeyCleanup;
        this.memberOutboxRelay = memberOutboxRelay;
    }

    // Case 5: gửi MemberChanged từ outbox. fixedDelay (không fixedRate): lần sau bắt đầu 500 ms SAU khi lần trước xong,
    // nên khi Kafka chết các lần quét không chồng lên nhau. Độ trễ thêm của event tối đa khoảng 500 ms. Mọi pod đều chạy,
    // khóa advisory trong relay chọn một pod mỗi lần; pod kia chỉ tốn một câu SELECT.
    @Scheduled(fixedDelay = 500)
    void relayMemberOutbox() {
        memberOutboxRelay.drain();
    }

    // Cron theo giờ đồng hồ (phút 0 mỗi giờ), không dùng fixedDelay: pod khởi động lại thường xuyên (deploy) thì
    // fixedDelay/initialDelay đếm lại từ đầu và job có thể không bao giờ chạy. Lỗi thì scheduler log rồi chạy lần sau.
    @Scheduled(cron = "@hourly")
    void deleteExpiredIdempotencyKeys() {
        idempotencyKeyCleanup.deleteExpired();
    }
}
