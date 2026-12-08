package io.github.hoangduoc0603.commercehub.workspace;

import java.util.List;
import java.util.Map;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

// Hạ tầng cho test và cho bootTestRun (bước 8): PostgreSQL và PgBouncer transaction, giống pg-main trên lab; Kafka (G1-07).
@TestConfiguration(proxyBeanMethods = false)
class TestcontainersConfiguration {

    // Mật khẩu test, khớp workspace-roles.sql và userlist.txt.
    static final String APP_PASSWORD = "workspace_app_test";
    // Khớp workspace-roles.sql. Chỉ Flyway dùng, nối thẳng postgres, không đi qua PgBouncer.
    static final String MIGRATOR_PASSWORD = "workspace_migrator_test";

    // Cùng major.minor với lab: gitops/infra/pg-main/cluster.yaml (imageName postgresql:18.7-...).
    // Nâng PostgreSQL trên lab thì đổi tag này cùng lúc. Image chính thức "postgres", không phải image CNPG:
    // PostgreSQLContainer chỉ nhận image tương thích với "postgres" và dựa vào entrypoint của image chính thức
    // (biến POSTGRES_USER, POSTGRES_PASSWORD, POSTGRES_DB).
    // Chỉ ghim tag, không ghim digest: DockerImageName của Testcontainers 2.0.5 với "tag@sha256:..." đưa ":tag"
    // vào tên repository, nên PostgreSQLContainer coi image là không tương thích với "postgres" (đọc mã nguồn).
    static final String POSTGRES_IMAGE = "postgres:18.7";

    // Đúng image của Pooler lab: gitops/infra/pg-main/pooler.yaml (spec.pgbouncer.image), cả tag lẫn digest.
    // GenericContainer không kiểm tương thích, nên tag@digest chạy được (đã thử 2026-11-25).
    static final String PGBOUNCER_IMAGE =
            "ghcr.io/cloudnative-pg/pgbouncer:1.25.2-202609221033-trixie@sha256:b15c428057d1ffbc19fb70496911a5f1a47066dcc1315bf794f4e85ade29e2e5";
    // Khớp listen_port trong pgbouncer.ini.
    static final int PGBOUNCER_PORT = 6432;

    // Network riêng để PgBouncer gọi PostgreSQL bằng tên "postgres", không qua cổng của máy.
    // Network là AutoCloseable: Spring gọi close() khi context đóng, sau khi đã dừng các container dùng nó.
    @Bean
    Network network() {
        return Network.newNetwork();
    }

    // Spring khởi động container khi bean được tạo và dừng nó khi context đóng.
    @Bean
    PostgreSQLContainer postgres(Network network) {
        return new PostgreSQLContainer(POSTGRES_IMAGE)
                .withNetwork(network)
                // Tên mà pgbouncer.ini dùng ở [databases] host=postgres.
                .withNetworkAliases("postgres")
                // Tên database giống lab (CR Database "workspace", ticket 06), để script ALTER DATABASE workspace chạy được.
                .withDatabaseName("workspace")
                // Chạy sau khi DB sẵn sàng, bằng superuser "test". Đường dẫn tính từ classpath.
                .withInitScript("testcontainers/workspace-roles.sql");
    }

    @Bean
    GenericContainer<?> pgbouncer(Network network, PostgreSQLContainer postgres) {
        return new GenericContainer<>(PGBOUNCER_IMAGE)
                .withNetwork(network)
                // Testcontainers khởi động postgres trước PgBouncer, để kết nối đầu tiên không gặp lúc DB chưa sẵn sàng.
                .dependsOn(postgres)
                // Image chạy "pgbouncer /etc/pgbouncer/pgbouncer.ini" bằng user pgbouncer (uid 998), không phải root:
                // file phải đọc được bởi người khác chủ (0644).
                .withCopyFileToContainer(
                        MountableFile.forClasspathResource("testcontainers/pgbouncer.ini", 0644),
                        "/etc/pgbouncer/pgbouncer.ini")
                .withCopyFileToContainer(
                        MountableFile.forClasspathResource("testcontainers/userlist.txt", 0644),
                        "/etc/pgbouncer/userlist.txt")
                // Mở cổng ra máy. Khi có cổng mở, Testcontainers mặc định chờ cổng đó nhận kết nối rồi mới coi là đã chạy.
                .withExposedPorts(PGBOUNCER_PORT);
    }

