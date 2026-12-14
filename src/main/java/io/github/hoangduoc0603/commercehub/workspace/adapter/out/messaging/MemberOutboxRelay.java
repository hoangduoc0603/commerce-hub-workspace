package io.github.hoangduoc0603.commercehub.workspace.adapter.out.messaging;

import io.github.hoangduoc0603.commercehub.workspace.application.CurrentWorkspace;
import io.github.hoangduoc0603.commercehub.workspace.application.port.out.MemberChanged;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

// Case 5: polling publisher. Đọc member_outbox theo id, gửi từng dòng lên workspace.members, chờ broker ack, xóa dòng đã
// gửi. Lịch chạy ở ScheduledJobs. Giao hàng at-least-once: chết sau khi broker ack mà trước khi commit lệnh xóa thì dòng
// được gửi lại; consumer bỏ bản trùng nhờ memberVersion (version guard, ADR-0008).
@Component
public class MemberOutboxRelay {
    private static final Logger log = LoggerFactory.getLogger(MemberOutboxRelay.class);

    static final String TOPIC = "workspace.members";

    // Một lần quét gửi tối đa chừng này dòng rồi commit lệnh xóa. Nhỏ để transaction ngắn; drain() quét tiếp nếu đầy.
    static final int BATCH_SIZE = 100;

    // Chờ ack của mỗi record. Ngắn hơn delivery.timeout.ms (mặc định 120 s) để transaction của relay không mở cả phút
    // khi Kafka chết. Hết giờ mà record vẫn tới broker sau đó thì lần quét sau gửi lại: trùng, không mất.
    static final Duration SEND_TIMEOUT = Duration.ofSeconds(10);

    // Khóa advisory dạng hai số int: không gian khóa riêng với khóa một số bigint của JdbcIdempotencyKeyRepository
    // (tài liệu PostgreSQL: hai dạng khóa không đè nhau). 0x6f757462 là "outb".
    private static final int LOCK_CLASS = 0x6f757462;
    private static final int LOCK_MEMBER_OUTBOX = 1;

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final KafkaTemplate<String, Object> kafka;
    private final TransactionTemplate transaction;
    private final Tracer tracer;
    private final Propagator propagator;

    private final AtomicLong pending = new AtomicLong();
    private final AtomicLong oldestAgeSeconds = new AtomicLong();

    MemberOutboxRelay(JdbcClient jdbc, JsonMapper json, KafkaTemplate<String, Object> kafka,
                      TransactionTemplate transaction, Tracer tracer, Propagator propagator, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.json = json;
        this.kafka = kafka;
        this.transaction = transaction;
        this.tracer = tracer;
        this.propagator = propagator;
        // Độ trễ outbox: số dòng chờ gửi và tuổi dòng cũ nhất. Kafka chết hoặc relay kẹt thì tuổi tăng đều, cảnh báo
        // theo tuổi (ví dụ > 60 s) chứ không theo số dòng: ít thay đổi Member thì số dòng nhỏ mà vẫn có thể kẹt.
        Gauge.builder("workspace.member.outbox.pending", pending, AtomicLong::get)
                .description("MemberChanged rows waiting in member_outbox")
                .register(meters);
        Gauge.builder("workspace.member.outbox.oldest.age", oldestAgeSeconds, AtomicLong::get)
                .description("Age of the oldest MemberChanged row waiting in member_outbox")
                .baseUnit("seconds")
                .register(meters);
    }

    // Quét tới khi một lần quét không còn đầy (hết việc), gửi lỗi, hoặc pod khác đang giữ quyền relay.
    public void drain() {
        int sent;
        do {
            sent = relayBatch();
        } while (sent == BATCH_SIZE);
    }

