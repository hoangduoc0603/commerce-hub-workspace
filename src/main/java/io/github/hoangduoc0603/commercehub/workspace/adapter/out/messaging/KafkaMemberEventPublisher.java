package io.github.hoangduoc0603.commercehub.workspace.adapter.out.messaging;

import io.github.hoangduoc0603.commercehub.workspace.application.port.out.MemberChanged;
import io.github.hoangduoc0603.commercehub.workspace.application.port.out.MemberEventPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionSynchronizationManager;

// Gửi MemberChanged lên workspace.members SAU KHI transaction commit (G1-07, ADR-0005: cố ý dual-write ở G1).
// Commit lỗi thì không gửi gì (không có event ma). Đổi lại: crash hoặc Kafka lỗi giữa commit và gửi thì mất event,
// vá bằng lệnh phát lại (bước 5). G2 thay class này bằng bản ghi outbox, chỗ gọi publish() giữ nguyên.
@Component
class KafkaMemberEventPublisher implements MemberEventPublisher {
    private static final Logger log = LoggerFactory.getLogger(KafkaMemberEventPublisher.class);

    static final String TOPIC = "workspace.members";

    private final ApplicationEventPublisher applicationEvents;
    // KafkaTemplate do Boot tạo từ spring.kafka.producer.*: value là Object, JacksonJsonSerializer ghi thành JSON.
    private final KafkaTemplate<String, Object> kafka;

    KafkaMemberEventPublisher(ApplicationEventPublisher applicationEvents, KafkaTemplate<String, Object> kafka) {
        this.applicationEvents = applicationEvents;
        this.kafka = kafka;
    }

    // Chỉ xếp event vào transaction đang chạy; chưa gửi gì.
    @Override
    public void publish(MemberChanged event) {
        // Cùng điều kiện mà @TransactionalEventListener dùng để gắn vào transaction. Không có transaction thì listener
        // bên dưới mặc định BỎ event mà không báo (fallbackExecution = false): lỗi ngay ở đây thay vì mất event âm thầm.
        if (!TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("MemberChanged must be published inside a transaction");
        }
        applicationEvents.publishEvent(event);
    }

    // Spring gọi sau khi COMMIT thành công, trên chính thread của request; rollback thì không gọi. phase mặc định đã là
    // AFTER_COMMIT, ghi rõ cho dễ đọc. Transaction đã đóng: không đọc DB ở đây.
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void send(MemberChanged event) {
        // send() trả về ngay; broker ack (hoặc lỗi sau khi producer đã retry hết delivery.timeout.ms) tới sau, trên
        // thread I/O của producer. Lỗi chỉ ghi log: dữ liệu đã commit, response vẫn thành công.
        kafka.send(TOPIC, event.key(), event).whenComplete((result, ex) -> {
            if (ex != null) {
                // Chỉ ID và version, không ghi Role, Scope. Vá bằng lệnh phát lại (bước 5).
                log.error("MemberChanged not sent workspaceId={} accountId={} memberVersion={}",
                        event.workspaceId(), event.accountId(), event.memberVersion(), ex);
            }
        });
    }
}
