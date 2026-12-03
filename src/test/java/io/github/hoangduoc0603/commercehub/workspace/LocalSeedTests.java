package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;
// jwt(): đặt sẵn JwtAuthenticationToken vào SecurityContext, không qua JwtDecoder (JwtAuthenticationTests kiểm).
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

// Profile local seed idempotent một Account, một Workspace, một Owner (spec G1 story 118, arc42 8.12).
// Context riêng (profile khác) nên seed chạy đúng một lần lúc khởi động, như bootRun trên Mac.
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
@Import(TestcontainersConfiguration.class)
class LocalSeedTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ApplicationContext context;

    // Account dev lấy từ application-local.yaml. Chưa khai báo thì "missing": không Account nào có sub này.
    @Value("${commerce-hub.local-seed.subject:missing}")
    String subject;

    @Value("${commerce-hub.local-seed.email:missing}")
    String email;

    @Test
    void localProfileSeedsAccountWorkspaceAndOwner() {
        assertSeededOnce();

        // Đăng nhập bằng đúng sub của Account dev thì thấy Workspace seed với Role OWNER.
        MvcTestResult mine = mvc.get().uri("/v1/me/workspaces")
                .with(jwt().jwt(token -> token.subject(subject).claim("email", email)))
                .exchange();
        assertThat(mine).hasStatus(HttpStatus.OK);
        assertThat(mine).bodyJson().extractingPath("$.items.length()").isEqualTo(1);
        assertThat(mine).bodyJson().extractingPath("$.items[0].roles").isEqualTo(List.of("OWNER"));
    }

    @Test
    void localSeedRunsAgainWithoutDuplicating() throws Exception {
        // Mỗi lần bootRun là một lần khởi động nữa trên cùng DB: chạy lại runner seed hai lần.
        // Chỉ chạy runner seed (tìm theo tên class, LocalSeed là package-private): runner khác thêm sau này có thể có
        // tác dụng phụ không liên quan tới seed.
        List<ApplicationRunner> seeds = context.getBeansOfType(ApplicationRunner.class).values().stream()
                .filter(runner -> runner.getClass().getSimpleName().startsWith("LocalSeed"))
                .toList();
        assertThat(seeds).as("runner seed của profile local").hasSize(1);
        ApplicationArguments args = new DefaultApplicationArguments();
        seeds.getFirst().run(args);
        seeds.getFirst().run(args);
        assertSeededOnce();
    }

    private void assertSeededOnce() {
        List<UUID> accounts = jdbc.sql("select id from account where subject = ?")
                .param(subject).query(UUID.class).list();
        assertThat(accounts).as("Account dev").hasSize(1);
        UUID accountId = accounts.getFirst();
        // Hàm _lookup bỏ qua RLS (SECURITY DEFINER), đếm được mà không cần khai báo Workspace.
        assertThat(jdbc.sql("select lookup_workspace_ids(?)").param(accountId).query(UUID.class).list())
                .as("Workspace mà Account dev là Member").hasSize(1);
        assertThat(jdbc.sql("select lookup_owned_workspace_count(?)").param(accountId).query(Long.class).single())
                .as("Workspace mà Account dev là Owner").isEqualTo(1L);
    }
}
