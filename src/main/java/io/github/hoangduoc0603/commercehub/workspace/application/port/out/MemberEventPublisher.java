package io.github.hoangduoc0603.commercehub.workspace.application.port.out;

// Port phát event (ADR-0005): use case gọi publish() BÊN TRONG transaction. G1 gửi lên Kafka; G2 thay bằng ghi dòng
// outbox trong cùng transaction, chỗ gọi giữ nguyên.
public interface MemberEventPublisher {

    void publish(MemberChanged event);
}