    // Trả số dòng đã gửi và xóa trong lần quét này.
    int relayBatch() {
        // Bảng toàn cục, chạy ngoài Workspace (hook RLS của ADR-0010 bắt phải khai báo).
        Integer sent = CurrentWorkspace.callOutside(() -> transaction.execute(status -> {
            int count = 0;
            // Một relay tại một thời điểm, dù có bao nhiêu pod. Hai relay song song (kể cả với FOR UPDATE SKIP LOCKED)
            // thì version 1 và 2 của cùng Member có thể rơi vào hai pod, pod giữ version 2 gửi trước: topic compacted giữ
            // bản tới sau, tức version 1 cũ. Khóa _xact_ tự nhả khi commit, rollback hoặc mất connection (pod chết),
            // không có thời hạn thuê phải canh, và dùng được qua PgBouncer transaction mode.
            if (tryLead()) {
                count = sendAndDelete();
            }
            refreshLag();
            return count;
        }));
        return sent == null ? 0 : sent;
    }

    private boolean tryLead() {
        return jdbc.sql("select pg_try_advisory_xact_lock(?, ?)")
                .params(LOCK_CLASS, LOCK_MEMBER_OUTBOX)
                .query(Boolean.class)
                .single();
    }

    private int sendAndDelete() {
        List<Row> rows = jdbc.sql("""
                        select id, event_key, payload::text as payload, traceparent
                        from member_outbox order by id limit ?""")
                .param(BATCH_SIZE)
                .query(Row.class)
                .list();
        List<Long> sent = new ArrayList<>(rows.size());
        for (Row row : rows) {
            try {
                send(row);
            } catch (InterruptedException e) {
                // Pod đang tắt. Xóa phần đã gửi, phần còn lại lần sau (hoặc pod khác) gửi.
                Thread.currentThread().interrupt();
                break;
            } catch (ExecutionException | TimeoutException | RuntimeException e) {
                // Dừng ở dòng đầu tiên lỗi, KHÔNG gửi tiếp các dòng sau: dòng sau có thể là version mới hơn của cùng
                // Member, gửi nó trước thì thứ tự trên partition đảo. Lần quét sau bắt đầu lại từ chính dòng này.
                log.warn("MemberChanged outbox send failed, will retry outboxId={} key={}", row.id(), row.eventKey(), e);
                break;
            }
            sent.add(row.id());
        }
        if (!sent.isEmpty()) {
            jdbc.sql("delete from member_outbox where id = any(?)")
                    .param(sent.toArray(Long[]::new))
                    .update();
        }
        return sent.size();
    }

    // Gửi một dòng và chờ broker ack (acks=all). Gửi tuần tự từng dòng: chậm hơn gửi cả lô rồi chờ, nhưng khi một dòng
    // lỗi thì chắc chắn không có dòng nào phía sau đã lên broker. MemberChanged ít (tối đa 50 Member mỗi Workspace),
    // nên một round-trip mỗi event là đủ.
    private void send(Row row) throws InterruptedException, ExecutionException, TimeoutException {
        MemberChanged event = json.readValue(row.payload(), MemberChanged.class);
        // Span con của request đã gây ra event: KafkaTemplate (observation-enabled) lấy span đang chạy làm cha của span
        // producer và ghi traceparent của nó vào header, nên consumer thấy cùng trace ID với request (N12).
        // Không có traceparent (publish ngoài request) thì span con của span đang chạy (job định kỳ).
        Span.Builder builder = row.traceparent() == null
                ? tracer.spanBuilder()
                : propagator.extract(Map.of("traceparent", row.traceparent()), Map::get);
        Span span = builder.name("member-outbox send").start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
            kafka.send(TOPIC, row.eventKey(), event).get(SEND_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException | TimeoutException | RuntimeException e) {
            span.error(e);
            throw e;
        } finally {
            span.end();
        }
    }

    private void refreshLag() {
        jdbc.sql("""
                        select count(*) as pending,
                               coalesce(extract(epoch from now() - min(created_at)), 0)::bigint as oldest
                        from member_outbox""")
                .query(rs -> {
                    pending.set(rs.getLong("pending"));
                    oldestAgeSeconds.set(rs.getLong("oldest"));
                });
    }

    record Row(long id, String eventKey, String payload, String traceparent) {
    }
}
