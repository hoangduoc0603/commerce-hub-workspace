package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

// Tiêu chí nghiệm thu 3 của G1-04 (F1.1c): nhiều request song song cùng key không bao giờ tạo hai Workspace.
// Request đến khi request đầu chưa commit nhận 409 idempotency-key-in-use; đến sau thì nhận response lần đầu.
// RANDOM_PORT: Tomcat thật, mỗi request một luồng, một transaction, một connection (cùng cách với MeConcurrencyTests).
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, TestJwtConfiguration.class})
class IdempotencyKeyConcurrencyTests {

    // Một lượt có thể may mắn không chồng nhau, nên chạy nhiều lượt, mỗi lượt một Account và một key mới.
    static final int ROUNDS = 10;
    // Bằng pool PgBouncer (8): request chồng nhau trong DB, không xếp hàng chờ connection.
    static final int CONCURRENT_CALLS = 8;

    @LocalServerPort
    int port;

    @Autowired
    TestJwts jwts;

    RestClient client;

    @BeforeEach
    void setUp() {
        client = RestClient.create("http://localhost:" + port);
    }

    @Test
    void F1_1c_concurrentRequestsWithSameKeyCreateOneWorkspace() throws Exception {
        List<String> rounds = new ArrayList<>();
        for (int round = 0; round < ROUNDS; round++) {
            String token = jwts.sign(jwts.validClaims().subject(UUID.randomUUID().toString())
                    .claim("email", "g104@shop.vn").build());
            // Tạo Account trước: lần đầu thì request thua chờ ở INSERT account (MeConcurrencyTests), không tới advisory lock.
            client.get().uri("/v1/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token).retrieve().toBodilessEntity();
            rounds.add(createConcurrently(token, "\"" + UUID.randomUUID() + "\""));
        }
        // Mỗi lượt: không 5xx hay mã lạ, đúng một Workspace, mọi 201 cùng một body.
        assertThat(rounds).allSatisfy(line -> assertThat(line).endsWith("other=0 owned=1 bodies=1"));
    }

    // Gửi 8 request cùng key cùng body cùng lúc, trả một dòng tóm tắt để khi đỏ thấy ngay kết quả của từng lượt.
    private String createConcurrently(String token, String key) throws Exception {
        CyclicBarrier start = new CyclicBarrier(CONCURRENT_CALLS);
        List<Future<ResponseEntity<String>>> calls = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < CONCURRENT_CALLS; i++) {
                calls.add(pool.submit(() -> {
                    start.await();
                    return client.post().uri("/v1/workspaces")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                            .header("Idempotency-Key", key)
                            .contentType(MediaType.APPLICATION_JSON)
                            .body("{\"name\": \"F1.1c\"}")
                            .retrieve()
                            .onStatus(status -> true, (request, response) -> { })
                            .toEntity(String.class);
                }));
            }
        }
        int created = 0;
        int inUse = 0;
        int other = 0;
        List<String> bodies = new ArrayList<>();
        for (var call : calls) {
            ResponseEntity<String> response = call.get();
            int status = response.getStatusCode().value();
            if (status == 201) {
                created++;
                bodies.add(response.getBody());
            } else if (status == 409
                    && "idempotency-key-in-use".equals(JsonPath.read(response.getBody(), "$.code"))) {
                inUse++;
            } else {
                other++;
            }
        }
        return "201=%d 409=%d other=%d owned=%d bodies=%d"
                .formatted(created, inUse, other, countMine(token), bodies.stream().distinct().count());
    }

    private int countMine(String token) {
        String body = client.get().uri("/v1/me/workspaces")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .retrieve()
                .body(String.class);
        return JsonPath.read(body, "$.items.length()");
    }
}
