package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import java.util.function.Supplier;

import io.github.hoangduoc0603.commercehub.workspace.application.CurrentWorkspace;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

// G1-04 bước 2: bảng idempotency_key (F1.1c, rest-api.md mục Idempotency-Key). Ghi bằng workspace_app qua PgBouncer,
// đúng như pod runtime. Bảng toàn cục theo Account nên chạy trong callOutside, không cần Workspace.
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class IdempotencyKeyTableTests {

    private static final byte[] HASH = new byte[32];

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    TransactionTemplate transaction;

    private final UUID lan = UUID.randomUUID();
    private final UUID minh = UUID.randomUUID();

    @BeforeEach
    void createAccounts() {
        transaction = new TransactionTemplate(transactionManager);
        createAccount(lan);
        createAccount(minh);
    }

    @Test
    void F1_1c_idempotencyKeyStoresResponseWithDatabaseTimestamp() {
        insert(lan, "k-1", 201);

        StoredKey stored = outside(() -> jdbc.sql("""
                select status, response ->> 'name' as name, octet_length(request_hash) as hash_bytes,
                       now() - created_at < interval '1 minute' as fresh
                from idempotency_key where account_id = ? and key = ?""")
                .param(lan).param("k-1").query(StoredKey.class).single());

        assertThat(stored).isEqualTo(new StoredKey(201, "Shop Lan", 32, true));
    }

    @Test
    void F1_1c_sameKeyTwiceForOneAccountIsRejectedByPrimaryKey() {
        insert(lan, "k-1", 201);

        // Lưới cuối khi hai request cùng key lọt qua advisory lock (bước 5): transaction sau rollback cả Workspace.
        assertThatThrownBy(() -> insert(lan, "k-1", 201)).isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void F1_1c_sameKeyInTwoAccountsIsIndependent() {
        insert(lan, "k-1", 201);
        insert(minh, "k-1", 201);

        assertThat(count("select count(*) from idempotency_key where key = 'k-1' and account_id in (?, ?)", lan, minh))
                .isEqualTo(2);
    }

    @Test
    void F1_1c_keyMustBelongToExistingAccount() {
        assertThatThrownBy(() -> insert(UUID.randomUUID(), "k-1", 201))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("idempotency_key_account_id_fkey");
    }

    @Test
    void F1_1c_onlySuccessfulResponsesAreStored() {
        // Chỉ lưu 2xx (rest-api.md): lỗi làm transaction rollback, không có gì để lưu.
        assertThatThrownBy(() -> insert(lan, "k-409", 409))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("idempotency_key_status_check");
    }

    @Test
    void F1_1c_requestHashIsSha256() {
        assertThatThrownBy(() -> outside(() -> jdbc.sql("""
                insert into idempotency_key (account_id, key, request_hash, status, response)
                values (?, 'k-short', '\\x00'::bytea, 201, '{}'::jsonb)""").param(lan).update()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("idempotency_key_request_hash_check");
    }

    @Test
    void F1_1c_cleanupCanFindExpiredKeysByIndex() {
        // Job dọn (bước 6) lọc theo created_at: phải có index bắt đầu bằng cột này.
        assertThat(count("""
                select count(*) from pg_index i
                join pg_attribute a on a.attrelid = i.indrelid and a.attnum = i.indkey[0]
                where i.indrelid = 'idempotency_key'::regclass and a.attname = 'created_at'"""))
                .isEqualTo(1);
    }

    @Test
    void F1_1c_deletingAccountDeletesItsKeys() {
        insert(lan, "k-1", 201);
        outside(() -> jdbc.sql("delete from account where id = ?").param(lan).update());

        assertThat(count("select count(*) from idempotency_key where account_id = ?", lan)).isZero();
    }

    private void insert(UUID accountId, String key, int status) {
        outside(() -> jdbc.sql("""
                insert into idempotency_key (account_id, key, request_hash, status, response)
                values (?, ?, ?, ?, '{"name": "Shop Lan"}'::jsonb)""")
                .param(accountId).param(key).param(HASH).param(status).update());
    }

    private void createAccount(UUID accountId) {
        outside(() -> jdbc.sql("insert into account (id, subject, email) values (?, ?, 'g104@shop.vn')")
                .param(accountId).param(accountId.toString()).update());
    }

    private long count(String sql, Object... params) {
        return outside(() -> {
            var statement = jdbc.sql(sql);
            for (Object param : params) {
                statement = statement.param(param);
            }
            return statement.query(Long.class).single();
        });
    }

    private <T> T outside(Supplier<T> work) {
        return CurrentWorkspace.callOutside(() -> transaction.execute(status -> work.get()));
    }

    record StoredKey(int status, String name, int hashBytes, boolean fresh) {
    }
}
