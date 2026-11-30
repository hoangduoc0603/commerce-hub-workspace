package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;
// jwt(): đặt sẵn JwtAuthenticationToken vào SecurityContext, KHÔNG qua JwtDecoder. Kiểm token thật: JwtAuthenticationTests.
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.util.UUID;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

// GET /v1/me (F1.1a, BR-01): Account tạo ở lần gọi đầu theo sub của JWT, email lưu dạng chuẩn hóa.
// Mỗi test dùng sub ngẫu nhiên: các test dùng chung một DB (context cache), không phụ thuộc thứ tự chạy.
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class MeApiTests {

    @Autowired
    MockMvcTester mvc;

    // Đếm dòng bằng chính pool runtime (workspace_app qua PgBouncer). account là bảng toàn cục, không có RLS.
    @Autowired
    JdbcClient jdbc;

    @Test
    void F1_1a_meCreatesAccountOnFirstCall() throws Exception {
        String subject = UUID.randomUUID().toString();

        MvcTestResult first = me(subject, "an@shop.vn");
        assertThat(first).hasStatus(HttpStatus.OK).hasContentType(MediaType.APPLICATION_JSON);
        assertThat(first).bodyJson().extractingPath("$.email").isEqualTo("an@shop.vn");
        // id do service sinh (ADR-0009): UUIDv7, không phải sub của token.
        String id = JsonPath.read(first.getResponse().getContentAsString(), "$.id");
        assertThat(UUID.fromString(id).version()).isEqualTo(7);

        // Gọi lại cùng sub: cùng Account, không tạo dòng mới.
        MvcTestResult second = me(subject, "an@shop.vn");
        assertThat(second).hasStatus(HttpStatus.OK);
        assertThat(second).bodyJson().extractingPath("$.id").isEqualTo(id);
    }

    @Test
    void BR01_emailIsStoredTrimmedAndLowercase() {
        String subject = UUID.randomUUID().toString();
        // Lần đầu: đường tạo mới (INSERT native rồi đọc lại).
        assertThat(me(subject, " Seller@Example.COM ")).bodyJson()
                .extractingPath("$.email").isEqualTo("seller@example.com");
        // Lần hai: đường đọc từ DB. Xanh nghĩa là giá trị LƯU trong bảng đã chuẩn hóa, không chỉ response.
        assertThat(me(subject, " Seller@Example.COM ")).bodyJson()
                .extractingPath("$.email").isEqualTo("seller@example.com");
    }

    @Test
    void F1_1a_tokenWithoutEmailIsForbidden() {
        // Token service account của Keycloak không có claim email: không có danh tính người dùng để tạo Account.
        String subject = UUID.randomUUID().toString();
        MvcTestResult result = mvc.get().uri("/v1/me")
                .with(jwt().jwt(token -> token.subject(subject)))
                .exchange();
        ProblemDetailsTests.assertGenericProblem(result, HttpStatus.FORBIDDEN);
        // Quyết định G1-02: từ chối thì không được để lại Account.
        assertThat(jdbc.sql("select count(*) from account where subject = :subject")
                .param("subject", subject).query(Integer.class).single()).isZero();
    }

    @Test
    void F1_1a_emailIsWrittenOnlyWhenAccountIsCreated() {
        // Quyết định G1-02: email chỉ ghi lúc tạo, không đồng bộ lại khi token mang email khác.
        String subject = UUID.randomUUID().toString();
        assertThat(me(subject, "cu@shop.vn")).bodyJson().extractingPath("$.email").isEqualTo("cu@shop.vn");
        assertThat(me(subject, "moi@shop.vn")).bodyJson().extractingPath("$.email").isEqualTo("cu@shop.vn");
    }

    private MvcTestResult me(String subject, String email) {
        return mvc.get().uri("/v1/me")
                .with(jwt().jwt(token -> token.subject(subject).claim("email", email)))
                .exchange();
    }
}
