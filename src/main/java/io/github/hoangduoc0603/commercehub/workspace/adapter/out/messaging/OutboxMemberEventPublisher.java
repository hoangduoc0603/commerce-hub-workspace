package io.github.hoangduoc0603.commercehub.workspace.adapter.out.messaging;

import io.github.hoangduoc0603.commercehub.workspace.application.port.out.MemberChanged;
import io.github.hoangduoc0603.commercehub.workspace.application.port.out.MemberEventPublisher;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

import java.util.HashMap;
import java.util.Map;

// Case 5 (ADR-0005, F1.2a, N11): ghi MemberChanged vào bảng member_outbox trong CÙNG transaction với thay đổi Member,
// thay cho gửi Kafka sau commit (dual-write G1). Gửi thật do MemberOutboxRelay làm sau.
// - Commit thành công thì chắc chắn có dòng outbox, Kafka sống hay chết lúc đó không quan trọng.
// - Commit lỗi thì dòng outbox rollback cùng Member: không có event ma.
// Chỗ gọi publish() trong MemberService, WorkspaceService không đổi: chỉ thay implementation của port.
@Component
class OutboxMemberEventPublisher implements MemberEventPublisher {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Tracer tracer;
    private final Propagator propagator;

    OutboxMemberEventPublisher(JdbcClient jdbc, JsonMapper json, Tracer tracer, Propagator propagator) {
        this.jdbc = jdbc;
        this.json = json;
        this.tracer = tracer;
        this.propagator = propagator;
    }

    @Override
    public void publish(MemberChanged event) {
        // Không có transaction thì INSERT tự commit một mình: dòng outbox không còn gắn với thay đổi Member nào, đúng
        // cái lỗi mà outbox sinh ra để chặn. Báo lỗi ngay ở nơi gọi sai.
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("MemberChanged must be published inside a transaction");
        }
        // JdbcClient và JPA cùng một connection: JpaTransactionManager đưa connection của EntityManager cho
        // DataSourceUtils, nên câu INSERT này nằm trong transaction của use case (cùng cơ chế JdbcIdempotencyKeyRepository).
        jdbc.sql("insert into member_outbox (event_key, payload, traceparent) values (?, ?::jsonb, ?)")
                .params(event.key(), json.writeValueAsString(event), currentTraceparent())
                .update();
    }

    // traceparent W3C của span đang chạy (span HTTP của request). Relay dựng lại trace này khi gửi (N12).
    private String currentTraceparent() {
        Span span = tracer.currentSpan();
        if (span == null) {
            return null;
        }
        Map<String, String> carrier = new HashMap<>();
        propagator.inject(span.context(), carrier, Map::put);
        return carrier.get("traceparent");
    }
}
