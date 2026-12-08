package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import com.jayway.jsonpath.JsonPath;

import io.github.hoangduoc0603.commercehub.workspace.application.AccountService;
import io.github.hoangduoc0603.commercehub.workspace.application.CurrentWorkspace;
import io.github.hoangduoc0603.commercehub.workspace.application.MemberService;
import io.github.hoangduoc0603.commercehub.workspace.application.port.out.IdGenerator;
import io.github.hoangduoc0603.commercehub.workspace.application.port.out.MemberChanged;
import io.github.hoangduoc0603.commercehub.workspace.application.port.out.MemberEventPublisher;
import io.github.hoangduoc0603.commercehub.workspace.domain.Role;
import io.github.hoangduoc0603.commercehub.workspace.domain.Scope;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

// MemberChanged trên workspace.members (G1-07, F1.2a, N12; spec G1 mục "Event JSON" và "Danh mục event G1").
// Kafka thật trong Testcontainers, đọc lại bằng consumer như service khác sẽ đọc (MemberEvents).
// Cùng annotation và cùng spy IdGenerator với WorkspaceApiTests: dùng chung context và container.
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class MemberChangedEventTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    AccountService accounts;

    @Autowired
    ConsumerFactory<?, ?> consumerFactory;

    @Autowired
    MemberEventPublisher publisher;

    // Đường duy nhất thêm Member ở G1 (fixture của test, cùng đường ghi với lời mời ở G2).
    @Autowired
    MemberService members;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate transaction;

    // Spy: mặc định sinh UUIDv7 thật. Chỉ test commit lỗi thay giá trị trả về.
    @MockitoSpyBean
    IdGenerator ids;

    private MemberEvents events;

    // Mỗi test một sub, một trace: các test dùng chung DB và topic.
    private final String owner = UUID.randomUUID().toString();
    private final String traceId = HexFormat.of().formatHex(randomBytes(16));

    @BeforeEach
    void setUp() {
        events = new MemberEvents(consumerFactory);
    }

    @Test
    void F1_2a_createWorkspacePublishesOwnerState() throws Exception {
        UUID workspaceId = createWorkspace(owner);
        UUID accountId = accountOf(owner);

        ConsumerRecord<String, String> record = events.awaitSingle(MemberEvents.key(workspaceId, accountId));

        String json = record.value();
        // Object JSON phẳng: envelope (eventId, occurredAt, workspaceId) cùng cấp với dữ liệu, đúng và đủ các trường.
        // Không eventType, không schemaVersion, không email, không tên.
        Map<String, Object> fields = JsonPath.read(json, "$");
        assertThat(fields.keySet()).containsExactlyInAnyOrder(
                "eventId", "occurredAt", "workspaceId", "accountId", "subject",
                "roles", "shopScope", "warehouseScope", "memberVersion");

        assertThat(UUID.fromString(JsonPath.read(json, "$.eventId")).version()).as("eventId là UUIDv7").isEqualTo(7);
        // RFC 3339 UTC: chuỗi, đuôi Z. Không phải số epoch.
        String occurredAt = JsonPath.read(json, "$.occurredAt");
        assertThat(occurredAt).endsWith("Z");
        assertThat(Duration.between(Instant.parse(occurredAt), Instant.now()).abs()).isLessThan(Duration.ofMinutes(1));
        assertThat((String) JsonPath.read(json, "$.workspaceId")).isEqualTo(workspaceId.toString());
        assertThat((String) JsonPath.read(json, "$.accountId")).isEqualTo(accountId.toString());
        // sub của JWT: service khác so với token để biết người gọi là Account nào.
        assertThat((String) JsonPath.read(json, "$.subject")).isEqualTo(owner);
        // Người tạo Workspace thành Owner, Scope là tất cả (F1.1c).
        assertThat((List<String>) JsonPath.read(json, "$.roles")).containsExactly("OWNER");
        assertThat((Boolean) JsonPath.read(json, "$.shopScope.all")).isTrue();
        assertThat((List<String>) JsonPath.read(json, "$.shopScope.ids")).isEmpty();
        assertThat((Boolean) JsonPath.read(json, "$.warehouseScope.all")).isTrue();
        assertThat((List<String>) JsonPath.read(json, "$.warehouseScope.ids")).isEmpty();
        // version của dòng member vừa tạo; service khác chỉ áp bản có version lớn hơn bản đang giữ.
        assertThat(((Number) JsonPath.read(json, "$.memberVersion")).longValue()).isZero();
    }

    // Story 112: traceparent đi trong header Kafka, nối tiếp trace của request đã gây ra event, để G2 chứng minh được
    // trace xuyên Kafka. Không có header __TypeId__ (tên class Java của producer).
    @Test
    void N12_eventCarriesTraceOfRequestAndNoTypeHeader() throws Exception {
        UUID workspaceId = createWorkspace(owner);

        ConsumerRecord<String, String> record = events.awaitSingle(MemberEvents.key(workspaceId, accountOf(owner)));

        Header traceparent = record.headers().lastHeader("traceparent");
        assertThat(traceparent).as("header traceparent").isNotNull();
        // Cùng trace ID với request, span ID mới (span của producer), cờ sampled.
        assertThat(new String(traceparent.value(), StandardCharsets.UTF_8))
                .matches("00-" + traceId + "-[0-9a-f]{16}-01");
        assertThat(record.headers().lastHeader("__TypeId__")).as("header __TypeId__").isNull();
    }

    // Member mới được thêm (G1: fixture; G2: lời mời) cũng phát, với subject của chính Account được thêm.
    @Test
    void F1_2a_addedMemberIsPublished() throws Exception {
        UUID workspaceId = createWorkspace(owner);
        String operator = UUID.randomUUID().toString();
        UUID operatorAccount = accountOf(operator);
        UUID shop = UUID.randomUUID();

        members.add(workspaceId, operatorAccount, Set.of(Role.OPERATOR), new Scope(false, List.of(shop)), Scope.ALL);

        String json = events.awaitSingle(MemberEvents.key(workspaceId, operatorAccount)).value();
        assertThat((String) JsonPath.read(json, "$.subject")).isEqualTo(operator);
        assertThat((List<String>) JsonPath.read(json, "$.roles")).containsExactly("OPERATOR");
        assertThat((Boolean) JsonPath.read(json, "$.shopScope.all")).isFalse();
        assertThat((List<String>) JsonPath.read(json, "$.shopScope.ids")).containsExactly(shop.toString());
        assertThat((Boolean) JsonPath.read(json, "$.warehouseScope.all")).isTrue();
        assertThat(((Number) JsonPath.read(json, "$.memberVersion")).longValue()).isZero();
    }

    // PUT đổi Role, Scope phát trạng thái mới với version mới. Body trùng trạng thái hiện tại thì version giữ nguyên
    // (G1-05), không có gì đổi nên không phát: service khác đã có đúng bản đó.
    // Không cần barrier: cả ba event cùng key nên cùng partition, đọc ra đúng thứ tự gửi. Nếu PUT trùng có phát thì
    // danh sách là [0, 0, 1].
    @Test
    void F1_2a_changePublishesOnlyWhenSomethingChanged() throws Exception {
        UUID workspaceId = createWorkspace(owner);
        UUID operatorAccount = accountOf(UUID.randomUUID().toString());
        members.add(workspaceId, operatorAccount, Set.of(Role.OPERATOR), Scope.ALL, Scope.ALL);

        assertThat(change(workspaceId, operatorAccount, "\"0\"", """
                {"roles": ["OPERATOR"],
                 "shopScope": {"all": true, "ids": []},
                 "warehouseScope": {"all": true, "ids": []}}""")).hasStatus(HttpStatus.OK).hasHeader(HttpHeaders.ETAG, "\"0\"");
        assertThat(change(workspaceId, operatorAccount, "\"0\"", """
                {"roles": ["MANAGER", "ACCOUNTANT"],
                 "shopScope": {"all": true, "ids": []},
                 "warehouseScope": {"all": false, "ids": []}}""")).hasStatus(HttpStatus.OK).hasHeader(HttpHeaders.ETAG, "\"1\"");

        List<ConsumerRecord<String, String>> records = events.await(MemberEvents.key(workspaceId, operatorAccount), 2);
        assertThat(records).extracting(record -> ((Number) JsonPath.read(record.value(), "$.memberVersion")).longValue())
                .containsExactly(0L, 1L);
        String changed = records.getLast().value();
        // Trạng thái đầy đủ sau PUT, không phải phần vừa đổi.
        assertThat((List<String>) JsonPath.read(changed, "$.roles")).containsExactly("MANAGER", "ACCOUNTANT");
        assertThat((Boolean) JsonPath.read(changed, "$.shopScope.all")).isTrue();
        assertThat((Boolean) JsonPath.read(changed, "$.warehouseScope.all")).isFalse();
        assertThat((List<String>) JsonPath.read(changed, "$.warehouseScope.ids")).isEmpty();
    }

    // Story 28: Owner phát lại trạng thái HIỆN TẠI của mọi Member, để vá event mất do dual-write (ADR-0005, ADR-0008).
    // Mỗi Member một event mới (eventId mới), cùng version đang có: consumer đã có bản đó thì bỏ qua, thiếu thì áp.
    @Test
    void F1_2a_ownerReplaysEveryMemberAtCurrentVersion() throws Exception {
        UUID workspaceId = createWorkspace(owner);
        UUID ownerAccount = accountOf(owner);
        UUID operatorAccount = accountOf(UUID.randomUUID().toString());
        members.add(workspaceId, operatorAccount, Set.of(Role.OPERATOR), Scope.ALL, Scope.ALL);
        assertThat(change(workspaceId, operatorAccount, "\"0\"", """
                {"roles": ["MANAGER"],
                 "shopScope": {"all": true, "ids": []},
                 "warehouseScope": {"all": true, "ids": []}}""")).hasStatus(HttpStatus.OK);

        MvcTestResult replayed = replay(workspaceId, owner);

        // 202: đã đọc và xếp gửi sau commit, chưa chờ broker ack (lỗi gửi chỉ có trong log).
        assertThat(replayed).hasStatus(HttpStatus.ACCEPTED);
        assertThat(replayed).bodyJson().extractingPath("$.replayed").isEqualTo(2);
        List<ConsumerRecord<String, String>> ofOwner = events.await(MemberEvents.key(workspaceId, ownerAccount), 2);
        assertThat(ofOwner).extracting(MemberChangedEventTests::memberVersion).containsExactly(0L, 0L);
        List<ConsumerRecord<String, String>> ofOperator =
                events.await(MemberEvents.key(workspaceId, operatorAccount), 3);
        assertThat(ofOperator).extracting(MemberChangedEventTests::memberVersion).containsExactly(0L, 1L, 1L);
        // Bản phát lại mang trạng thái đầy đủ hiện tại, không phải bản đầu tiên.
        assertThat((List<String>) JsonPath.read(ofOperator.getLast().value(), "$.roles")).containsExactly("MANAGER");
        // Event mới, không phải gửi lại nguyên byte của event cũ.
        assertThat(ofOperator).extracting(record -> (String) JsonPath.read(record.value(), "$.eventId"))
                .doesNotHaveDuplicates();
    }

    // Chỉ Owner (G1-07, phương án B). Member khác nhận cùng 404 như PUT: không biết được Workspace có gì.
    // Barrier là lần phát lại của Owner trên cùng key: nếu lần của Quản lý có phát thì danh sách là [0, 0, 0].
    @Test
    void F1_2a_replayByNonOwnerIsNotFoundAndPublishesNothing() throws Exception {
        UUID workspaceId = createWorkspace(owner);
        UUID ownerAccount = accountOf(owner);
        String manager = UUID.randomUUID().toString();
        members.add(workspaceId, accountOf(manager), Set.of(Role.MANAGER), Scope.ALL, Scope.ALL);

        ProblemDetailsTests.assertGenericProblem(replay(workspaceId, manager), HttpStatus.NOT_FOUND);

        assertThat(replay(workspaceId, owner)).hasStatus(HttpStatus.ACCEPTED);
        assertThat(events.await(MemberEvents.key(workspaceId, ownerAccount), 2))
                .extracting(MemberChangedEventTests::memberVersion).containsExactly(0L, 0L);
    }

    // ADR-0005: dual-write SAU commit. Commit lỗi thì không có event ma: Member không tồn tại không được xuất hiện ở
    // service khác. Ép lỗi ở đúng lúc commit, sau khi create() đã gọi publish(): INSERT member cuối cùng trùng khóa
    // chính (JPA chỉ INSERT lúc flush khi commit), cùng cách với WorkspaceApiTests.F1_1c_failedCreationLeavesNothingBehind.
    @Test
    void ADR0005_failedCommitPublishesNothing() throws Exception {
        UUID existing = createWorkspace(UUID.randomUUID().toString());
        UUID existingMember = CurrentWorkspace.callIn(existing, () -> transaction.execute(status ->
                jdbc.sql("select id from member").query(UUID.class).single()));
        UUID workspaceId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        // Thứ tự gọi next(): Workspace, Account, Member (trùng khóa), eventId (Mockito lặp giá trị cuối).
        doReturn(workspaceId, accountId, existingMember).when(ids).next();

        assertThat(mvc.post().uri("/v1/workspaces")
                .with(jwt().jwt(token -> token.subject(owner).claim("email", "event-owner@shop.vn")))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Dở dang\"}")
                .exchange()).hasStatus(HttpStatus.INTERNAL_SERVER_ERROR);

        // Barrier: một thay đổi thành công xảy ra sau, của người khác.
        doCallRealMethod().when(ids).next();
        String later = UUID.randomUUID().toString();
        UUID laterWorkspace = createWorkspace(later);
        events.assertNotPublished(MemberEvents.key(workspaceId, accountId),
                MemberEvents.key(laterWorkspace, accountOf(later)));
    }

    // Port chỉ dùng trong transaction (ADR-0005). @TransactionalEventListener mặc định BỎ event không báo khi không có
    // transaction (fallbackExecution = false): gọi nhầm chỗ thì phải lỗi ngay, không phải mất event âm thầm.
    @Test
    void ADR0005_publishOutsideTransactionFails() {
        MemberChanged event = new MemberChanged(UUID.randomUUID(), Instant.now(), UUID.randomUUID(), UUID.randomUUID(),
                owner, Set.of(Role.MANAGER), Scope.ALL, Scope.ALL, 0);

        assertThatThrownBy(() -> publisher.publish(event)).isInstanceOf(IllegalStateException.class);
    }

    private UUID createWorkspace(String subject) throws Exception {
        MvcTestResult created = mvc.post().uri("/v1/workspaces")
                .with(jwt().jwt(token -> token.subject(subject).claim("email", "event-owner@shop.vn")))
                // Request đến từ BFF đã có trace: event phải thuộc đúng trace này.
                .header("traceparent", "00-" + traceId + "-00f067aa0ba902b7-01")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Cửa hàng của sự kiện\"}")
                .exchange();
        assertThat(created).hasStatus(HttpStatus.CREATED);
        return UUID.fromString(JsonPath.read(created.getResponse().getContentAsString(), "$.id"));
    }

    private MvcTestResult replay(UUID workspaceId, String subject) {
        return mvc.post().uri("/v1/workspaces/{id}/members/replay", workspaceId)
                .header("X-Workspace-Id", workspaceId.toString())
                .with(jwt().jwt(token -> token.subject(subject).claim("email", "event-owner@shop.vn")))
                .exchange();
    }

    private static long memberVersion(ConsumerRecord<String, String> record) {
        return ((Number) JsonPath.read(record.value(), "$.memberVersion")).longValue();
    }

    // Owner (this.owner) đổi Role, Scope của một Member qua API, như MemberChangeApiTests.
    private MvcTestResult change(UUID workspaceId, UUID accountId, String ifMatch, String body) {
        return mvc.put().uri("/v1/workspaces/{id}/members/{accountId}", workspaceId, accountId)
                .header("X-Workspace-Id", workspaceId.toString())
                .header(HttpHeaders.IF_MATCH, ifMatch)
                .with(jwt().jwt(token -> token.subject(owner).claim("email", "event-owner@shop.vn")))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    // Account đã có (POST /v1/workspaces tạo JIT): me() chỉ đọc lại. Chưa có thì me() tạo, như GET /v1/me.
    private UUID accountOf(String subject) {
        return CurrentWorkspace.callOutside(() -> accounts.me(subject, "event-owner@shop.vn").getId());
    }

    private static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        ThreadLocalRandom.current().nextBytes(bytes);
        return bytes;
    }
}
