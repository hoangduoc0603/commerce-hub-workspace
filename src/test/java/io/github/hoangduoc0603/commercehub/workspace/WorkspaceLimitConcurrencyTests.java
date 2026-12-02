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

// BR-03 khi request đồng thời (G1-03 bước 9). Giới hạn khi gọi tuần tự: WorkspaceLimitTests.
// RANDOM_PORT: Tomcat thật, mỗi request một luồng, một transaction, một connection (cùng cách với MeConcurrencyTests).
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, TestJwtConfiguration.class})
class WorkspaceLimitConcurrencyTests {

    // Một lượt có thể may mắn không chồng nhau, nên chạy nhiều lượt, mỗi lượt một Account mới.
    static final int ROUNDS = 10;
    // Ít hơn pool Hikari (10), bằng pool PgBouncer (8): request chồng nhau trong DB, không xếp hàng chờ connection.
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
    void BR03_concurrentRequestsCannotExceedLimit() throws Exception {
        List<String> rounds = new ArrayList<>();
        for (int round = 0; round < ROUNDS; round++) {
            String token = newToken();
            for (int i = 0; i < 4; i++) {
                assertThat(create(token).getStatusCode().value()).isEqualTo(201);
            }
            rounds.add(createConcurrently(token));
        }
        // Còn đúng một chỗ: một request thành công, các request khác nhận 409 (không phải 500).
        assertThat(rounds).allSatisfy(line -> assertThat(line).isEqualTo("201=1 409=7 other=0 owned=5"));
    }

    // Account chưa tồn tại thì chưa có dòng account để khóa: request đầu tạo dòng đó, các request khác phải chờ.
    @Test
    void BR03_concurrentFirstRequestsCannotExceedLimit() throws Exception {
        List<String> rounds = new ArrayList<>();
        for (int round = 0; round < ROUNDS; round++) {
            rounds.add(createConcurrently(newToken()));
        }
        assertThat(rounds).allSatisfy(line -> assertThat(line).isEqualTo("201=5 409=3 other=0 owned=5"));
    }

    // Gửi 8 request cùng lúc, trả một dòng tóm tắt để khi đỏ thấy ngay kết quả của từng lượt.
    private String createConcurrently(String token) throws Exception {
        // Vạch xuất phát: các luồng chờ nhau rồi cùng gửi.
        CyclicBarrier start = new CyclicBarrier(CONCURRENT_CALLS);
        List<Future<ResponseEntity<String>>> calls = new ArrayList<>();
        // close() chờ mọi việc xong, nên sau khối này mọi Future đã có kết quả.
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < CONCURRENT_CALLS; i++) {
                calls.add(pool.submit(() -> {
                    start.await();
                    return create(token);
                }));
            }
        }
        int created = 0;
        int rejected = 0;
        int other = 0;
        for (var call : calls) {
            ResponseEntity<String> response = call.get();
            int status = response.getStatusCode().value();
            if (status == 201) {
                created++;
            } else if (status == 409
                    && "workspace-limit-reached".equals(JsonPath.read(response.getBody(), "$.code"))) {
                rejected++;
            } else {
                other++;
            }
        }
        return "201=%d 409=%d other=%d owned=%d".formatted(created, rejected, other, countMine(token));
    }

    private ResponseEntity<String> create(String token) {
        return client.post().uri("/v1/workspaces")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"name\": \"BR-03\"}")
                .retrieve()
                // Mặc định RestClient ném exception với 4xx, 5xx; ở đây cần đếm status.
                .onStatus(status -> true, (request, response) -> { })
                .toEntity(String.class);
    }

    // Mỗi Account ở test này chỉ là Member của Workspace mình sở hữu, nên số mục bằng số Workspace sở hữu.
    private int countMine(String token) {
        String body = client.get().uri("/v1/me/workspaces")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .retrieve()
                .body(String.class);
        return JsonPath.read(body, "$.items.length()");
    }

    private String newToken() throws Exception {
        return jwts.sign(jwts.validClaims().subject(UUID.randomUUID().toString())
                .claim("email", "br03@shop.vn").build());
    }
}
