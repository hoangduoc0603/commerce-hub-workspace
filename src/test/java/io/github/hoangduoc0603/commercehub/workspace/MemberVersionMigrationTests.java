package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

// G1-05 bước 2: test nâng cấp cho cột member.version (F1.2a, db-migration.md mục "Test nâng cấp").
// Migration trên DB trống luôn xanh; lỗi kiểu "column contains null values" chỉ lộ khi bảng đã có dòng (G0-27).
// Nên: migrate tới bản ngay trước migration mới, chèn một Member như dữ liệu đang có trên lab, rồi migrate tiếp.
// Container riêng, không dùng chung context Spring: cần một DB chưa có migration mới.
class MemberVersionMigrationTests {

    // Version của migration cuối cùng TRƯỚC migration thêm cột version (V202612031000__create_idempotency_key.sql).
    private static final String BEFORE_MEMBER_VERSION = "202612031000";

    @Test
    void F1_2a_existingMembersGetVersionZeroAfterUpgrade() {
        try (var postgres = new PostgreSQLContainer(TestcontainersConfiguration.POSTGRES_IMAGE)
                .withDatabaseName("workspace")
                .withInitScript("testcontainers/workspace-roles.sql")) {
            postgres.start();

            migrate(postgres, BEFORE_MEMBER_VERSION);
            // Superuser "test" của container: bỏ qua RLS, chỉ để dựng dữ liệu cũ.
            JdbcClient admin = JdbcClient.create(new DriverManagerDataSource(
                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
            UUID account = UUID.randomUUID();
            UUID workspace = UUID.randomUUID();
            UUID member = UUID.randomUUID();
            admin.sql("insert into account (id, subject, email) values (?, ?, 'lan@example.com')")
                    .param(account).param(account.toString()).update();
            admin.sql("insert into workspace (workspace_id, name) values (?, 'Shop Lan')").param(workspace).update();
            admin.sql("""
                    insert into member (id, workspace_id, account_id, shop_scope_all, warehouse_scope_all)
                    values (?, ?, ?, true, true)""")
                    .param(member).param(workspace).param(account).update();

            migrate(postgres, null);

            assertThat(admin.sql("select version from member where id = ?").param(member).query(Long.class).single())
                    .isZero();
            // NOT NULL thật trong DB: @Version với giá trị NULL làm Hibernate coi entity là chưa lưu.
            assertThat(admin.sql("""
                    select is_nullable from information_schema.columns
                    where table_name = 'member' and column_name = 'version'""")
                    .query(String.class).single())
                    .isEqualTo("NO");
        }
    }

    // Như Job PreSync: workspace_migrator nối thẳng postgres, SET ROLE workspace_owner (application.yaml, init-sqls).
    private static void migrate(PostgreSQLContainer postgres, String target) {
        var config = Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), "workspace_migrator", TestcontainersConfiguration.MIGRATOR_PASSWORD)
                .initSql("SET lock_timeout = '5s'; SET ROLE workspace_owner;")
                .locations("classpath:db/migration")
                .validateMigrationNaming(true);
        if (target != null) {
            config.target(target);
        }
        config.load().migrate();
    }
}
