package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.util.UUID;

import com.jayway.jsonpath.JsonPath;

import io.github.hoangduoc0603.commercehub.workspace.application.CurrentWorkspace;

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

// BR-03: một Account sở hữu tối đa 5 Workspace. Request đồng thời: bước 9.
// Đây cũng là lỗi nghiệp vụ đầu tiên, nên test kiểm đủ các field của Problem Details (rest-api.md).
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class WorkspaceLimitTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate transaction;

    // sub ngẫu nhiên: các test dùng chung một DB.
    private final String an = UUID.randomUUID().toString();
    private final String binh = UUID.randomUUID().toString();

    @Test
    void BR03_sixthOwnedWorkspaceRejected() {
        for (int i = 1; i <= 5; i++) {
            assertThat(create(an)).as("Workspace thứ %d", i).hasStatus(HttpStatus.CREATED);
        }

        MvcTestResult sixth = create(an);

        assertThat(sixth).hasStatus(HttpStatus.CONFLICT).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(sixth).bodyJson().extractingPath("$.type")
                .isEqualTo("urn:commerce-hub:problem:workspace-limit-reached");
        assertThat(sixth).bodyJson().extractingPath("$.code").isEqualTo("workspace-limit-reached");
        assertThat(sixth).bodyJson().extractingPath("$.title").isEqualTo("Workspace limit reached");
        assertThat(sixth).bodyJson().extractingPath("$.status").isEqualTo(409);
        assertThat(sixth).bodyJson().extractingPath("$.detail")
                .isEqualTo("An Account can own at most 5 Workspaces");
        assertThat(sixth).bodyJson().extractingPath("$.traceId").asString().matches("[0-9a-f]{32}");
        // Không phải lỗi của một field nào trong body.
        assertThat(sixth).bodyJson().doesNotHavePath("$.errors");

        // Bị từ chối thì không lưu gì.
        assertThat(mvc.get().uri("/v1/me/workspaces")
                .with(jwt().jwt(token -> token.subject(an).claim("email", "br03@shop.vn"))).exchange())
                .bodyJson().extractingPath("$.items.length()").isEqualTo(5);
    }

    @Test
    void BR03_onlyOwnedWorkspacesOfCallerCount() throws Exception {
        // An phải có Account thì mới thêm làm Member được. Lệnh này cũng cho An sở hữu 1 Workspace.
        assertThat(create(an)).hasStatus(HttpStatus.CREATED);
        for (int i = 1; i <= 5; i++) {
            MvcTestResult ofBinh = create(binh);
            assertThat(ofBinh).hasStatus(HttpStatus.CREATED);
            addManager(UUID.fromString(JsonPath.read(ofBinh.getResponse().getContentAsString(), "$.id")), an);
        }

        // An là Member của 6 Workspace nhưng chỉ sở hữu 1, nên vẫn tạo được. Bình đã sở hữu 5 thì không.
        assertThat(create(an)).hasStatus(HttpStatus.CREATED);
        assertThat(create(binh)).hasStatus(HttpStatus.CONFLICT);
    }

    private MvcTestResult create(String subject) {
        return mvc.post().uri("/v1/workspaces")
                .with(jwt().jwt(token -> token.subject(subject).claim("email", "br03@shop.vn")))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"BR-03\"}")
                .exchange();
    }

    // API thêm Member chưa có ở G1 (spec), nên thêm bằng SQL.
    private void addManager(UUID workspaceId, String subject) {
        UUID memberId = UUID.randomUUID();
        CurrentWorkspace.callIn(workspaceId, () -> transaction.execute(status -> {
            jdbc.sql("""
                    insert into member (id, workspace_id, account_id, shop_scope_all, warehouse_scope_all)
                    select ?, ?, id, true, true from account where subject = ?""")
                    .param(memberId).param(workspaceId).param(subject).update();
            return jdbc.sql("insert into member_role (workspace_id, member_id, role) values (?, ?, 'MANAGER')")
                    .param(workspaceId).param(memberId).update();
        }));
    }
}
