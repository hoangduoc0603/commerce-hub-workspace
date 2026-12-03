package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;
// jwt(): đặt sẵn JwtAuthenticationToken vào SecurityContext, không qua JwtDecoder (JwtAuthenticationTests kiểm).
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import com.jayway.jsonpath.JsonPath;

import io.github.hoangduoc0603.commercehub.workspace.application.CurrentWorkspace;

import org.jspecify.annotations.Nullable;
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
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MockMvcTester.MockMvcRequestBuilder;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

// Idempotency-Key cho POST /v1/workspaces (F1.1c, G1-04, rest-api.md mục "Idempotency-Key").
// Mỗi test dùng sub và key ngẫu nhiên: các lớp test dùng chung một DB.
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class IdempotencyKeyApiTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate transaction;

    private final String an = UUID.randomUUID().toString();
    private final String binh = UUID.randomUUID().toString();
    // Structured Field String (draft §2.1): giá trị nằm trong ngoặc kép.
    private final String key = "\"" + UUID.randomUUID() + "\"";

    // --- Bước 3: lưu và trả lại ---

    @Test
    void F1_1c_sameKeySameBodyReturnsFirstResponse() throws Exception {
        MvcTestResult first = create(an, key, "Shop An");
        MvcTestResult second = create(an, key, "Shop An");

        assertThat(first).hasStatus(HttpStatus.CREATED);
        assertThat(second).hasStatus(HttpStatus.CREATED).hasContentType(MediaType.APPLICATION_JSON);
        // Giống hệt từng byte, kể cả Location: client không phân biệt được lần gửi lại với lần đầu.
        assertThat(body(second)).isEqualTo(body(first));
        assertThat(second.getResponse().getHeader("Location")).isEqualTo(first.getResponse().getHeader("Location"));
        assertThat(workspaceCount(an)).isEqualTo(1);
    }

    @Test
    void F1_1c_bodyDifferingOnlyInFormattingIsTheSameRequest() throws Exception {
        // Fingerprint tính trên request đã chuẩn hóa, không trên byte thô (rest-api.md).
        MvcTestResult first = post(an, key, "{\"name\":\"Shop An\"}");
        MvcTestResult second = post(an, key, "{ \"name\" :  \"  Shop An \" }");

        assertThat(second).hasStatus(HttpStatus.CREATED);
        assertThat(idOf(second)).isEqualTo(idOf(first));
        assertThat(workspaceCount(an)).isEqualTo(1);
    }

    @Test
    void F1_1c_sameKeyInTwoAccountsCreatesTwoWorkspaces() throws Exception {
        // Key là phạm vi của Account: hai người tình cờ trùng key không ảnh hưởng nhau.
        MvcTestResult ofAn = create(an, key, "Shop");
        MvcTestResult ofBinh = create(binh, key, "Shop");

        assertThat(ofAn).hasStatus(HttpStatus.CREATED);
        assertThat(ofBinh).hasStatus(HttpStatus.CREATED);
        assertThat(idOf(ofBinh)).isNotEqualTo(idOf(ofAn));
    }

    @Test
    void F1_1c_requestsWithoutKeyAreNotDeduplicated() {
        // Header không bắt buộc (G1-04): thiếu header thì chạy như trước.
        assertThat(create(an, null, "Shop An")).hasStatus(HttpStatus.CREATED);
        assertThat(create(an, null, "Shop An")).hasStatus(HttpStatus.CREATED);

        assertThat(workspaceCount(an)).isEqualTo(2);
    }

    @Test
    void BR03_replayOfFifthWorkspaceIsNotRejectedByLimit() throws Exception {
        for (int i = 0; i < 4; i++) {
            assertThat(create(an, null, "Shop " + i)).hasStatus(HttpStatus.CREATED);
        }
        MvcTestResult fifth = create(an, key, "Shop 5");
        // Đã sở hữu 5 Workspace. Gửi lại lệnh tạo cái thứ 5 vẫn là lần gửi lại, không phải Workspace thứ 6.
        MvcTestResult replay = create(an, key, "Shop 5");

        assertThat(fifth).hasStatus(HttpStatus.CREATED);
        assertThat(replay).hasStatus(HttpStatus.CREATED);
        assertThat(body(replay)).isEqualTo(body(fifth));
        assertThat(workspaceCount(an)).isEqualTo(5);
    }

    @Test
    void F1_1c_keyIsStoredWithResponseAndRequestHash() throws Exception {
        UUID id = idOf(create(an, key, "Shop An"));

        Stored stored = outside(() -> jdbc.sql("""
                select k.status, (k.response ->> 'id')::uuid as id, k.response ->> 'name' as name,
                       octet_length(k.request_hash) as hash_bytes
                from idempotency_key k join account a on a.id = k.account_id
                where a.subject = ? and k.key = ?""")
                .param(an).param(rawKey()).query(Stored.class).single());

        // Lưu phần bên trong ngoặc kép, không lưu dấu ngoặc.
        assertThat(stored).isEqualTo(new Stored(201, id, "Shop An", 32));
    }

    static Stream<Arguments> malformedKeys() {
        return Stream.of(
                Arguments.of("không có ngoặc kép", List.of("abc")),
                Arguments.of("rỗng", List.of("\"\"")),
                Arguments.of("có khoảng trắng", List.of("\"a b\"")),
                Arguments.of("ký tự ngoài ASCII", List.of("\"khóa\"")),
                Arguments.of("dài 256 ký tự", List.of("\"" + "k".repeat(256) + "\"")),
                // Hai header gộp lại thành "a","b": không còn là một Item (RFC 9651).
                Arguments.of("hai header", List.of("\"a\"", "\"b\"")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("malformedKeys")
    void F1_1c_malformedKeyReturns400WithoutCreating(String description, List<String> values) throws Exception {
        MockMvcRequestBuilder request = mvc.post().uri("/v1/workspaces")
                .with(jwt().jwt(token -> token.subject(an).claim("email", "g104@shop.vn")))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"Shop An\"}")
                .header("Idempotency-Key", values.toArray());
        MvcTestResult result = request.exchange();

        ProblemDetailsTests.assertGenericProblem(result, HttpStatus.BAD_REQUEST);
        // Không lặp lại giá trị client gửi (rest-api.md). Giá trị quá ngắn thì chữ nào cũng có thể trùng: bỏ qua.
        String sent = values.getFirst().replace("\"", "");
        if (sent.length() >= 3) {
            assertThat(body(result)).doesNotContain(sent);
        }
        assertThat(workspaceCount(an)).isZero();
    }

    // --- Bước 4: cùng key, khác request ---

    @Test
    void F1_1c_sameKeyDifferentBodyReturns422() throws Exception {
        MvcTestResult first = create(an, key, "Shop An");
        MvcTestResult reused = create(an, key, "Shop Khác");

        assertThat(reused).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
                .hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(reused).bodyJson().extractingPath("$.type")
                .isEqualTo("urn:commerce-hub:problem:idempotency-key-reused");
        assertThat(reused).bodyJson().extractingPath("$.code").isEqualTo("idempotency-key-reused");
        assertThat(reused).bodyJson().extractingPath("$.title").isEqualTo("Idempotency-Key reused");
        assertThat(reused).bodyJson().extractingPath("$.status").isEqualTo(422);
        assertThat(reused).bodyJson().extractingPath("$.detail")
                .isEqualTo("Idempotency-Key has already been used with a different request");
        assertThat(reused).bodyJson().extractingPath("$.traceId").asString().matches("[0-9a-f]{32}");
        // Draft §2.6: khác fingerprint thì KHÔNG trả response cũ, và không lộ request cũ hay mới.
        assertThat(body(reused)).doesNotContain(idOf(first).toString(), "Shop An", "Shop Khác");
        assertThat(workspaceCount(an)).isEqualTo(1);

        // Key vẫn thuộc request đầu: gửi lại đúng request đó vẫn nhận response lần đầu.
        MvcTestResult replay = create(an, key, "Shop An");
        assertThat(replay).hasStatus(HttpStatus.CREATED);
        assertThat(body(replay)).isEqualTo(body(first));
    }

    @Test
    void BR03_reusedKeyIsReportedBeforeWorkspaceLimit() {
        for (int i = 0; i < 4; i++) {
            assertThat(create(an, null, "Shop " + i)).hasStatus(HttpStatus.CREATED);
        }
        assertThat(create(an, key, "Shop 5")).hasStatus(HttpStatus.CREATED);

        // Đã sở hữu 5 Workspace. Lỗi đúng là dùng sai key (422), không phải hết hạn mức (409).
        assertThat(create(an, key, "Shop 6")).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
    }

    // --- Bước 5: request trùng đang chạy ---

    @Test
    void F1_1c_keyInUseReturns409() throws Exception {
        UUID account = accountOf(an);
        MvcTestResult inUse;
        // Connection khác giữ khóa của (Account, key): như request đầu chưa commit.
        try (AutoCloseable held = holdLock(account, rawKey())) {
            inUse = create(an, key, "Shop An");
        }

        assertThat(inUse).hasStatus(HttpStatus.CONFLICT).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(inUse).bodyJson().extractingPath("$.type")
                .isEqualTo("urn:commerce-hub:problem:idempotency-key-in-use");
        assertThat(inUse).bodyJson().extractingPath("$.code").isEqualTo("idempotency-key-in-use");
        assertThat(inUse).bodyJson().extractingPath("$.title").isEqualTo("Idempotency-Key in use");
        assertThat(inUse).bodyJson().extractingPath("$.status").isEqualTo(409);
        assertThat(inUse).bodyJson().extractingPath("$.detail")
                .isEqualTo("A request with this Idempotency-Key is still being processed");
        assertThat(inUse).bodyJson().extractingPath("$.traceId").asString().matches("[0-9a-f]{32}");
        assertThat(workspaceCount(an)).isZero();

        // Khóa đã nhả, request "đầu" không tạo gì: gửi lại là chạy thật.
        assertThat(create(an, key, "Shop An")).hasStatus(HttpStatus.CREATED);
        assertThat(workspaceCount(an)).isEqualTo(1);
    }

    @Test
    void F1_1c_lockIsPerAccountAndKey() throws Exception {
        UUID account = accountOf(an);
        try (AutoCloseable held = holdLock(account, rawKey())) {
            // Cùng key, Account khác; cùng Account, key khác; không có key: đều không bị chặn.
            assertThat(create(binh, key, "Shop")).hasStatus(HttpStatus.CREATED);
            assertThat(create(an, "\"" + UUID.randomUUID() + "\"", "Shop")).hasStatus(HttpStatus.CREATED);
            assertThat(create(an, null, "Shop")).hasStatus(HttpStatus.CREATED);
        }
    }

    @Test
    void F1_1c_lockIsReleasedWhenRequestEnds() {
        assertThat(create(an, key, "Shop An")).hasStatus(HttpStatus.CREATED);
        assertThat(create(an, key, "Shop Khác")).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);

        // Thành công hay lỗi, transaction kết thúc thì khóa nhả. Khóa cấp session (pg_try_advisory_lock) thì ở lại trên
        // server connection của PgBouncer. Đọc pg_locks vì thử lấy lại khóa không phát hiện được: PgBouncer hay giao
        // lại đúng connection đó, và session đang giữ khóa thì lấy lại được.
        long held = outside(() -> jdbc.sql("""
                select count(*) from pg_locks
                where locktype = 'advisory' and database = (select oid from pg_database where datname = current_database())""")
                .query(Long.class).single());
        assertThat(held).isZero();
    }

    // --- Hỗ trợ ---

    private MvcTestResult create(String subject, @Nullable String idempotencyKey, String name) {
        return post(subject, idempotencyKey, "{\"name\": \"" + name + "\"}");
    }

    private MvcTestResult post(String subject, @Nullable String idempotencyKey, String body) {
        MockMvcRequestBuilder request = mvc.post().uri("/v1/workspaces")
                .with(jwt().jwt(token -> token.subject(subject).claim("email", "g104@shop.vn")))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        if (idempotencyKey != null) {
            request = request.header("Idempotency-Key", idempotencyKey);
        }
        return request.exchange();
    }

    private String rawKey() {
        return key.substring(1, key.length() - 1);
    }

    // Tạo Account (GET /v1/me) rồi trả ID.
    private UUID accountOf(String subject) {
        assertThat(mvc.get().uri("/v1/me")
                .with(jwt().jwt(token -> token.subject(subject).claim("email", "g104@shop.vn"))))
                .hasStatus(HttpStatus.OK);
        return outside(() -> jdbc.sql("select id from account where subject = ?")
                .param(subject).query(UUID.class).single());
    }

    // Giữ advisory lock của (Account, key) trong một transaction trên luồng khác, tới khi close().
    // Số khóa tính bằng SQL theo đúng công thức của rest-api.md (8 byte đầu của SHA-256("<account_id>:<key>"), big-endian),
    // không gọi code của service: test kiểm hợp đồng, không lặp lại cài đặt.
    private AutoCloseable holdLock(UUID accountId, String rawKey) throws Exception {
        CompletableFuture<Boolean> acquired = new CompletableFuture<>();
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService holder = Executors.newSingleThreadExecutor();
        Future<?> done = holder.submit(() -> outside(() -> {
            try {
                acquired.complete(jdbc.sql("""
                        select pg_try_advisory_xact_lock(
                            ('x' || encode(substring(sha256(convert_to(?, 'UTF8')) from 1 for 8), 'hex'))::bit(64)::bigint)""")
                        .param(accountId + ":" + rawKey).query(Boolean.class).single());
                release.await(30, TimeUnit.SECONDS);
            } catch (Exception e) {
                acquired.completeExceptionally(e);
            }
            return null;
        }));
        AutoCloseable close = () -> {
            release.countDown();
            try {
                done.get(10, TimeUnit.SECONDS);
            } finally {
                holder.shutdown();
            }
        };
        try {
            assertThat(acquired.get(10, TimeUnit.SECONDS)).as("test giữ được khóa").isTrue();
        } catch (Throwable e) {
            // Không giữ transaction 30 giây hay để lại luồng khi chính test hỏng.
            close.close();
            throw e;
        }
        return close;
    }

    private long workspaceCount(String subject) {
        return outside(() -> jdbc.sql("""
                select count(*) from account a, lookup_workspace_ids(a.id) as found (workspace_id)
                where a.subject = ?""").param(subject).query(Long.class).single());
    }

    private <T> T outside(java.util.function.Supplier<T> work) {
        return CurrentWorkspace.callOutside(() -> transaction.execute(status -> work.get()));
    }

    private static String body(MvcTestResult result) throws Exception {
        return result.getResponse().getContentAsString();
    }

    private static UUID idOf(MvcTestResult result) throws Exception {
        return UUID.fromString(JsonPath.read(body(result), "$.id"));
    }

    record Stored(int status, UUID id, String name, int hashBytes) {
    }
}
