package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

// GET /v1/workspaces/{id}/members (F1.2a, F1.2b). Member thứ hai thêm bằng MemberService.add: cùng đường ghi với API,
// không chèn SQL thẳng (quyết định G1-05: ticket 07 phát MemberChanged ở đường này).
// Mỗi test dùng sub ngẫu nhiên: các test dùng chung một DB.
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class MemberApiTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    MemberService members;

    @Autowired
    AccountService accounts;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate transaction;

    private final String an = UUID.randomUUID().toString();
    private final String binh = UUID.randomUUID().toString();
    private final UUID shopA = UUID.randomUUID();
    private final UUID shopB = UUID.randomUUID();

    private UUID workspaceOfAn;
    private UUID accountOfAn;
    private UUID accountOfBinh;

    // An tạo Workspace (Owner). Bình là Vận hành của Shop A, B và Kho của mọi Warehouse.
    @BeforeEach
    void anOwnsWorkspaceWithBinhAsOperator() throws Exception {
        workspaceOfAn = createWorkspace(an);
        accountOfAn = accountOf(an);
        accountOfBinh = accountOf(binh);
        members.add(workspaceOfAn, accountOfBinh, Set.of(Role.WAREHOUSE_KEEPER, Role.OPERATOR),
                new Scope(false, List.of(shopA, shopB)), Scope.ALL);
    }

    @Test
    void F1_2a_listsMembersWithVersion() {
        MvcTestResult result = list(an, workspaceOfAn, workspaceOfAn);

        assertThat(result).hasStatus(HttpStatus.OK).hasContentType(MediaType.APPLICATION_JSON);
        assertThat(result).bodyJson().extractingPath("$.items.length()").isEqualTo(2);
        // Sắp theo ID của Member (UUIDv7, thứ tự tạo): Owner trước.
        assertThat(result).bodyJson().extractingPath("$.items[0].accountId").isEqualTo(accountOfAn.toString());
        assertThat(result).bodyJson().extractingPath("$.items[0].roles").isEqualTo(List.of("OWNER"));
        assertThat(result).bodyJson().extractingPath("$.items[0].shopScope.all").isEqualTo(true);
        assertThat(result).bodyJson().extractingPath("$.items[0].shopScope.ids").isEqualTo(List.of());
        assertThat(result).bodyJson().extractingPath("$.items[0].version").isEqualTo(0);

        assertThat(result).bodyJson().extractingPath("$.items[1].accountId").isEqualTo(accountOfBinh.toString());
        // Thứ tự theo enum, không theo thứ tự truyền vào.
        assertThat(result).bodyJson().extractingPath("$.items[1].roles")
                .isEqualTo(List.of("OPERATOR", "WAREHOUSE_KEEPER"));
        assertThat(result).bodyJson().extractingPath("$.items[1].shopScope.all").isEqualTo(false);
        assertThat(result).bodyJson().extractingPath("$.items[1].shopScope.ids")
                .isEqualTo(List.of(shopA.toString(), shopB.toString()));
        assertThat(result).bodyJson().extractingPath("$.items[1].warehouseScope.all").isEqualTo(true);
        assertThat(result).bodyJson().extractingPath("$.items[1].warehouseScope.ids").isEqualTo(List.of());
        assertThat(result).bodyJson().extractingPath("$.items[1].version").isEqualTo(0);
    }

    @Test
    void F1_2a_anyMemberCanListMembers() {
        // Chỉ việc ĐỔI Role, Scope giới hạn cho Owner (quyết định G1-05); đọc thì mọi Member.
        assertThat(list(binh, workspaceOfAn, workspaceOfAn)).hasStatus(HttpStatus.OK)
                .bodyJson().extractingPath("$.items.length()").isEqualTo(2);
    }

    @Test
    void BR04_membersOfOtherWorkspaceReturn404() throws Exception {
        UUID secondOfAn = createWorkspace(an);

        // Header là Workspace thứ nhất, đường dẫn là Workspace thứ hai: RLS chỉ thấy Workspace của header, nên phải 404,
        // không được trả danh sách rỗng.
        assertThat(list(an, workspaceOfAn, secondOfAn)).hasStatus(HttpStatus.NOT_FOUND);
        // Không phải Member: filter trả 404.
        assertThat(list(UUID.randomUUID().toString(), workspaceOfAn, workspaceOfAn)).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void F1_2a_addMemberCannotGrantOwner() {
        UUID chi = accountOf(UUID.randomUUID().toString());

        // G1 không gán OWNER sau khi tạo Workspace (quyết định G1-05). Lỗi của nơi gọi, không phải dữ liệu người dùng.
        assertThatThrownBy(() -> members.add(workspaceOfAn, chi, Set.of(Role.OWNER), Scope.ALL, Scope.ALL))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> members.add(workspaceOfAn, chi, Set.of(), Scope.ALL, Scope.ALL))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(memberCount(workspaceOfAn)).isEqualTo(2);
    }

    private MvcTestResult list(String subject, UUID headerWorkspace, UUID pathWorkspace) {
        return mvc.get().uri("/v1/workspaces/{id}/members", pathWorkspace)
                .header("X-Workspace-Id", headerWorkspace.toString())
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

    private int memberCount(UUID workspaceId) {
        return CurrentWorkspace.callIn(workspaceId, () -> transaction.execute(status ->
                jdbc.sql("select count(*) from member").query(Integer.class).single()));
    }
}
