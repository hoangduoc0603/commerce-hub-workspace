package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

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
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.RestClient;

// G1-05 bước 6 (F1.2a): hai PUT cùng If-Match "0" chen nhau. Cả hai cùng đọc version 0 nên cùng qua phép so If-Match
// (bước 5); chỉ @Version (UPDATE ... WHERE version = ?) chặn được request thứ hai.
// Không dựa vào may rủi về thời gian: một connection riêng giữ khóa dòng member (FOR UPDATE). SELECT thường không bị
// khóa này chặn, nên cả hai request đọc xong, so If-Match xong, rồi cùng chờ ở UPDATE. Thấy hai request đang chờ
// khóa thì nhả: request chạy sau thấy version đã thành 1, UPDATE khớp 0 dòng.
// RANDOM_PORT: Tomcat thật, mỗi request một luồng và một connection qua PgBouncer (rest-api.md: test song song chạy qua
// PgBouncer).
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, TestJwtConfiguration.class})
class MemberChangeConcurrencyTests {

    // Hai body khác nhau ở Scope (cột của bảng member), để kể cả khi không có @Version vẫn có UPDATE member và hai
    // request vẫn gặp nhau ở khóa dòng.
    private static final String MANAGER_ALL_SHOPS = """
            {"roles": ["MANAGER"], "shopScope": {"all": true, "ids": []}, "warehouseScope": {"all": true, "ids": []}}""";
    private static final String ACCOUNTANT_NO_SHOP = """
            {"roles": ["ACCOUNTANT"], "shopScope": {"all": false, "ids": []}, "warehouseScope": {"all": true, "ids": []}}""";

    @LocalServerPort
    int port;

    @Autowired
    TestJwts jwts;

    @Autowired
    MemberService members;

    @Autowired
    AccountService accounts;

    @Autowired
    DataSource dataSource;

    @Autowired
    JdbcClient jdbc;

    RestClient client;

    @BeforeEach
    void setUp() {
        client = RestClient.create("http://localhost:" + port);
    }

    @Test
    void F1_2a_concurrentChangesWithSameIfMatchGiveOne200AndOne412() throws Exception {
        String an = UUID.randomUUID().toString();
        String tokenOfAn = token(an);
        UUID workspace = createWorkspace(tokenOfAn);
        UUID binh = CurrentWorkspace.callOutside(() -> accounts.me(UUID.randomUUID().toString(), "binh@shop.vn").getId());
        members.add(workspace, binh, Set.of(Role.OPERATOR), new Scope(false, List.of(UUID.randomUUID())), Scope.ALL);

        List<ResponseEntity<String>> responses;
        try (Connection locker = dataSource.getConnection()) {
            locker.setAutoCommit(false);
            lockMemberRow(locker, workspace, binh);
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                Future<ResponseEntity<String>> first =
                        pool.submit(() -> change(tokenOfAn, workspace, binh, MANAGER_ALL_SHOPS));
                Future<ResponseEntity<String>> second =
                        pool.submit(() -> change(tokenOfAn, workspace, binh, ACCOUNTANT_NO_SHOP));
                try {
                    awaitWaitingForLocks(2);
                } finally {
                    // Luôn nhả, kể cả khi chờ quá hạn: không thì pool.close() chờ hai request mãi.
                    locker.rollback();
                }
                responses = List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
            }
        }

        List<Integer> statuses = responses.stream().map(response -> response.getStatusCode().value()).sorted().toList();
        assertThat(statuses).as("statuses").containsExactly(200, 412);
        ResponseEntity<String> lost = responses.stream()
                .filter(response -> response.getStatusCode().value() == 412).findFirst().orElseThrow();
        // Cùng dạng 412 với If-Match cũ (bước 5): client không cần phân biệt hai trường hợp, đều đọc lại rồi thử lại.
        assertThat(lost.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat((String) JsonPath.read(lost.getBody(), "$.detail"))
                .isEqualTo("The resource has changed; read it again and retry");

        // Đúng một lần ghi: version 1, và Role là của request thắng, không lẫn của request thua.
        ResponseEntity<String> won = responses.stream()
                .filter(response -> response.getStatusCode().value() == 200).findFirst().orElseThrow();
        String listed = client.get().uri("/v1/workspaces/{id}/members", workspace)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenOfAn)
                .header("X-Workspace-Id", workspace.toString())
                .retrieve()
                .body(String.class);
        assertThat((Integer) JsonPath.read(listed, "$.items[1].version")).isEqualTo(1);
        assertThat((List<String>) JsonPath.read(listed, "$.items[1].roles"))
                .isEqualTo(JsonPath.read(won.getBody(), "$.roles"));
    }

    private ResponseEntity<String> change(String token, UUID workspace, UUID accountId, String body) {
        return client.put().uri("/v1/workspaces/{id}/members/{accountId}", workspace, accountId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("X-Workspace-Id", workspace.toString())
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .onStatus(status -> true, (request, response) -> { })
                .toEntity(String.class);
    }

    // Khóa dòng member tới khi locker rollback. Transaction của locker phải tự khai báo Workspace cho RLS.
    private static void lockMemberRow(Connection locker, UUID workspace, UUID accountId) throws Exception {
        try (PreparedStatement scope = locker.prepareStatement("select set_config('app.workspace_id', ?, true)")) {
            scope.setString(1, workspace.toString());
            scope.execute();
        }
        try (PreparedStatement lock = locker.prepareStatement(
                "select id from member where workspace_id = ? and account_id = ? for update")) {
            lock.setObject(1, workspace);
            lock.setObject(2, accountId);
            assertThat(lock.executeQuery().next()).as("member row locked").isTrue();
        }
    }

    // Đếm đúng các câu UPDATE member đang chờ khóa, không đếm khóa chờ của connection khác trong DB.
    // pg_stat_activity cho thấy query của cùng role, mà mọi connection của test dùng chung role của ứng dụng.
    private void awaitWaitingForLocks(int expected) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        long waiting = 0;
        while (Instant.now().isBefore(deadline)) {
            waiting = jdbc.sql("""
                    select count(*) from pg_stat_activity
                    where wait_event_type = 'Lock' and query like 'update member %'""")
                    .query(Long.class).single();
            if (waiting >= expected) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("expected %d requests waiting for the row lock, saw %d".formatted(expected, waiting));
    }

    private String token(String subject) {
        return jwts.sign(jwts.validClaims().subject(subject).claim("email", "owner@shop.vn").build());
    }

    private UUID createWorkspace(String token) {
        String created = client.post().uri("/v1/workspaces")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"name\": \"Shop\"}")
                .retrieve()
                .body(String.class);
        return UUID.fromString(JsonPath.read(created, "$.id"));
    }
}