    // Cùng bản broker với cụm main trên lab và compose (gitops/infra/kafka/kafka.yaml, platform/compose). Chỉ ghim tag,
    // cùng lý do với POSTGRES_IMAGE: KafkaContainer kiểm image tương thích với "apache/kafka".
    static final String KAFKA_IMAGE = "apache/kafka:4.3.2";
    static final String MEMBERS_TOPIC = "workspace.members";

    // @ServiceConnection: Boot dựng KafkaConnectionDetails từ container, producer và consumer nối vào đây thay cho
    // spring.kafka.bootstrap-servers. Không có vấn đề superuser như PostgreSQL: listener không xác thực, giống lab G1.
    @Bean
    @ServiceConnection
    KafkaContainer kafka() {
        // Giống broker lab (auto.create.topics.enable: false): gửi nhầm tên topic thì lỗi, không âm thầm tạo topic mới.
        // Image apache/kafka đổi biến KAFKA_* thành cấu hình broker.
        KafkaContainer kafka = new KafkaContainer(KAFKA_IMAGE).withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false");
        // Tự start (idempotent: Spring gọi start() lần nữa cũng không sao) để tạo topic trước khi app gửi gì.
        kafka.start();
        createMembersTopic(kafka.getBootstrapServers());
        return kafka;
    }

    // Cấu hình như KafkaTopic workspace.members trên lab (ticket 06): compact, 6 partition. RF 1 vì chỉ có một broker.
    private static void createMembersTopic(String bootstrapServers) {
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers))) {
            admin.createTopics(List.of(new NewTopic(MEMBERS_TOPIC, 6, (short) 1)
                    .configs(Map.of(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_COMPACT))))
                    .all().get();
        } catch (Exception e) {
            throw new IllegalStateException("Could not create topic " + MEMBERS_TOPIC, e);
        }
    }

    // Không dùng @ServiceConnection: nó sẽ cho DataSource đăng nhập bằng user "test", là superuser, nên
    // bỏ qua mọi kiểm quyền. Test sẽ xanh cả ở những chỗ mà lab báo "permission denied".
    // DataSource (runtime) đi qua PgBouncer bằng workspace_app, giống pod trên lab.
    // Flyway nối thẳng postgres bằng workspace_migrator, giống Job PreSync trên lab (ticket 27).
    // spring.flyway.enabled=true nằm ở src/test/resources/config/application.yaml, không ở đây (lý do ghi ở file đó).
    @Bean
    DynamicPropertyRegistrar databaseProperties(PostgreSQLContainer postgres, GenericContainer<?> pgbouncer) {
        return registry -> {
            // getHost() và getMappedPort() đọc lúc Spring cần giá trị, khi container đã chạy.
            registry.add("spring.datasource.url", () -> "jdbc:postgresql://%s:%d/workspace"
                    .formatted(pgbouncer.getHost(), pgbouncer.getMappedPort(PGBOUNCER_PORT)));
            registry.add("spring.datasource.username", () -> "workspace_app");
            registry.add("spring.datasource.password", () -> APP_PASSWORD);
            // Flyway có kết nối riêng: khi spring.flyway.url có giá trị, Boot tạo DataSource riêng cho Flyway,
            // không dùng DataSource của runtime. Nối thẳng postgres vì advisory lock cấp session và SET ROLE cần một
            // session cố định (PgBouncer transaction không giữ session). Trên lab: pg-main-rw (ticket 27).
            registry.add("spring.flyway.url", postgres::getJdbcUrl);
            registry.add("spring.flyway.user", () -> "workspace_migrator");
            registry.add("spring.flyway.password", () -> MIGRATOR_PASSWORD);
        };
    }
}
