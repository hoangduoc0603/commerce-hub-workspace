package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import com.jayway.jsonpath.JsonPath;

import io.github.hoangduoc0603.commercehub.workspace.application.AccountService;
import io.github.hoangduoc0603.commercehub.workspace.application.CurrentWorkspace;
import io.github.hoangduoc0603.commercehub.workspace.application.MemberService;
import io.github.hoangduoc0603.commercehub.workspace.domain.Role;
import io.github.hoangduoc0603.commercehub.workspace.domain.Scope;
import jakarta.persistence.EntityManager;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.Callback;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.header.Header;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.kafka.autoconfigure.DefaultKafkaProducerFactoryCustomizer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

// Case 5 (docs/cases/05-transactional-outbox.md; ADR-0005, F1.2a, N12): thay đổi Member đã commit thì MemberChanged
// phải tới workspace.members, kể cả khi Kafka không nhận được vào lúc commit.
//
// Bơm lỗi ở biên client (KafkaOutage bên dưới): trong lúc "Kafka không nhận", mọi send() của producer do Boot tạo thất
// bại sau DELIVERY_TIMEOUT với TimeoutException, đúng như producer thật khi hết delivery.timeout.ms mà broker chưa ack.
// Record không tới broker. Kết quả giống pod bị kill giữa commit và gửi: dữ liệu đã commit, event không còn ở đâu cả.
// Vì vậy mọi lần gửi lên Kafka phải đi qua ProducerFactory của Boot (KafkaTemplate của Boot dùng nó).
//
// Đã thử và loại hai cách bơm lỗi bằng broker thật (2026-12-14):
// - docker pause: tiến trình broker đứng yên nhưng kernel vẫn nhận byte vào socket buffer. Sau khi unpause broker vẫn ghi
//   record mà producer đã báo lỗi (log "MemberChanged not sent" nhưng record có trên topic). Đáng nhớ: timeout ở
//   producer không có nghĩa là record không tới broker.
// - min.insync.replicas = 2 trên topic RF 1: Kafka 4.x lấy min(min.insync.replicas, RF), broker vẫn nhận.
//
// Context riêng (có @TestConfiguration lồng bên dưới), nên có PostgreSQL, PgBouncer và Kafka riêng: lỗi bơm ở đây
// không ảnh hưởng lớp test khác.
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class MemberChangedDeliveryTests {

    // Producer thật mặc định bỏ cuộc sau 120 s; rút xuống để test nhanh.
    private static final Duration DELIVERY_TIMEOUT = Duration.ofSeconds(3);
    // Kafka không nhận trong khoảng này: đủ để một bên gửi lại theo chu kỳ cỡ giây thử ít nhất một lần và thất bại.
    private static final Duration OUTAGE = Duration.ofSeconds(4);
    // Thời gian tối đa từ lúc Kafka nhận lại tới lúc event có trên topic.
    private static final Duration RECOVERY = Duration.ofSeconds(30);

    @Autowired
    MockMvcTester mvc;

    @Autowired
    AccountService accounts;

    @Autowired
    MemberService members;

    @Autowired
    ConsumerFactory<?, ?> consumerFactory;

    @Autowired
    KafkaOutage kafkaOutage;

    @Autowired
    MeterRegistry meters;

    @Autowired
    TransactionTemplate transaction;

    // Proxy dùng chung, gắn với transaction của luồng gọi.
    @Autowired
    EntityManager entityManager;

    private MemberEvents events;

    private final String owner = UUID.randomUUID().toString();
    private final String traceId = HexFormat.of().formatHex(randomBytes(16));

    @BeforeEach
    void setUp() {
        events = new MemberEvents(consumerFactory);
    }

    // Test đỏ giữa chừng không được để Kafka "chết" cho test sau.
    @AfterEach
    void endOutage() {
        kafkaOutage.end();
    }

    // Workspace tạo lúc Kafka không nhận: request vẫn 201 và không chờ Kafka; sau khi Kafka nhận lại thì event của Owner
    // có trên topic, vẫn thuộc trace của request đã gây ra nó (N12).
    @Test
    void ADR0005_workspaceCreatedWhileKafkaIsDownIsPublishedAfterRecovery() throws Exception {
        UUID workspaceId;
        kafkaOutage.start();
        try {
            long started = System.nanoTime();
            workspaceId = createWorkspace(owner);
            assertThat(Duration.ofNanos(System.nanoTime() - started))
                    .as("POST /v1/workspaces không chờ Kafka").isLessThan(DELIVERY_TIMEOUT);
            Thread.sleep(OUTAGE);
            // Metric độ trễ outbox thấy event đang chờ: đây là tín hiệu để cảnh báo khi Kafka chết lâu.
            assertThat(awaitGauge("workspace.member.outbox.pending", 1))
                    .as("số dòng outbox chờ gửi lúc Kafka chết").isGreaterThanOrEqualTo(1);
        } finally {
            kafkaOutage.end();
        }

        List<ConsumerRecord<String, String>> records =
                events.await(MemberEvents.key(workspaceId, accountOf(owner)), 1, RECOVERY);
        assertThat(records).as("MemberChanged của Owner sau khi Kafka nhận lại").isNotEmpty();
        ConsumerRecord<String, String> record = records.getLast();
        assertThat((List<String>) JsonPath.read(record.value(), "$.roles")).containsExactly("OWNER");
        assertThat(memberVersion(record)).isZero();
        Header traceparent = record.headers().lastHeader("traceparent");
        assertThat(traceparent).as("header traceparent").isNotNull();
        assertThat(new String(traceparent.value(), StandardCharsets.UTF_8))
                .as("cùng trace với request POST /v1/workspaces")
                .matches("00-" + traceId + "-[0-9a-f]{16}-01");
    }

    // Ba thay đổi liên tiếp của một Member lúc Kafka không nhận. Sau khi Kafka nhận lại: mọi version đều có trên topic,
    // và record CUỐI của key là bản mới nhất. Topic compact giữ record cuối của mỗi key; consumer mới đọc từ đầu chỉ
    // thấy bản đó. Trùng (at-least-once) thì chấp nhận được: consumer bỏ bản có version không lớn hơn bản đang giữ.
    @Test
    void F1_2a_changesCommittedWhileKafkaIsDownArePublishedWithNewestLast() throws Exception {
        UUID workspaceId = createWorkspace(owner);
        assertThat(events.await(MemberEvents.key(workspaceId, accountOf(owner)))).isNotEmpty();
        UUID operator = accountOf(UUID.randomUUID().toString());

        kafkaOutage.start();
        try {
            members.add(workspaceId, operator, Set.of(Role.OPERATOR), Scope.ALL, Scope.ALL);
            assertThat(change(workspaceId, operator, "\"0\"", "MANAGER")).hasStatus(HttpStatus.OK)
                    .hasHeader(HttpHeaders.ETAG, "\"1\"");
            assertThat(change(workspaceId, operator, "\"1\"", "ACCOUNTANT")).hasStatus(HttpStatus.OK)
                    .hasHeader(HttpHeaders.ETAG, "\"2\"");
            Thread.sleep(OUTAGE);
        } finally {
            kafkaOutage.end();
        }

        List<ConsumerRecord<String, String>> records =
                events.await(MemberEvents.key(workspaceId, operator), 3, RECOVERY);
        List<Long> versions = records.stream().map(MemberChangedDeliveryTests::memberVersion).toList();
        assertThat(versions).as("version của các record theo thứ tự trên partition").contains(0L, 1L, 2L);
        assertThat(versions.getLast()).as("record cuối của key").isEqualTo(2L);
        assertThat((List<String>) JsonPath.read(records.getLast().value(), "$.roles")).containsExactly("ACCOUNTANT");
    }

    // Transaction T1 bắt đầu và ghi xong TRƯỚC, nhưng commit SAU transaction T2. Event của T2 lên topic trong lúc T1
    // còn mở; event của T1 vẫn phải lên topic sau khi T1 commit. Kafka luôn nhận trong test này.
    // (Xanh với bản dual-write hiện tại; phải giữ xanh sau khi đổi.)
    @Test
    void ADR0005_eventOfTransactionThatCommitsLateIsStillPublished() throws Exception {
        UUID workspaceId = createWorkspace(owner);
        assertThat(events.await(MemberEvents.key(workspaceId, accountOf(owner)))).isNotEmpty();
        UUID lateMember = accountOf(UUID.randomUUID().toString());
        CountDownLatch written = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> late = executor.submit(() -> CurrentWorkspace.callIn(workspaceId, () ->
                    transaction.execute(status -> {
                        members.add(workspaceId, lateMember, Set.of(Role.OPERATOR), Scope.ALL, Scope.ALL);
                        // Mọi thứ T1 định ghi đã xuống PostgreSQL (chưa commit), dù ghi bằng JPA hay JDBC.
                        entityManager.flush();
                        written.countDown();
                        await(commit);
                        return null;
                    })));
            assertThat(written.await(10, TimeUnit.SECONDS)).as("T1 đã ghi").isTrue();

            // T2 bắt đầu sau, commit trước, và event của nó đã lên topic.
            String other = UUID.randomUUID().toString();
            UUID otherWorkspace = createWorkspace(other);
            assertThat(events.await(MemberEvents.key(otherWorkspace, accountOf(other))))
                    .as("event của T2").isNotEmpty();

            commit.countDown();
            late.get(10, TimeUnit.SECONDS);
        }

        assertThat(events.await(MemberEvents.key(workspaceId, lateMember), 1, RECOVERY))
                .as("event của T1, commit sau T2").isNotEmpty();
    }

    private UUID createWorkspace(String subject) throws Exception {
        MvcTestResult created = mvc.post().uri("/v1/workspaces")
                .with(jwt().jwt(token -> token.subject(subject).claim("email", "delivery-owner@shop.vn")))
                .header("traceparent", "00-" + traceId + "-00f067aa0ba902b7-01")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Cửa hàng giao event\"}")
                .exchange();
        assertThat(created).hasStatus(HttpStatus.CREATED);
        return UUID.fromString(JsonPath.read(created.getResponse().getContentAsString(), "$.id"));
    }

    // Owner (this.owner) đổi Role của một Member qua API; Scope giữ là tất cả.
    private MvcTestResult change(UUID workspaceId, UUID accountId, String ifMatch, String role) {
        return mvc.put().uri("/v1/workspaces/{id}/members/{accountId}", workspaceId, accountId)
                .header("X-Workspace-Id", workspaceId.toString())
                .header(HttpHeaders.IF_MATCH, ifMatch)
                .with(jwt().jwt(token -> token.subject(owner).claim("email", "delivery-owner@shop.vn")))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"roles": ["%s"],
                         "shopScope": {"all": true, "ids": []},
                         "warehouseScope": {"all": true, "ids": []}}""".formatted(role))
                .exchange();
    }

    private UUID accountOf(String subject) {
        return CurrentWorkspace.callOutside(() -> accounts.me(subject, "delivery-owner@shop.vn").getId());
    }

    // Giá trị gauge khi đã đạt atLeast, hoặc giá trị cuối cùng sau RECOVERY. Relay cập nhật gauge sau mỗi lần quét, mà một
    // lần quét lúc Kafka chết mất DELIVERY_TIMEOUT: không đọc ngay một lần.
    private double awaitGauge(String name, double atLeast) throws InterruptedException {
        long deadline = System.nanoTime() + RECOVERY.toNanos();
        double value = meters.get(name).gauge().value();
        while (value < atLeast && System.nanoTime() < deadline) {
            Thread.sleep(100);
            value = meters.get(name).gauge().value();
        }
        return value;
    }

    private static long memberVersion(ConsumerRecord<String, String> record) {
        return ((Number) JsonPath.read(record.value(), "$.memberVersion")).longValue();
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(20, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Test did not release the transaction");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        ThreadLocalRandom.current().nextBytes(bytes);
        return bytes;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class KafkaOutageConfiguration {

        @Bean
        KafkaOutage kafkaOutage() {
            return new KafkaOutage();
        }

        // Bọc mọi Producer mà ProducerFactory của Boot tạo ra (KafkaTemplate của Boot dùng factory này).
        @Bean
        DefaultKafkaProducerFactoryCustomizer kafkaOutageInjector(KafkaOutage outage) {
            return factory -> addTo(factory, outage);
        }

        private static <K, V> void addTo(DefaultKafkaProducerFactory<K, V> factory, KafkaOutage outage) {
            factory.addPostProcessor(outage::wrap);
        }
    }

    // Lúc bật: send() không chuyển record cho producer thật, và sau DELIVERY_TIMEOUT thì báo TimeoutException qua cả
    // callback lẫn Future, như producer thật làm khi record hết hạn trong buffer. Các method khác đi thẳng tới producer
    // thật.
    static final class KafkaOutage {

        private volatile boolean active;

        void start() {
            active = true;
        }

        void end() {
            active = false;
        }

        @SuppressWarnings("unchecked")
        <K, V> Producer<K, V> wrap(Producer<K, V> real) {
            return (Producer<K, V>) Proxy.newProxyInstance(Producer.class.getClassLoader(),
                    new Class<?>[] {Producer.class}, (proxy, method, args) -> {
                        if (active && method.getName().equals("send")) {
                            return expireLater((ProducerRecord<?, ?>) args[0],
                                    args.length > 1 ? (Callback) args[1] : null);
                        }
                        try {
                            return method.invoke(real, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
        }

        private static Future<RecordMetadata> expireLater(ProducerRecord<?, ?> record, Callback callback) {
            CompletableFuture<RecordMetadata> result = new CompletableFuture<>();
            TimeoutException expired = new TimeoutException("Expiring 1 record(s) for " + record.topic()
                    + ": injected by MemberChangedDeliveryTests (Kafka not accepting)");
            CompletableFuture.delayedExecutor(DELIVERY_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).execute(() -> {
                if (callback != null) {
                    callback.onCompletion(null, expired);
                }
                result.completeExceptionally(expired);
            });
            return result;
        }
    }
}
