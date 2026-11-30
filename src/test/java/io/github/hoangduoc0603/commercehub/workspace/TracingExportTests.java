package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// G0-30 bước 3 (N12): span rời khỏi pod qua OTLP HTTP và mang danh tính service.name/service.namespace.
// RANDOM_PORT: span HTTP server do filter MVC tạo trên Tomcat thật, đúng đường request trên lab.
// TestJwtConfiguration để gọi GET /v1/me bằng token thật trong cùng context (span JDBC, dòng log).
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, TestJwtConfiguration.class, TestSpanExporterConfiguration.class})
// Bắt stdout để nối dòng log của request với trace của nó (bước 8). Không đổi khóa cache context.
@ExtendWith(OutputCaptureExtension.class)
class TracingExportTests {

    record OtlpRequest(String method, String path, String contentType, byte[] body) {}

    // Collector giả: HttpServer của JDK, cổng 0 = hệ điều hành chọn cổng trống. Ghi lại mọi request rồi trả 200
    // để exporter coi là gửi thành công (không retry, không log lỗi).
    static final BlockingQueue<OtlpRequest> collectorRequests = new LinkedBlockingQueue<>();
    static final HttpServer fakeCollector = startFakeCollector();

    static HttpServer startFakeCollector() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/", exchange -> {
                byte[] body = exchange.getRequestBody().readAllBytes();
                collectorRequests.add(new OtlpRequest(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                        exchange.getRequestHeaders().getFirst("Content-Type"), body));
                exchange.sendResponseHeaders(200, -1);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // Đúng property bước 7 đặt trên lab (qua env). @DynamicPropertySource chạy TRƯỚC khi Boot đánh giá điều kiện bean,
    // nên @ConditionalOnProperty(endpoint) của exporter OTLP thấy được. DynamicPropertyRegistrar (dùng trong
    // TestcontainersConfiguration) chạy muộn hơn: đặt ở đó thì exporter không được tạo (cùng bẫy với spring.flyway.enabled).
    @DynamicPropertySource
    static void otlpEndpoint(DynamicPropertyRegistry registry) {
        registry.add("management.opentelemetry.tracing.export.otlp.endpoint",
                () -> "http://localhost:" + fakeCollector.getAddress().getPort() + "/v1/traces");
    }

    @AfterAll
    static void stopFakeCollector() {
        fakeCollector.stop(0);
    }

    @LocalServerPort
    int serverPort;

    @Autowired
    InMemorySpanExporter spans;

    // Bean Boot tạo cho OTel SDK. forceFlush() ép BatchSpanProcessor gửi ngay thay vì chờ tới 5 s.
    @Autowired
    SdkTracerProvider tracerProvider;

    // Bean của TestJwtConfiguration (đã có trong @Import): ký token thật, đi qua JwtDecoder thật của Boot.
    @Autowired
    TestJwts jwts;

    // Context dùng chung giữa các test của class: xóa span và request cũ để mỗi test chỉ thấy của mình.
    @BeforeEach
    void reset() {
        spans.reset();
        collectorRequests.clear();
    }

    RestTestClient client() {
        return RestTestClient.bindToServer().baseUrl("http://localhost:" + serverPort).build();
    }

    void get(String path) {
        client().get().uri(path).exchange().expectStatus().isOk();
    }

    // Lần gọi đầu của một sub mới, qua đúng đường của lab: Tomcat thật, Security với token ký thật, INSERT qua PgBouncer.
    void firstMeCall(String subject, String email) {
        client().get().uri("/v1/me")
                .header(HttpHeaders.AUTHORIZATION,
                        "Bearer " + jwts.sign(jwts.validClaims().subject(subject).claim("email", email).build()))
                .exchange().expectStatus().isOk();
    }

