package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;
// jwt(): đặt sẵn JwtAuthenticationToken vào SecurityContext, không qua JwtDecoder (JwtAuthenticationTests kiểm).
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import com.jayway.jsonpath.JsonPath;

import io.github.hoangduoc0603.commercehub.workspace.application.CurrentWorkspace;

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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

// GET /v1/workspaces/{id} và filter X-Workspace-Id (BR-04, ADR-0008). Không phải Member, header thiếu, sai định dạng
// hay lặp đều là cùng một 404: body giống hệt nhau (trừ traceId), để không đoán được Workspace nào tồn tại.
// Mỗi test dùng sub ngẫu nhiên: các test dùng chung một DB, không phụ thuộc thứ tự chạy.
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class WorkspaceAccessTests {

    private static final String HEADER = "X-Workspace-Id";

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate transaction;

    private final String an = UUID.randomUUID().toString();
    private final String binh = UUID.randomUUID().toString();

    @Test
    void BR04_memberReadsWorkspaceWithOwnRoles() throws Exception {
        UUID ofAn = create(an, "Shop của An");
        MvcTestResult own = get(an, ofAn, ofAn.toString());
        assertThat(own).hasStatus(HttpStatus.OK).hasContentType(MediaType.APPLICATION_JSON);
        assertThat(own).bodyJson().extractingPath("$.id").isEqualTo(ofAn.toString());
        assertThat(own).bodyJson().extractingPath("$.name").isEqualTo("Shop của An");
        assertThat(own).bodyJson().extractingPath("$.roles").isEqualTo(List.of("OWNER"));

        // Member không phải Owner cũng đọc được, và thấy Role của chính mình.
        UUID ofBinh = create(binh, "Shop của Bình");
        addMember(ofBinh, an, "MANAGER");
        MvcTestResult asManager = get(an, ofBinh, ofBinh.toString());
        assertThat(asManager).hasStatus(HttpStatus.OK);
        assertThat(asManager).bodyJson().extractingPath("$.roles").isEqualTo(List.of("MANAGER"));
    }

    @Test
    void BR04_otherWorkspaceIdReturns404() throws Exception {
        create(an, "Shop của An");
        UUID ofBinh = create(binh, "Shop của Bình");

        // An đoán đúng ID Workspace của Bình: 404 giống hệt Workspace không tồn tại.
        MvcTestResult notMember = get(an, ofBinh, ofBinh.toString());
        assertNotFound(notMember);
        assertThat(problemOf(notMember)).isEqualTo(problemOf(missingWorkspace(an)));
    }

    @Test
    void BR04_otherWorkspaceIdUnderOwnHeaderReturns404() throws Exception {
        UUID ofAn = create(an, "Shop của An");
        UUID ofBinh = create(binh, "Shop của Bình");

        // Header là Workspace của An (An là Member, qua được filter), đường dẫn là Workspace của Bình.
        // Truy vấn chạy với app.workspace_id của An nên RLS trả 0 dòng: vẫn là 404 đó.
        MvcTestResult crossed = get(an, ofBinh, ofAn.toString());
        assertNotFound(crossed);
        assertThat(problemOf(crossed)).isEqualTo(problemOf(missingWorkspace(an)));
    }

    // %s là ID Workspace của An. An là Owner, nên 404 ở đây chỉ có thể do header.
    static Stream<Arguments> badHeaders() {
        return Stream.of(
                Arguments.of("thiếu header", List.of()),
                Arguments.of("rỗng", List.of("")),
                Arguments.of("không phải UUID", List.of("khong-phai-uuid")),
                Arguments.of("hai giá trị trong một header", List.of("%s,%s")),
                Arguments.of("lặp header, cùng giá trị", List.of("%s", "%s")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("badHeaders")
    void BR04_badHeaderReturns404(String label, List<String> headerValues) throws Exception {
        UUID ofAn = create(an, "Shop của An");
        String[] values = headerValues.stream().map(value -> value.formatted(ofAn, ofAn)).toArray(String[]::new);

        MvcTestResult result = get(an, ofAn, values);
        assertNotFound(result);
        assertThat(problemOf(result)).isEqualTo(problemOf(missingWorkspace(an)));
    }

    // Filter phải tự chặn, không trông vào việc API phía sau có kiểm Member hay không (GET /v1/workspaces/{id} có kiểm).
    // Probe không kiểm gì, chỉ trả Workspace mà filter đã khai báo.
    @Test
    void BR04_filterDeclaresWorkspaceOnlyForMembers() throws Exception {
        UUID ofAn = create(an, "Shop của An");
        UUID ofBinh = create(binh, "Shop của Bình");

        MvcTestResult member = probe(an, ofAn);
        assertThat(member).hasStatus(HttpStatus.OK);
        assertThat(member).hasBodyTextEqualTo(ofAn.toString());

        MvcTestResult notMember = probe(an, ofBinh);
        assertNotFound(notMember);
        assertThat(problemOf(notMember)).isEqualTo(problemOf(missingWorkspace(an)));
    }

    @Test
    void BR04_callerWithoutAccountGets404AndNoAccountIsCreated() throws Exception {
        UUID ofBinh = create(binh, "Shop của Bình");
        String stranger = UUID.randomUUID().toString();

        assertNotFound(get(stranger, ofBinh, ofBinh.toString()));
        // Kiểm Member chỉ đọc, không tạo Account như POST /v1/workspaces.
        assertThat(jdbc.sql("select count(*) from account where subject = ?")
                .param(stranger).query(Integer.class).single()).isZero();
    }

    @Test
    void BR04_missingTokenReturns401BeforeWorkspaceCheck() throws Exception {
        UUID ofAn = create(an, "Shop của An");
        // Filter chạy sau xác thực: thiếu token là 401, không phải 404.
        MvcTestResult result = mvc.get().uri("/v1/workspaces/{id}", ofAn).header(HEADER, ofAn.toString()).exchange();
        assertThat(result).hasStatus(HttpStatus.UNAUTHORIZED);
    }

    private MvcTestResult get(String subject, UUID pathId, String... headerValues) {
        MockHttpServletRequestBuilder request = MockMvcRequestBuilders.get("/v1/workspaces/{id}", pathId)
                .with(jwt().jwt(token -> token.subject(subject).claim("email", "br04@shop.vn")));
        for (String value : headerValues) {
            request.header(HEADER, value);
        }
        return mvc.perform(request);
    }

    private MvcTestResult probe(String subject, UUID workspaceId) {
        return mvc.get().uri("/v1/test/current-workspace")
                .with(jwt().jwt(token -> token.subject(subject).claim("email", "br04@shop.vn")))
                .header(HEADER, workspaceId.toString())
                .exchange();
    }

    // Workspace chưa từng tồn tại, header và đường dẫn khớp nhau: chuẩn để so body.
    private MvcTestResult missingWorkspace(String subject) {
        UUID missing = UUID.randomUUID();
        return get(subject, missing, missing.toString());
    }

    private static void assertNotFound(MvcTestResult result) {
        ProblemDetailsTests.assertGenericProblem(result, HttpStatus.NOT_FOUND);
    }

    // Body lỗi bỏ traceId (mỗi request một giá trị).
    private static Map<String, Object> problemOf(MvcTestResult result) throws Exception {
        Map<String, Object> problem = JsonPath.read(result.getResponse().getContentAsString(), "$");
        problem.remove("traceId");
        return problem;
    }

    private UUID create(String subject, String name) throws Exception {
        MvcTestResult created = mvc.post().uri("/v1/workspaces")
                .with(jwt().jwt(token -> token.subject(subject).claim("email", "br04@shop.vn")))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"" + name + "\"}")
                .exchange();
        assertThat(created).hasStatus(HttpStatus.CREATED);
        return UUID.fromString(JsonPath.read(created.getResponse().getContentAsString(), "$.id"));
    }

    // API thêm Member chưa có ở G1 (spec), nên thêm thẳng bằng SQL như WorkspaceApiTests.
    private void addMember(UUID workspaceId, String subject, String... roles) {
        UUID memberId = UUID.randomUUID();
        CurrentWorkspace.callIn(workspaceId, () -> transaction.execute(status -> {
            jdbc.sql("""
                    insert into member (id, workspace_id, account_id, shop_scope_all, warehouse_scope_all)
                    select ?, ?, id, true, true from account where subject = ?""")
                    .param(memberId).param(workspaceId).param(subject).update();
            for (String role : roles) {
                jdbc.sql("insert into member_role (workspace_id, member_id, role) values (?, ?, ?)")
                        .param(workspaceId).param(memberId).param(role).update();
            }
            return memberId;
        }));
    }

    // Cùng cách với ProblemDetailsTests: class lồng bị loại khỏi component scan nên đăng ký bằng @Bean.
    // Đường dẫn dưới /v1 để đi qua filter.
    @TestConfiguration
    static class ProbeConfig {
        @Bean
        CurrentWorkspaceProbe currentWorkspaceProbe() {
            return new CurrentWorkspaceProbe();
        }
    }

    @RestController
    static class CurrentWorkspaceProbe {
        @GetMapping("/v1/test/current-workspace")
        String current() {
            return CurrentWorkspace.id().toString();
        }
    }
}
