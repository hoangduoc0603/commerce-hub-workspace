package io.github.hoangduoc0603.commercehub.workspace.adapter.out.persistence;

import io.github.hoangduoc0603.commercehub.workspace.application.IdempotentRequest;
import io.github.hoangduoc0603.commercehub.workspace.application.WorkspaceService.MyWorkspace;
import io.github.hoangduoc0603.commercehub.workspace.application.port.out.IdempotencyKeyRepository;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

// JdbcClient thay vì entity JPA: bảng không có hành vi, khóa ghép (account_id, key) và cột jsonb chỉ cần hai câu SQL.
// Cùng transaction với JPA nhờ chung DataSource; hook RLS chạy cho cả hai (ADR-0012).
@Repository
class JdbcIdempotencyKeyRepository implements IdempotencyKeyRepository {

    // Lệnh duy nhất dùng bảng này là tạo Workspace, luôn 201 Created. Cột status để mẫu dùng cho endpoint khác.
    private static final int CREATED = 201;

    private final JdbcClient jdbc;
    private final JsonMapper json;

    JdbcIdempotencyKeyRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public boolean tryLock(UUID accountId, String key) {
        // Bản _xact_: nhả khi commit hoặc rollback. Bản cấp session không dùng được qua PgBouncer transaction.
        return jdbc.sql("select pg_try_advisory_xact_lock(?)")
                .param(lockId(accountId, key))
                .query(Boolean.class)
                .single();
    }

    // 8 byte đầu của SHA-256("<account_id>:<key>"), big-endian (rest-api.md). Trùng số khóa chỉ gây 409 thừa:
    // find() vẫn tra đúng (account_id, key).
    static long lockId(UUID accountId, String key) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest((accountId + ":" + key).getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.wrap(hash).getLong();
        } catch (NoSuchAlgorithmException e) {
            // Mọi JVM bắt buộc có SHA-256 (javadoc của MessageDigest).
            throw new IllegalStateException(e);
        }
    }

    // response là JSON của record MyWorkspace, đọc lại bằng chính record đó. Đổi tên hay bỏ field của MyWorkspace thì
    // key do bản trước ghi (còn tới 25 giờ) trả lại response khác lần đầu: đổi record này phải tính cả dữ liệu cũ.
    @Override
    public Optional<StoredResponse> find(UUID accountId, String key) {
        return jdbc.sql("""
                        select request_hash, response::text
                        from idempotency_key
                        where account_id = ? and key = ?""")
                .param(accountId)
                .param(key)
                .query((row, rowNumber) -> new StoredResponse(
                        row.getBytes("request_hash"), json.readValue(row.getString("response"), MyWorkspace.class)))
                .optional();
    }

    @Override
    public int deleteOlderThan(Duration age) {
        // now() của database, không phải giờ của pod (rest-api.md). Dùng index created_at.
        // Một câu DELETE: 24 giờ key của một service nhỏ. Bảng lớn thì xóa theo lô (LIMIT trong subquery) để transaction
        // ngắn và không giữ khóa lâu.
        return jdbc.sql("delete from idempotency_key where created_at < now() - make_interval(secs => ?)")
                .param(age.toSeconds())
                .update();
    }

    @Override
    public void save(UUID accountId, IdempotentRequest request, MyWorkspace response) {
        // ?::jsonb: driver gửi chuỗi kiểu varchar, PostgreSQL không tự ép sang jsonb.
        jdbc.sql("""
                        insert into idempotency_key (account_id, key, request_hash, status, response)
                        values (?, ?, ?, ?, ?::jsonb)""")
                .param(accountId)
                .param(request.key())
                .param(request.fingerprint())
                .param(CREATED)
                .param(json.writeValueAsString(response))
                .update();
    }
}
