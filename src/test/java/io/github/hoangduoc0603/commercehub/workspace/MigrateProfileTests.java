package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.ResultSet;

import javax.sql.DataSource;

import com.zaxxer.hikari.HikariDataSource;

import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.testcontainers.postgresql.PostgreSQLContainer;

// Profile migrate (G1-02 bước 7, chép từ hello G0-26): chạy Flyway, không mở cổng HTTP, không mở pool runtime. Đây là
// chế độ của Job PreSync (ticket 06). Mã thoát của process thật đo bằng tay (bước 7.3), vì test chạy trong JVM của Gradle.
class MigrateProfileTests {

    @Test
    void migrateProfileRunsFlywayWithoutWebServer() throws Exception {
        runMigrate("migrate");
    }

    // Trên Mac migrate bằng "local,migrate" (README của compose). Seed của profile local không được chạy ở đây: nó sẽ mở
    // pool bằng workspace_migrator và ghi dữ liệu bằng role migrate, không qua RLS của workspace_app.
    @Test
    void localMigrateProfileDoesNotSeed() throws Exception {
        runMigrate("local", "migrate");
    }

    private void runMigrate(String... profiles) throws Exception {
        // DB riêng, chỉ có PostgreSQL: Job trên lab nối thẳng pg-main-rw, không qua PgBouncer.
        try (var postgres = new PostgreSQLContainer(TestcontainersConfiguration.POSTGRES_IMAGE)
                .withDatabaseName("workspace")
                .withInitScript("testcontainers/workspace-roles.sql")) {
            postgres.start();

            // Khởi động app như Job sẽ làm: profile migrate, chỉ truyền spring.flyway.* (Job ở ticket 06 truyền qua env
            // SPRING_FLYWAY_URL/USER/PASSWORD). Tham số dòng lệnh đè mọi file cấu hình.
            // config.location=classpath:/ bỏ qua src/test/resources/config/application.yaml: file đó đã bật Flyway, nên để
            // lại thì test vẫn xanh khi profile migrate quên enabled: true. Vì vậy phải truyền địa chỉ JWT giả ở đây.
            try (ConfigurableApplicationContext context = new SpringApplicationBuilder(WorkspaceApplication.class)
                    .profiles(profiles)
                    .run("--spring.config.location=classpath:/",
                         "--spring.security.oauth2.resourceserver.jwt.issuer-uri=https://auth.test/realms/commerce-hub",
                         "--spring.security.oauth2.resourceserver.jwt.jwk-set-uri=https://auth.test/realms/commerce-hub/protocol/openid-connect/certs",
                         "--spring.flyway.url=" + postgres.getJdbcUrl(),
                         "--spring.flyway.user=workspace_migrator",
                         "--spring.flyway.password=" + TestcontainersConfiguration.MIGRATOR_PASSWORD)) {
                // Có web server thì context là WebServerApplicationContext. Không phải nghĩa là không mở cổng nào,
                // kể cả cổng Actuator 8081 (management server chỉ chạy khi có web server).
                assertThat(context).isNotInstanceOf(WebServerApplicationContext.class);
                // Pool Hikari của runtime chưa mở kết nối nào (G0-30): role workspace_migrator chỉ có CONNECTION LIMIT 2.
                // Thư viện nào gọi getConnection() lúc khởi động (datasource-micrometer làm vậy khi pool mang tên tự sinh
                // HikariPool-N) thì Hikari lấp tới minimumIdle trong nền, chiếm chỗ của Flyway: Job trên lab lỗi
                // "too many connections for role ..._migrator". Trên Mac Flyway thường thắng cuộc đua, nên kiểm thẳng
                // trạng thái pool thay vì chờ lỗi kết nối.
                // Với JPA: Hibernate mượn connection lúc tạo EntityManagerFactory để đọc metadata, mở pool bằng
                // workspace_migrator (G1-02 bước 7).
                assertThat(context.getBean(DataSource.class).unwrap(HikariDataSource.class).isRunning())
                        .as("pool Hikari đã khởi động trong profile migrate")
                        .isFalse();
                // Không job @Scheduled nào (G1-04 bước 6): scheduler tạo thread non-daemon, JVM không thoát, Job PreSync treo
                // tới activeDeadlineSeconds (application-migrate.yaml). Không đo được mã thoát trong JVM của Gradle, nên
                // kiểm nguyên nhân: không có task nào được lên lịch.
                assertThat(context.getBeansOfType(ScheduledTaskHolder.class).values().stream()
                        .mapToInt(holder -> holder.getScheduledTasks().size()).sum())
                        .as("job @Scheduled trong profile migrate")
                        .isZero();
            }

            // Flyway đã chạy: đọc lịch sử bằng superuser "test" của container.
            try (var conn = postgres.createConnection("");
                 ResultSet rs = conn.createStatement().executeQuery(
                         "select count(*) from flyway_schema_history where success")) {
                rs.next();
                assertThat(rs.getInt(1)).isPositive();
            }
            // Không có dữ liệu nghiệp vụ nào: migrate chỉ đổi schema.
            try (var conn = postgres.createConnection("");
                 ResultSet rs = conn.createStatement().executeQuery("select count(*) from account")) {
                rs.next();
                assertThat(rs.getInt(1)).isZero();
            }
        }
    }
}
