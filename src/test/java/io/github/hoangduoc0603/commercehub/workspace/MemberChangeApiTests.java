package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.jayway.jsonpath.JsonPath;

import io.github.hoangduoc0603.commercehub.workspace.application.AccountService;
import io.github.hoangduoc0603.commercehub.workspace.application.CurrentWorkspace;
import io.github.hoangduoc0603.commercehub.workspace.application.MemberService;
import io.github.hoangduoc0603.commercehub.workspace.domain.Role;
import io.github.hoangduoc0603.commercehub.workspace.domain.Scope;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

// PUT /v1/workspaces/{id}/members/{accountId} (F1.2a, F1.2b): G1-05 bước 4 (đổi Role, Scope) và bước 5 (If-Match bắt
// buộc, rest-api.md mục ETag). Mỗi test dùng sub ngẫu nhiên: các test dùng chung một DB.
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class MemberChangeApiTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    MemberService members;

    @Autowired
    AccountService accounts;

    private final String an = UUID.randomUUID().toString();
    private final String binh = UUID.randomUUID().toString();
    private final UUID shopA = UUID.randomUUID();
    private final UUID shopB = UUID.randomUUID();
    private final UUID warehouseA = UUID.randomUUID();

    private UUID workspaceOfAn;
    private UUID accountOfAn;
    private UUID accountOfBinh;

    // An tạo Workspace (Owner). Bình là Vận hành của Shop A, mọi Warehouse.
    @BeforeEach
    void anOwnsWorkspaceWithBinhAsOperator() throws Exception {
        workspaceOfAn = createWorkspace(an);
        accountOfAn = accountOf(an);
        accountOfBinh = accountOf(binh);
        members.add(workspaceOfAn, accountOfBinh, Set.of(Role.OPERATOR), new Scope(false, List.of(shopA)), Scope.ALL);
    }

    @Test
    void F1_2a_ownerChangesMemberRoles() {
        MvcTestResult result = change(an, accountOfBinh, "\"0\"", """
                {"roles": ["WAREHOUSE_KEEPER", "MANAGER"],
                 "shopScope": {"all": true, "ids": []},
                 "warehouseScope": {"all": false, "ids": ["%s"]}}""".formatted(warehouseA));

        assertThat(result).hasStatus(HttpStatus.OK).hasContentType(MediaType.APPLICATION_JSON);
        // ETag mạnh, có ngoặc kép, bằng version mới trong body (rest-api.md).
        assertThat(result).hasHeader(HttpHeaders.ETAG, "\"1\"");
        assertThat(result).bodyJson().extractingPath("$.version").isEqualTo(1);
        assertThat(result).bodyJson().extractingPath("$.accountId").isEqualTo(accountOfBinh.toString());
        // Thứ tự theo enum, không theo thứ tự gửi.
        assertThat(result).bodyJson().extractingPath("$.roles").isEqualTo(List.of("MANAGER", "WAREHOUSE_KEEPER"));
        assertThat(result).bodyJson().extractingPath("$.shopScope.all").isEqualTo(true);
        assertThat(result).bodyJson().extractingPath("$.warehouseScope.ids").isEqualTo(List.of(warehouseA.toString()));

        // Đã lưu: GET đọc lại đúng như response của PUT.
        MvcTestResult listed = list(an);
        assertThat(listed).bodyJson().extractingPath("$.items[1].roles")
                .isEqualTo(List.of("MANAGER", "WAREHOUSE_KEEPER"));
        assertThat(listed).bodyJson().extractingPath("$.items[1].version").isEqualTo(1);
    }

    @Test
    void F1_2b_limitedScopeIsStoredAndReadBack() {
        // Trùng ID thì bỏ, giữ thứ tự lần đầu xuất hiện.
        MvcTestResult result = change(an, accountOfBinh, "\"0\"", """
                {"roles": ["OPERATOR"],
                 "shopScope": {"all": false, "ids": ["%s", "%s", "%s"]},
                 "warehouseScope": {"all": false, "ids": []}}""".formatted(shopB, shopA, shopB));

        assertThat(result).hasStatus(HttpStatus.OK);
        MvcTestResult listed = list(an);
        assertThat(listed).bodyJson().extractingPath("$.items[1].shopScope.all").isEqualTo(false);
        assertThat(listed).bodyJson().extractingPath("$.items[1].shopScope.ids")
                .isEqualTo(List.of(shopB.toString(), shopA.toString()));
        // all:false và danh sách rỗng: không Warehouse nào.
        assertThat(listed).bodyJson().extractingPath("$.items[1].warehouseScope.all").isEqualTo(false);
        assertThat(listed).bodyJson().extractingPath("$.items[1].warehouseScope.ids").isEqualTo(List.of());
    }

    @Test
    void F1_2a_changingOnlyRolesBumpsVersion() {
        // Cột của bảng member giữ nguyên, chỉ bảng con member_role đổi. Version vẫn phải tăng, không thì ETag cũ vẫn
        // khớp sau khi Role đã đổi (rest-api.md, mục "So version và ghi").
        MvcTestResult result = change(an, accountOfBinh, "\"0\"", """
                {"roles": ["OPERATOR", "ACCOUNTANT"],
                 "shopScope": {"all": false, "ids": ["%s"]},
                 "warehouseScope": {"all": true, "ids": []}}""".formatted(shopA));

        assertThat(result).hasStatus(HttpStatus.OK).hasHeader(HttpHeaders.ETAG, "\"1\"");
    }

    @Test
    void F1_2a_unchangedBodyKeepsVersion() {
        // Body trùng trạng thái hiện tại: không UPDATE nào, version và ETag giữ nguyên.
        MvcTestResult result = change(an, accountOfBinh, "\"0\"", """
                {"roles": ["OPERATOR"],
                 "shopScope": {"all": false, "ids": ["%s"]},
                 "warehouseScope": {"all": true, "ids": []}}""".formatted(shopA));

        assertThat(result).hasStatus(HttpStatus.OK).hasHeader(HttpHeaders.ETAG, "\"0\"");
    }

    @Test
    void F1_2a_nonOwnerGets404() throws Exception {
        String body = """
                {"roles": ["MANAGER"], "shopScope": {"all": true, "ids": []}, "warehouseScope": {"all": true, "ids": []}}""";

        // Bình là Member nhưng không phải Owner: 404 như không phải Member (không lộ Member đích có hay không).
        assertThat(change(binh, accountOfBinh, "\"0\"", body)).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(change(binh, accountOfAn, "\"0\"", body)).hasStatus(HttpStatus.NOT_FOUND);
        // Owner, nhưng Account đích không phải Member.
        assertThat(change(an, UUID.randomUUID(), "\"0\"", body)).hasStatus(HttpStatus.NOT_FOUND);
        // Owner của Workspace thứ hai, đường dẫn trỏ Workspace thứ hai, header là Workspace thứ nhất: RLS không thấy.
        UUID secondOfAn = createWorkspace(an);
        assertThat(mvc.put().uri("/v1/workspaces/{id}/members/{accountId}", secondOfAn, accountOfAn)
                .header("X-Workspace-Id", workspaceOfAn.toString())
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .with(jwt().jwt(token -> token.subject(an).claim("email", "member@shop.vn")))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange()).hasStatus(HttpStatus.NOT_FOUND);

        // Không có gì bị đổi.
        assertThat(list(an)).bodyJson().extractingPath("$.items[1].roles").isEqualTo(List.of("OPERATOR"));
    }

    @Test
    void F1_2a_ownerRoleCannotBeGrantedOrRemoved() {
        String grant = """
                {"roles": ["OWNER", "MANAGER"], "shopScope": {"all": true, "ids": []}, "warehouseScope": {"all": true, "ids": []}}""";
        String drop = """
                {"roles": ["MANAGER"], "shopScope": {"all": true, "ids": []}, "warehouseScope": {"all": true, "ids": []}}""";

        MvcTestResult granted = change(an, accountOfBinh, "\"0\"", grant);
        assertThat(granted).hasStatus(HttpStatus.CONFLICT).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(granted).bodyJson().extractingPath("$.code").isEqualTo("owner-role-immutable");
        assertThat(granted).bodyJson().extractingPath("$.type").isEqualTo("urn:commerce-hub:problem:owner-role-immutable");
        // Owner tự gỡ OWNER của mình: Workspace không còn ai quản trị.
        assertThat(change(an, accountOfAn, "\"0\"", drop)).hasStatus(HttpStatus.CONFLICT);
        // Owner vẫn thêm Role khác cho mình, miễn giữ OWNER.
        assertThat(change(an, accountOfAn, "\"0\"", grant)).hasStatus(HttpStatus.OK);

        MvcTestResult listed = list(an);
        assertThat(listed).bodyJson().extractingPath("$.items[0].roles").isEqualTo(List.of("OWNER", "MANAGER"));
        assertThat(listed).bodyJson().extractingPath("$.items[1].roles").isEqualTo(List.of("OPERATOR"));
        assertThat(listed).bodyJson().extractingPath("$.items[1].version").isEqualTo(0);
    }

    @Test
    void F1_2b_invalidBodyReturns400WithPointers() {
        MvcTestResult result = change(an, accountOfBinh, "\"0\"", """
                {"roles": [],
                 "shopScope": {"all": true, "ids": ["%s"]},
                 "warehouseScope": null}""".formatted(shopA));

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
        // errors[] sắp theo pointer (ApiExceptionHandler).
        assertThat(result).bodyJson().extractingPath("$.errors[*].pointer")
                .isEqualTo(List.of("#/roles", "#/shopScope/idsEmptyWhenAll", "#/warehouseScope"));
        // Không lặp lại giá trị đã gửi (N11).
        assertThat(result).bodyText().doesNotContain(shopA.toString());
    }

    private static final String MANAGER_EVERYWHERE = """
            {"roles": ["MANAGER"], "shopScope": {"all": true, "ids": []}, "warehouseScope": {"all": true, "ids": []}}""";

    @Test
    void F1_2a_missingIfMatchReturns428() {
        MvcTestResult missing = changeWithIfMatchLines(an, accountOfBinh, List.of(), MANAGER_EVERYWHERE);

        assertThat(missing).hasStatus(HttpStatus.PRECONDITION_REQUIRED)
                .hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
        // Lỗi HTTP chung: type vắng (about:blank), không có code riêng (rest-api.md). detail nói cách gửi lại (RFC 6585).
        assertThat(missing).bodyJson().doesNotHavePath("$.type");
        assertThat(missing).bodyJson().doesNotHavePath("$.code");
        assertThat(missing).bodyJson().extractingPath("$.detail")
                .isEqualTo("This request requires an If-Match header with the current ETag");
        assertThat(missing).bodyJson().extractingPath("$.traceId").asString().matches("[0-9a-f]{32}");

        // * không mang version nào: xử lý như thiếu header (lệch RFC 9110 có chủ đích), kể cả khi đi cùng tag đúng.
        assertThat(change(an, accountOfBinh, "*", MANAGER_EVERYWHERE)).hasStatus(HttpStatus.PRECONDITION_REQUIRED);
        assertThat(change(an, accountOfBinh, "\"0\", *", MANAGER_EVERYWHERE))
                .hasStatus(HttpStatus.PRECONDITION_REQUIRED);

        assertThat(list(an)).bodyJson().extractingPath("$.items[1].version").isEqualTo(0);
    }

    @Test
    void F1_2a_staleIfMatchReturns412() {
        // Bình được đổi một lần: version 1. Client khác còn giữ "0".
        assertThat(change(an, accountOfBinh, "\"0\"", MANAGER_EVERYWHERE)).hasStatus(HttpStatus.OK);

        MvcTestResult stale = change(an, accountOfBinh, "\"0\"", """
                {"roles": ["ACCOUNTANT"], "shopScope": {"all": true, "ids": []}, "warehouseScope": {"all": true, "ids": []}}""");

        assertThat(stale).hasStatus(HttpStatus.PRECONDITION_FAILED).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(stale).bodyJson().doesNotHavePath("$.type");
        assertThat(stale).bodyJson().doesNotHavePath("$.code");
        // Thay đổi của lần trước còn nguyên: không có lost update.
        assertThat(list(an)).bodyJson().extractingPath("$.items[1].roles").isEqualTo(List.of("MANAGER"));
        assertThat(list(an)).bodyJson().extractingPath("$.items[1].version").isEqualTo(1);
    }

    @Test
    void F1_2a_ifMatchIsComparedStrongly() {
        // Version hiện tại là 0, nhưng không tag nào dưới đây khớp "0" theo so sánh mạnh (RFC 9110 §8.8.3.2).
        for (String ifMatch : List.of(
                "W/\"0\"",  // ETag yếu không bao giờ khớp trong If-Match
                "0",         // thiếu ngoặc kép: ETag.parse bỏ qua
                "\"0",       // thiếu ngoặc đóng
                "\"00\"",    // so chuỗi, không so giá trị số
                "\"+0\"",
                "\"99999999999999999999\"", // quá dài: không được ném NumberFormatException thành 500
                "")) {
            assertThat(change(an, accountOfBinh, ifMatch, MANAGER_EVERYWHERE))
                    .as("If-Match: %s", ifMatch)
                    .hasStatus(HttpStatus.PRECONDITION_FAILED);
        }
        assertThat(list(an)).bodyJson().extractingPath("$.items[1].version").isEqualTo(0);
    }

    @Test
    void F1_2a_ifMatchListMatchesAnyTag() {
        // Nhiều tag trong một dòng: khớp khi có một tag trùng.
        assertThat(change(an, accountOfBinh, "\"7\", \"0\"", MANAGER_EVERYWHERE))
                .hasStatus(HttpStatus.OK).hasHeader(HttpHeaders.ETAG, "\"1\"");
        // Nhiều dòng header If-Match: cũng vậy.
        assertThat(changeWithIfMatchLines(an, accountOfBinh, List.of("\"5\"", "\"1\""), """
                {"roles": ["ACCOUNTANT"], "shopScope": {"all": true, "ids": []}, "warehouseScope": {"all": true, "ids": []}}"""))
                .hasStatus(HttpStatus.OK).hasHeader(HttpHeaders.ETAG, "\"2\"");
    }

    @Test
    void F1_2a_notFoundComesBeforePrecondition() {
        // RFC 9110 §13.2.1: lỗi mà request vẫn gặp khi bỏ precondition đi thì trả trước 428/412. Nhờ vậy người không có
        // quyền không dò được Member có hay không qua 412.
        assertThat(changeWithIfMatchLines(binh, accountOfAn, List.of(), MANAGER_EVERYWHERE))
                .hasStatus(HttpStatus.NOT_FOUND);
        assertThat(change(binh, accountOfAn, "\"9\"", MANAGER_EVERYWHERE)).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(changeWithIfMatchLines(an, UUID.randomUUID(), List.of(), MANAGER_EVERYWHERE))
                .hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void F1_2a_preconditionComesBeforeOwnerRule() {
        // Precondition được xét trước khi thực hiện thao tác (RFC 9110 §13.2.2); 409 là kết quả của việc thực hiện.
        String grantOwner = """
                {"roles": ["OWNER"], "shopScope": {"all": true, "ids": []}, "warehouseScope": {"all": true, "ids": []}}""";

        assertThat(changeWithIfMatchLines(an, accountOfBinh, List.of(), grantOwner))
                .hasStatus(HttpStatus.PRECONDITION_REQUIRED);
        assertThat(change(an, accountOfBinh, "\"9\"", grantOwner)).hasStatus(HttpStatus.PRECONDITION_FAILED);
    }

    private MvcTestResult change(String subject, UUID accountId, String ifMatch, String body) {
        return changeWithIfMatchLines(subject, accountId, List.of(ifMatch), body);
    }

    // Mỗi phần tử là một dòng header If-Match riêng; danh sách rỗng là không gửi header.
    private MvcTestResult changeWithIfMatchLines(String subject, UUID accountId, List<String> ifMatchLines,
                                                 String body) {
        var request = mvc.put().uri("/v1/workspaces/{id}/members/{accountId}", workspaceOfAn, accountId)
                .header("X-Workspace-Id", workspaceOfAn.toString())
                .with(jwt().jwt(token -> token.subject(subject).claim("email", "member@shop.vn")))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        if (!ifMatchLines.isEmpty()) {
            request.header(HttpHeaders.IF_MATCH, ifMatchLines.toArray());
        }
        return request.exchange();
    }

    private MvcTestResult list(String subject) {
        return mvc.get().uri("/v1/workspaces/{id}/members", workspaceOfAn)
                .header("X-Workspace-Id", workspaceOfAn.toString())
                .with(jwt().jwt(token -> token.subject(subject).claim("email", "member@shop.vn")))
                .exchange();
    }

    private UUID createWorkspace(String subject) throws Exception {
        MvcTestResult created = mvc.post().uri("/v1/workspaces")
                .with(jwt().jwt(token -> token.subject(subject).claim("email", "owner@shop.vn")))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Shop\"}")
                .exchange();
        assertThat(created).hasStatus(HttpStatus.CREATED);
        return UUID.fromString(JsonPath.read(created.getResponse().getContentAsString(), "$.id"));
    }

    // Tạo Account nếu chưa có, như GET /v1/me.
    private UUID accountOf(String subject) {
        return CurrentWorkspace.callOutside(() -> accounts.me(subject, "member@shop.vn").getId());
    }
}
