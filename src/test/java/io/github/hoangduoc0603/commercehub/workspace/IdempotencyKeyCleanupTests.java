package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import com.jayway.jsonpath.JsonPath;

import io.github.hoangduoc0603.commercehub.workspace.application.CurrentWorkspace;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.IntervalTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

// G1-04 bước 6: job dọn Idempotency-Key quá 24 giờ (F1.1c, rest-api.md mục "Giữ và dọn").
// Tìm job qua ScheduledTaskHolder (nguồn của Actuator /scheduledtasks), không gọi thẳng class của job: test kiểm cả việc
// job đã được lên lịch (@EnableScheduling, @Scheduled), không chỉ câu DELETE. Chạy job bằng getRunnable().run() trên
// luồng test, không chờ tới giờ.
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class IdempotencyKeyCleanupTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate transaction;

    @Autowired
    ApplicationContext context;

    private final String subject = UUID.randomUUID().toString();

    @Test
    void F1_1c_cleanupIsScheduledEveryHour() {
        Duration interval = switch (cleanupTask().getTask()) {
            case IntervalTask fixed -> fixed.getIntervalDuration();
            case CronTask cron -> {
                CronExpression expression = CronExpression.parse(cron.getExpression());
                LocalDateTime first = expression.next(LocalDateTime.of(2026, 12, 3, 10, 30));
                yield Duration.between(first, expression.next(first));
            }
            default -> throw new AssertionError("Kiểu lịch không mong đợi: " + cleanupTask().getTask());
        };
        // Mỗi giờ: key sống 24–25 giờ (rest-api.md).
        assertThat(interval).isEqualTo(Duration.ofHours(1));
    }

    @Test
    void F1_1c_keysOlderThan24HoursAreDeleted() {
        UUID account = accountOf(subject);
        insertKey(account, "k-25h", "25 hours");
        insertKey(account, "k-23h", "23 hours");

        runCleanup();

        assertThat(keysOf(account)).containsExactly("k-23h");
    }

    @Test
    void F1_1c_afterCleanupSameKeyIsANewRequest() throws Exception {
        String key = "\"" + UUID.randomUUID() + "\"";
        UUID first = idOf(create(key));
        // Lùi giờ tạo của dòng key về 25 giờ trước, như thể đã qua một ngày.
        outside(() -> jdbc.sql("""
                update idempotency_key set created_at = now() - interval '25 hours'
                where account_id = (select id from account where subject = ?)""").param(subject).update());

        runCleanup();
        MvcTestResult again = create(key);

        // Key đã hết hạn: gửi lại là request mới, tạo Workspace thứ hai (draft §2.3).
        assertThat(again).hasStatus(HttpStatus.CREATED);
        assertThat(idOf(again)).isNotEqualTo(first);
    }

    // --- Hỗ trợ ---

    private ScheduledTask cleanupTask() {
        List<ScheduledTask> tasks = context.getBeansOfType(ScheduledTaskHolder.class).values().stream()
                .flatMap(holder -> holder.getScheduledTasks().stream())
                // toString của task @Scheduled là tên đầy đủ của method.
                .filter(task -> task.toString().contains("IdempotencyKey"))
                .toList();
        assertThat(tasks).as("đúng một job @Scheduled dọn Idempotency-Key").hasSize(1);
        return tasks.getFirst();
    }

    // Luồng test không khai báo Workspace: job phải tự dùng CurrentWorkspace.callOutside.
    private void runCleanup() {
        cleanupTask().getTask().getRunnable().run();
    }

    private UUID accountOf(String subject) {
        assertThat(mvc.get().uri("/v1/me")
                .with(jwt().jwt(token -> token.subject(subject).claim("email", "g104@shop.vn"))))
                .hasStatus(HttpStatus.OK);
        return outside(() -> jdbc.sql("select id from account where subject = ?")
                .param(subject).query(UUID.class).single());
    }

    private void insertKey(UUID account, String key, String age) {
        outside(() -> jdbc.sql("""
                insert into idempotency_key (account_id, key, request_hash, status, response, created_at)
                values (?, ?, sha256(convert_to(?, 'UTF8')), 201, '{}', now() - ?::interval)""")
                .param(account).param(key).param(key).param(age).update());
    }

    private List<String> keysOf(UUID account) {
        return outside(() -> jdbc.sql("select key from idempotency_key where account_id = ? order by key")
                .param(account).query(String.class).list());
    }

    private MvcTestResult create(String key) {
        return mvc.post().uri("/v1/workspaces")
                .with(jwt().jwt(token -> token.subject(subject).claim("email", "g104@shop.vn")))
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", key)
                .content("{\"name\": \"Shop An\"}")
                .exchange();
    }

    private <T> T outside(java.util.function.Supplier<T> work) {
        return CurrentWorkspace.callOutside(() -> transaction.execute(status -> work.get()));
    }

    private static UUID idOf(MvcTestResult result) throws Exception {
        return UUID.fromString(JsonPath.read(result.getResponse().getContentAsString(), "$.id"));
    }
}
