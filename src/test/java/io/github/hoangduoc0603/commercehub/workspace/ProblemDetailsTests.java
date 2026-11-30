package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;
// jwt(): đặt sẵn JwtAuthenticationToken vào SecurityContext, KHÔNG qua JwtDecoder. Kiểm token thật: JwtAuthenticationTests.
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.util.UUID;
import java.util.stream.Stream;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

// Dạng Problem Details (RFC 9457) cho lỗi HTTP chung, chép từ hello (G0-28). Chuẩn: docs/standards/rest-api.md.
// Kiểm JsonPath trên đúng tên field: đổi tên field trong code thì test đỏ (ADR-0019).
// workspace chưa có API nhận body hay tham số, nên lỗi validate và sai kiểu đi qua ProbeController chỉ có trong test.
// 401: JwtAuthenticationTests. 403: MeApiTests. 500: UnexpectedErrorTests. 503: JwksUnavailableTests.
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProblemDetailsTests {

    @Autowired
    MockMvcTester mvc;

    @Test
    void unknownPathReturns404Problem() {
        // Không handler nào khớp thì Spring ném NoResourceFoundException (là một ErrorResponse).
        assertGenericProblem(mvc.get().uri("/v1/khong-co").with(jwt()).exchange(), HttpStatus.NOT_FOUND);
    }

    @Test
    void wrongMethodReturns405ProblemWithAllow() {
        // /v1/me chỉ có GET. RFC 9110 bắt 405 phải có header Allow liệt kê method được phép.
        MvcTestResult result = mvc.delete().uri("/v1/me").with(jwt()).exchange();
        assertGenericProblem(result, HttpStatus.METHOD_NOT_ALLOWED);
        assertThat(result).hasHeader("Allow", "GET");
    }

    @Test
    void malformedJsonReturns400Problem() {
        // Jackson không parse được thì HttpMessageNotReadableException; Spring chỉ ghi "Failed to read request",
        // không lộ message của parser.
        assertGenericProblem(postProbe("not json"), HttpStatus.BAD_REQUEST);
    }

    @Test
    void N11_malformedIdReturns400ProblemWithoutEchoingValue() {
        MvcTestResult result = mvc.get().uri("/test/probe/khong-phai-uuid").with(jwt()).exchange();
        assertGenericProblem(result, HttpStatus.BAD_REQUEST);
        // Mặc định Spring ghi "Failed to convert 'id' with value: 'khong-phai-uuid'". Giá trị client gửi không được
        // lặp lại trong detail (N11). Chỉ kiểm detail: instance chứa path, xem rest-api.md.
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("Parameter 'id' must be a valid UUID");
    }

    // Mỗi case: body vi phạm đúng một constraint, và message mong đợi (tiếng Anh, xem rest-api.md).
    static Stream<Arguments> invalidNames() {
        return Stream.of(
                Arguments.of("{}", "must not be null"),
                Arguments.of("""
                        {"name": "%s"}""".formatted("a".repeat(51)), "size must be between 1 and 50"));
    }

    @ParameterizedTest
    @MethodSource("invalidNames")
    void N11_invalidBodyReturns400WithErrorsWithoutEchoingValue(String body, String expectedDetail) {
        MvcTestResult result = postProbe(body);
        assertGenericProblem(result, HttpStatus.BAD_REQUEST);
        // Mỗi body chỉ vi phạm một constraint nên có đúng một phần tử.
        assertThat(result).bodyJson().extractingPath("$.errors.length()").isEqualTo(1);
        // JSON Pointer dạng fragment (RFC 9457 §3, RFC 6901 §6): trỏ tới field "name" ở gốc của body.
        assertThat(result).bodyJson().extractingPath("$.errors[0].pointer").isEqualTo("#/name");
        assertThat(result).bodyJson().extractingPath("$.errors[0].detail").isEqualTo(expectedDetail);
        // Không lặp lại giá trị đã gửi (N11): không có rejectedValue trong body.
        assertThat(result).bodyText().doesNotContain("aaaaaaaaaa");
    }

    @Test
    void N12_traceIdComesFromIncomingTraceparent() {
        // Ví dụ trong spec W3C Trace Context: version 00, trace ID, parent span ID, flags 01 (sampled).
        // Client (sau này là BFF seller-web) gửi traceparent thì lỗi phải mang đúng trace đó, không mở trace mới.
        MvcTestResult result = mvc.get().uri("/v1/khong-co").with(jwt())
                .header("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01")
                .exchange();
        assertThat(result).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(result).bodyJson().extractingPath("$.traceId").isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
    }

    private MvcTestResult postProbe(String body) {
        return mvc.post().uri("/test/probe").with(jwt())
                .contentType(MediaType.APPLICATION_JSON)
                // Trình duyệt tiếng Đức: message vẫn phải là tiếng Anh (locale khóa ở application.yaml).
                .header("Accept-Language", "de")
                .content(body)
                .exchange();
    }

    // Dạng chung của lỗi HTTP: type about:blank, title là reason phrase, status trùng status HTTP.
    // Package-private: MeApiTests dùng cho 403.
    static void assertGenericProblem(MvcTestResult result, HttpStatus status) {
        assertThat(result)
                .hasStatus(status)
                .hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
        // Spring 7.0 không ghi type khi là about:blank; RFC 9457 §4.2.1: vắng type nghĩa là about:blank.
        assertThat(result).bodyJson().doesNotHavePath("$.type");
        assertThat(result).bodyJson().extractingPath("$.title").isEqualTo(status.getReasonPhrase());
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo(status.value());
        // Mọi lỗi có traceId: trace ID W3C (32 hex thường) của request, để nối lỗi với log và trace (rest-api.md).
        assertThat(result).bodyJson().extractingPath("$.traceId").asString().matches("[0-9a-f]{32}");
    }

    // Cùng cách với UnexpectedErrorTests: class lồng bị loại khỏi component scan nên đăng ký bằng @Bean.
    @TestConfiguration
    static class ProbeConfig {
        @Bean
        ProbeController probeController() {
            return new ProbeController();
        }
    }

    @RestController
    static class ProbeController {
        @GetMapping("/test/probe/{id}")
        String get(@PathVariable UUID id) {
            return id.toString();
        }

        @PostMapping("/test/probe")
        String post(@Valid @RequestBody ProbeRequest request) {
            return request.name();
        }
    }

    record ProbeRequest(@NotNull @Size(min = 1, max = 50) String name) {
    }
}