    // Span server kết thúc khi filter MVC đóng Observation, có thể SAU lúc client đã nhận response.
    // Vì vậy flush rồi đọc lặp lại tới 5 s, thay vì flush một lần rồi kết luận "không có span".
    SpanData serverSpan() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            tracerProvider.forceFlush().join(5, TimeUnit.SECONDS);
            List<SpanData> server = spans.getFinishedSpanItems().stream()
                    .filter(s -> s.getKind() == SpanKind.SERVER).toList();
            if (!server.isEmpty()) {
                return server.getFirst();
            }
            Thread.sleep(50);
        }
        throw new AssertionError("không có span SERVER nào sau 5 s");
    }

    @Test
    void N12_serverSpanCarriesResourceAttributes() throws InterruptedException {
        get("/livez");
        SpanData span = serverSpan();
        // Resource gắn cho cả SDK, không cho từng span: Tempo lọc theo service.name, Grafana gom theo service.namespace.
        assertThat(span.getResource().getAttribute(AttributeKey.stringKey("service.name"))).isEqualTo("workspace");
        // Thiếu khóa này thì Collector (k8sattributes) tự điền bằng tên namespace K8s: "workspace", không phải commerce-hub.
        assertThat(span.getResource().getAttribute(AttributeKey.stringKey("service.namespace"))).isEqualTo("commerce-hub");
    }

    @Test
    void N12_spansAreExportedToCollectorOverOtlpHttp() throws InterruptedException {
        get("/livez");
        // Chờ span có trong bộ nhớ: forceFlush đã chạy, nên exporter OTLP cũng đã gửi lô của nó.
        serverSpan();
        OtlpRequest request = collectorRequests.poll(5, TimeUnit.SECONDS);
        assertThat(request).as("Collector giả không nhận request OTLP nào").isNotNull();
        // Hợp đồng OTLP/HTTP: POST protobuf tới /v1/traces. Collector trên lab (cổng 4318) nhận đúng dạng này.
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo("/v1/traces");
        assertThat(request.contentType()).isEqualTo("application/x-protobuf");
    }

    @Test
    void N12_accountInsertIsDbSpanInsideHttpServerSpan() throws InterruptedException {
        String subject = UUID.randomUUID().toString();
        // Chữ thường và duy nhất: chuẩn hóa (BR-01) không đổi chuỗi này, nên doesNotContain bên dưới tìm đúng giá trị
        // đã gửi xuống DB.
        String email = "seller-" + subject + "@example.com";
        firstMeCall(subject, email);

        // Span DB kết thúc TRƯỚC span server, nên có span server trong bộ nhớ là đã có đủ span DB.
        SpanData server = serverSpan();
        List<SpanData> all = spans.getFinishedSpanItems();
        List<String> clientSpanNames = all.stream()
                .filter(s -> s.getKind() == SpanKind.CLIENT).map(SpanData::getName).toList();

        // Tìm theo thuộc tính semconv, không theo tên span: tên ("INSERT account SELECT") do thư viện tự tóm tắt.
        // Câu này là native query của AccountJpaRepository: proxy nằm dưới Hibernate nên vẫn thấy.
        SpanData insert = all.stream()
                .filter(s -> s.getKind() == SpanKind.CLIENT)
                .filter(s -> "INSERT".equals(s.getAttributes().get(AttributeKey.stringKey("db.operation.name"))))
                .findFirst()
                .orElseThrow(() -> new AssertionError("không có span DB INSERT; span CLIENT hiện có: " + clientSpanNames));

        // Cùng trace và nằm DƯỚI span HTTP (tổ tiên, không nhất thiết là cha trực tiếp: giữa hai span còn span của
        // Spring Security).
        assertThat(insert.getTraceId()).isEqualTo(server.getTraceId());
        assertThat(ancestorIds(insert, all)).contains(server.getSpanId());
        assertThat(insert.getAttributes().get(AttributeKey.stringKey("db.system.name"))).isEqualTo("postgresql");
        // SQL có dấu ?, KHÔNG có giá trị: email và sub không được vào Tempo.
        assertThat(insert.getAttributes().get(AttributeKey.stringKey("db.query.text")))
                .contains("?")
                .doesNotContain(email)
                .doesNotContain(subject);
        // Chỉ connection và query (jdbc.includes): span result-set thêm số span mà không thêm thông tin.
        assertThat(clientSpanNames).doesNotContain("result-set");
    }

    @Test
    void N12_N11_accountCreatedLogLineCarriesTraceIdButNotEmail(CapturedOutput output) throws InterruptedException {
        String subject = UUID.randomUUID().toString();
        String email = "seller-" + subject + "@example.com";
        firstMeCall(subject, email);
        SpanData server = serverSpan();

        // Dòng log mang đúng traceId của trace này: tìm trên Loki bằng trace_id ra nó, và từ nó mở được trace.
        String logLine = output.getOut().lines().filter(l -> l.contains("Account created")).findFirst().orElseThrow();
        JsonNode log = JsonMapper.shared().readTree(logLine);
        assertThat(log.path("traceId").asString()).isEqualTo(server.getTraceId());
        // Quét TOÀN BỘ log của test, không chỉ dòng trên: PII có thể lọt qua dòng khác (SQL, exception).
        assertThat(output.getOut()).doesNotContain(email).doesNotContain(subject);
    }

    // Đi ngược parentSpanId tới gốc. Set.add trả false khi gặp lại id, nên vòng lặp không thể chạy mãi.
    static Set<String> ancestorIds(SpanData span, List<SpanData> all) {
        Map<String, SpanData> byId = new HashMap<>();
        all.forEach(s -> byId.put(s.getSpanId(), s));
        Set<String> ancestors = new HashSet<>();
        SpanData current = byId.get(span.getParentSpanId());
        while (current != null && ancestors.add(current.getSpanId())) {
            current = byId.get(current.getParentSpanId());
        }
        return ancestors;
    }
}
