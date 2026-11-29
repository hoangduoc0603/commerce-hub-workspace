package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.RestClient;

// Tiêu chí nghiệm thu 3 của G1-02: request đồng thời ở lần gọi đầu với cùng sub cho đúng một dòng account, và không
// request nào lỗi. Case kỹ thuật: JIT provisioning khi đồng thời (check-then-act dưới READ COMMITTED).
// RANDOM_PORT: Tomcat thật, mỗi request một luồng (virtual thread), một transaction, một connection, như trên lab.
// MockMvc chạy request trên luồng gọi nó, không mô phỏng được điều đó.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, TestJwtConfiguration.class})
class MeConcurrencyTests {

    // Mỗi lượt một sub mới. Một lượt có thể may mắn không chồng nhau; 20 lượt thì gần như không thể (code bước 5:
    // 20/20 lượt đỏ).
    static final int ROUNDS = 20;
    // Ít hơn pool Hikari (10) và pool PgBouncer (8): request chồng nhau trong DB chứ không xếp hàng chờ connection.
    static final int CONCURRENT_CALLS = 8;

    @LocalServerPort
    int port;

    @Autowired
    TestJwts jwts;

    // Đếm dòng trực tiếp: API luôn trả MỘT Account, nên không phân biệt được 1 dòng với 8 dòng. Chạy bằng workspace_app
    // qua PgBouncer như mọi truy vấn của test.
    @Autowired
    JdbcClient jdbc;

    @Test
    void F1_1a_concurrentFirstCallsCreateExactlyOneAccount() throws Exception {
        RestClient client = RestClient.create("http://localhost:" + port);
        List<String> rounds = new ArrayList<>();
        for (int round = 0; round < ROUNDS; round++) {
            String subject = UUID.randomUUID().toString();
            // Token ký thật, có email như token người dùng Keycloak; validClaims() cho phép đè sub.
            String token = jwts.sign(jwts.validClaims().subject(subject).claim("email", "race@shop.vn").build());
            // Vạch xuất phát: 8 luồng chờ nhau rồi cùng gửi, để các transaction chồng lên nhau.
            CyclicBarrier start = new CyclicBarrier(CONCURRENT_CALLS);
            List<Future<ResponseEntity<String>>> calls = new ArrayList<>();
            // try-with-resources: close() chờ mọi việc xong (Java 19+), nên sau khối này mọi Future đã có kết quả.
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                for (int i = 0; i < CONCURRENT_CALLS; i++) {
                    calls.add(pool.submit(() -> {
                        start.await();
                        return client.get().uri("/v1/me")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                                .retrieve()
                                // Mặc định RestClient ném exception với 4xx/5xx; ta cần đếm status nên nhận mọi status.
                                .onStatus(status -> true, (request, response) -> { })
                                .toEntity(String.class);
                    }));
                }
            }
            List<Integer> statuses = new ArrayList<>();
            List<String> ids = new ArrayList<>();
            for (var call : calls) {
                ResponseEntity<String> response = call.get();
                statuses.add(response.getStatusCode().value());
                if (response.getStatusCode().is2xxSuccessful()) {
                    ids.add(JsonPath.read(response.getBody(), "$.id"));
                }
            }
            long rows = jdbc.sql("select count(*) from account where subject = ?")
                    .param(subject).query(Long.class).single();
            // Một dòng tóm tắt mỗi lượt: khi đỏ, thông báo lỗi cho thấy ngay lượt nào, bao nhiêu 500, bao nhiêu dòng.
            rounds.add("round %d: statuses=%s distinctIds=%d rows=%d"
                    .formatted(round, statuses, ids.stream().distinct().count(), rows));
        }
        assertThat(rounds).allSatisfy(line -> assertThat(line)
                .contains("statuses=" + List.of(200, 200, 200, 200, 200, 200, 200, 200))
                .endsWith("distinctIds=1 rows=1"));
    }
}
