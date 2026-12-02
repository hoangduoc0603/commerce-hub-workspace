package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;
// jwt(): đặt sẵn JwtAuthenticationToken vào SecurityContext, không qua JwtDecoder (JwtAuthenticationTests kiểm).
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.jayway.jsonpath.JsonPath;

import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// Workspace của request vào log (MDC, khóa workspace_id) và span HTTP (attribute workspace_id), arc42 8.2,
// observability.md mục "Mã Workspace đi bằng baggage". MockMvc chạy mọi request trên cùng luồng test, nên bắt được
// trường hợp request sau còn mang Workspace của request trước (MDC là ThreadLocal).
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, TestSpanExporterConfiguration.class})
@ExtendWith(OutputCaptureExtension.class)
class WorkspaceObservabilityTests {

    private static final Logger log = LoggerFactory.getLogger(WorkspaceObservabilityTests.class);
    private static final AttributeKey<String> WORKSPACE_ID = AttributeKey.stringKey("workspace_id");

    @Autowired
    MockMvcTester mvc;

    @Autowired
    InMemorySpanExporter spans;

    // forceFlush() ép BatchSpanProcessor gửi ngay thay vì chờ tới 5 s.
    @Autowired
    SdkTracerProvider tracerProvider;

    @Autowired
    MeterRegistry meters;

    private final String an = UUID.randomUUID().toString();

    @BeforeEach
    void reset() {
        clearSpans();
    }

    @Test
    void N12_logLineOfWorkspaceRequestCarriesWorkspaceId(CapturedOutput output) throws Exception {
        UUID ofAn = create(an);

        String marker = UUID.randomUUID().toString();
        assertThat(probe("/v1/test/log", marker, ofAn)).hasStatus(HttpStatus.OK);

        assertThat(logLine(output, marker).path("workspace_id").asString()).isEqualTo(ofAn.toString());
    }

    @Test
    void N12_nextRequestOnSameThreadDoesNotCarryPreviousWorkspaceId(CapturedOutput output) throws Exception {
        UUID ofAn = create(an);
        assertThat(probe("/v1/test/log", UUID.randomUUID().toString(), ofAn)).hasStatus(HttpStatus.OK);

        // Request sau không thuộc Workspace nào, chạy trên cùng luồng với request trước.
        String marker = UUID.randomUUID().toString();
        assertThat(probe("/test/log", marker, null)).hasStatus(HttpStatus.OK);
        assertThat(logLine(output, marker).has("workspace_id")).isFalse();
        // Log của test sau khi request xong cũng không mang Workspace.
        log.info("after requests {}", marker + "-after");
        assertThat(logLine(output, marker + "-after").has("workspace_id")).isFalse();
    }

    @Test
    void N12_rejectedRequestLogsNoWorkspaceId(CapturedOutput output) throws Exception {
        create(an);
        UUID notMine = UUID.randomUUID();
        String marker = UUID.randomUUID().toString();
        // Không phải Member: 404, controller không chạy. Log sau đó trên cùng luồng không được mang ID client gửi.
        assertThat(probe("/v1/test/log", marker, notMine)).hasStatus(HttpStatus.NOT_FOUND);
        log.info("after rejected {}", marker);
        assertThat(logLine(output, marker).has("workspace_id")).isFalse();
    }

    @Test
    void N12_serverSpanOfWorkspaceRequestCarriesWorkspaceId() throws Exception {
        UUID ofAn = create(an);
        clearSpans();

        assertThat(probe("/v1/test/log", UUID.randomUUID().toString(), ofAn)).hasStatus(HttpStatus.OK);
        assertThat(probe("/test/log", UUID.randomUUID().toString(), null)).hasStatus(HttpStatus.OK);

        List<SpanData> servers = serverSpans();
        assertThat(servers).hasSize(2);
        assertThat(servers.get(0).getAttributes().get(WORKSPACE_ID)).isEqualTo(ofAn.toString());
        assertThat(servers.get(1).getAttributes().get(WORKSPACE_ID)).isNull();
    }

    @Test
    void N12_workspaceIdIsNotAMetricLabel() throws Exception {
        UUID ofAn = create(an);
        assertThat(probe("/v1/test/log", UUID.randomUUID().toString(), ofAn)).hasStatus(HttpStatus.OK);
        // Mỗi Workspace một time series thì Prometheus nổ cardinality (observability.md: cấm nhãn workspace_id).
        assertThat(meters.find("http.server.requests").timers()).isNotEmpty();
        assertThat(meters.getMeters()).allSatisfy(meter -> assertThat(meter.getId().getTags())
                .noneMatch(tag -> tag.getKey().contains("workspace")));
    }

    private MvcTestResult probe(String path, String marker, UUID workspaceId) {
        var request = mvc.get().uri(path).param("marker", marker)
                .with(jwt().jwt(token -> token.subject(an).claim("email", "n12@shop.vn")));
        if (workspaceId != null) {
            request = request.header("X-Workspace-Id", workspaceId.toString());
        }
        return request.exchange();
    }

    private UUID create(String subject) throws Exception {
        MvcTestResult created = mvc.post().uri("/v1/workspaces")
                .with(jwt().jwt(token -> token.subject(subject).claim("email", "n12@shop.vn")))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"Shop\"}")
                .exchange();
        assertThat(created).hasStatus(HttpStatus.CREATED);
        return UUID.fromString(JsonPath.read(created.getResponse().getContentAsString(), "$.id"));
    }

    // Span đã kết thúc nhưng còn nằm trong BatchSpanProcessor không bị reset() xóa: phải đẩy ra trước.
    private void clearSpans() {
        tracerProvider.forceFlush().join(10, TimeUnit.SECONDS);
        spans.reset();
    }

    private List<SpanData> serverSpans() {
        tracerProvider.forceFlush().join(10, TimeUnit.SECONDS);
        return spans.getFinishedSpanItems().stream()
                .filter(span -> span.getKind() == SpanKind.SERVER)
                .sorted(Comparator.comparingLong(SpanData::getStartEpochNanos))
                .toList();
    }

    private static JsonNode logLine(CapturedOutput output, String marker) {
        String line = output.getOut().lines().filter(l -> l.contains(marker)).findFirst().orElseThrow();
        return JsonMapper.shared().readTree(line);
    }

    // Probe ghi một dòng log trong lúc xử lý request. Bản dưới /v1 đi qua filter X-Workspace-Id, bản dưới /test thì không.
    // Class lồng bị loại khỏi component scan nên đăng ký bằng @Bean (như ProblemDetailsTests).
    @TestConfiguration
    static class ProbeConfig {
        @Bean
        LogProbe logProbe() {
            return new LogProbe();
        }
    }

    @RestController
    static class LogProbe {
        @GetMapping({"/v1/test/log", "/test/log"})
        String log(@RequestParam String marker) {
            log.info("probe {}", marker);
            return "ok";
        }
    }
}
