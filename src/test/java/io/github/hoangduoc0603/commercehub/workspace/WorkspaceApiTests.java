package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
// jwt(): đặt sẵn JwtAuthenticationToken vào SecurityContext, không qua JwtDecoder (JwtAuthenticationTests kiểm).
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;

import com.jayway.jsonpath.JsonPath;

import io.github.hoangduoc0603.commercehub.workspace.application.CurrentWorkspace;
import io.github.hoangduoc0603.commercehub.workspace.application.port.out.IdGenerator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

// POST /v1/workspaces và GET /v1/me/workspaces (F1.1c). Cả hai không cần X-Workspace-Id.
// Mỗi test dùng sub ngẫu nhiên: các test dùng chung một DB, không phụ thuộc thứ tự chạy.
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class WorkspaceApiTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcClient jdbc;

    // Bean có sẵn của Boot.
    @Autowired
    TransactionTemplate transaction;

    // Spy: mặc định sinh UUIDv7 thật. Chỉ test rollback thay giá trị trả về.
    @MockitoSpyBean
    IdGenerator ids;

    private final String an = UUID.randomUUID().toString();
    private final String binh = UUID.randomUUID().toString();

    @Test
    void F1_1c_createWorkspaceMakesCreatorOwner() throws Exception {
        MvcTestResult created = create(an, "  Shop của An  ");

        assertThat(created).hasStatus(HttpStatus.CREATED).hasContentType(MediaType.APPLICATION_JSON);
        UUID id = idOf(created);
        assertThat(id.version()).isEqualTo(7);
        assertThat(created).hasHeader("Location", "/v1/workspaces/" + id);
        // Tên lưu dạng đã bỏ khoảng trắng hai đầu.
        assertThat(created).bodyJson().extractingPath("$.name").isEqualTo("Shop của An");
        assertThat(created).bodyJson().extractingPath("$.roles").isEqualTo(List.of("OWNER"));

        // Đọc lại từ DB qua API, không chỉ tin response của POST.
        MvcTestResult mine = myWorkspaces(an);
        assertThat(mine).hasStatus(HttpStatus.OK).hasContentType(MediaType.APPLICATION_JSON);
        assertThat(mine).bodyJson().extractingPath("$.items.length()").isEqualTo(1);
        assertThat(mine).bodyJson().extractingPath("$.items[0].id").isEqualTo(id.toString());
        assertThat(mine).bodyJson().extractingPath("$.items[0].name").isEqualTo("Shop của An");
        assertThat(mine).bodyJson().extractingPath("$.items[0].roles").isEqualTo(List.of("OWNER"));

        // Scope của Owner là {all} (spec G1), mảng ID rỗng nhờ DEFAULT của cột.
        assertThat(inWorkspace(id, () -> jdbc.sql("""
                select shop_scope_all and warehouse_scope_all
                       and cardinality(shop_scope_ids) = 0 and cardinality(warehouse_scope_ids) = 0
                from member""").query(Boolean.class).single())).isEqualTo(true);
    }

    @Test
    void BR04_listContainsOnlyWorkspacesOfCaller() throws Exception {
        UUID first = idOf(create(an, "An 1"));
        UUID second = idOf(create(an, "An 2"));
        UUID ofBinh = idOf(create(binh, "Bình"));
        // API thêm Member chưa có ở G1 (spec), nên thêm thẳng bằng SQL: An có hai Role trong Workspace của Bình.
        addMember(ofBinh, an, "WAREHOUSE_KEEPER", "MANAGER");

        MvcTestResult ofAn = myWorkspaces(an);
        // Sắp theo ID. UUIDv7 tăng theo thời gian nên cũng là thứ tự tạo.
        assertThat(ofAn).bodyJson().extractingPath("$.items[*].id")
                .isEqualTo(List.of(first.toString(), second.toString(), ofBinh.toString()));
        // Role của An ở Workspace của Bình, không phải Role của Bình. Thứ tự theo enum, không theo thứ tự ghi.
        assertThat(ofAn).bodyJson().extractingPath("$.items[2].roles")
                .isEqualTo(List.of("MANAGER", "WAREHOUSE_KEEPER"));

        assertThat(myWorkspaces(binh)).bodyJson().extractingPath("$.items[*].id")
                .isEqualTo(List.of(ofBinh.toString()));
    }

    @Test
    void F1_1c_listForNewCallerIsEmptyAndCreatesNothing() {
        assertThat(myWorkspaces(an)).hasStatus(HttpStatus.OK).bodyJson()
                .extractingPath("$.items").isEqualTo(List.of());
        // GET này chỉ đọc. Account được tạo ở GET /v1/me hoặc POST /v1/workspaces.
        assertThat(accountsOf(an)).isZero();
    }

    @Test
    void F1_1c_createReusesAccountOfCaller() {
        assertThat(accountsOf(an)).isZero();
        assertThat(create(an, "An 1")).hasStatus(HttpStatus.CREATED);
        assertThat(create(an, "An 2")).hasStatus(HttpStatus.CREATED);
        assertThat(accountsOf(an)).isOne();
    }

    // Tên sai, và message mong đợi. Chuỗi trong JSON, nên \\u0000 tới service là ký tự NUL thật.
    static Stream<Arguments> invalidBodies() {
        String size = "size must be between 1 and 100";
        String characters = "must not contain NUL or unpaired surrogate characters";
        return Stream.of(
                Arguments.of("{}", "must not be null"),
                Arguments.of("{\"name\": \"\"}", size),
                // Chỉ có khoảng trắng: bỏ khoảng trắng rồi mới kiểm, nên thành chuỗi rỗng.
                Arguments.of("{\"name\": \" \\t  \"}", size),
                Arguments.of("{\"name\": \"" + "a".repeat(101) + "\"}", size),
                // PostgreSQL không lưu được NUL: thiếu luật này thì thành 500.
                Arguments.of("{\"name\": \"a\\u0000b\"}", characters),
                Arguments.of("{\"name\": \"a\\ud800b\"}", characters));
    }

    @ParameterizedTest
    @MethodSource("invalidBodies")
    void F1_1c_invalidNameReturns400AndCreatesNothing(String body, String expectedDetail) {
        MvcTestResult result = post(an, body);
        ProblemDetailsTests.assertGenericProblem(result, HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.errors.length()").isEqualTo(1);
        assertThat(result).bodyJson().extractingPath("$.errors[0].pointer").isEqualTo("#/name");
        assertThat(result).bodyJson().extractingPath("$.errors[0].detail").isEqualTo(expectedDetail);
        // Bị từ chối trước khi chạm DB.
        assertThat(accountsOf(an)).isZero();
    }

    @Test
    void F1_1c_nameLengthIsCheckedAfterTrimming() {
        // 104 ký tự trước khi bỏ khoảng trắng, đúng 100 sau khi bỏ.
        String longest = "a".repeat(100);
        assertThat(create(an, "  " + longest + "  ")).hasStatus(HttpStatus.CREATED).bodyJson()
                .extractingPath("$.name").isEqualTo(longest);
    }

    @Test
    void F1_1c_failedCreationLeavesNothingBehind() throws Exception {
        UUID existing = idOf(create(binh, "Bình"));
        UUID existingMember = inWorkspace(existing, () ->
                jdbc.sql("select id from member").query(UUID.class).single());
        UUID workspaceId = UUID.randomUUID();
        // Thứ tự gọi next(): Workspace, Account, Member. Member trùng khóa chính thì INSERT cuối cùng lỗi.
        doReturn(workspaceId, UUID.randomUUID(), existingMember).when(ids).next();

        assertThat(create(an, "Dở dang")).hasStatus(HttpStatus.INTERNAL_SERVER_ERROR);

        // Một transaction cho cả ba: không có Workspace thiếu Owner, cũng không có Account vừa tạo.
        assertThat(inWorkspace(workspaceId, () ->
                jdbc.sql("select count(*) from workspace").query(Integer.class).single())).isEqualTo(0);
        assertThat(accountsOf(an)).isZero();
    }

    @Test
    void F1_1c_tokenWithoutEmailIsForbidden() {
        // Token service account: không có danh tính người dùng để tạo hay liệt kê Workspace.
        ProblemDetailsTests.assertGenericProblem(mvc.post().uri("/v1/workspaces")
                .with(jwt().jwt(token -> token.subject(an)))
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"An\"}")
                .exchange(), HttpStatus.FORBIDDEN);
        ProblemDetailsTests.assertGenericProblem(mvc.get().uri("/v1/me/workspaces")
                .with(jwt().jwt(token -> token.subject(an)))
                .exchange(), HttpStatus.FORBIDDEN);
    }

    private MvcTestResult create(String subject, String name) {
        return post(subject, "{\"name\": \"" + name + "\"}");
    }

    private MvcTestResult post(String subject, String body) {
        return mvc.post().uri("/v1/workspaces")
                .with(jwt().jwt(token -> token.subject(subject).claim("email", "n11@shop.vn")))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    private MvcTestResult myWorkspaces(String subject) {
        return mvc.get().uri("/v1/me/workspaces")
                .with(jwt().jwt(token -> token.subject(subject).claim("email", "n11@shop.vn")))
                .exchange();
    }

    private static UUID idOf(MvcTestResult created) throws Exception {
        return UUID.fromString(JsonPath.read(created.getResponse().getContentAsString(), "$.id"));
    }

    private int accountsOf(String subject) {
        return jdbc.sql("select count(*) from account where subject = ?")
                .param(subject).query(Integer.class).single();
    }

    private void addMember(UUID workspaceId, String subject, String... roles) {
        UUID memberId = UUID.randomUUID();
        inWorkspace(workspaceId, () -> {
            jdbc.sql("""
                    insert into member (id, workspace_id, account_id, shop_scope_all, warehouse_scope_all)
                    select ?, ?, id, true, true from account where subject = ?""")
                    .param(memberId).param(workspaceId).param(subject).update();
            for (String role : roles) {
                jdbc.sql("insert into member_role (workspace_id, member_id, role) values (?, ?, ?)")
                        .param(workspaceId).param(memberId).param(role).update();
            }
            return memberId;
        });
    }

    private <T> T inWorkspace(UUID workspaceId, Supplier<T> work) {
        return CurrentWorkspace.callIn(workspaceId, () -> transaction.execute(status -> work.get()));
    }
}
