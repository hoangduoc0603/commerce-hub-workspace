package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.orm.jpa.support.OpenEntityManagerInViewInterceptor;

// Ba điều bắt buộc với service JPA (ADR-0012). Kiểm thứ cấu hình TẠO RA (bean, thuộc tính của EntityManagerFactory),
// không kiểm chuỗi trong application.yaml: đổi tên property hay đặt sai chỗ thì test vẫn bắt được.
// Cùng cấu hình context với WorkspaceApplicationTests (MOCK + cùng @Import) nên dùng chung context và container.
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class JpaSettingsTests {

    @Autowired
    ApplicationContext context;

    @Autowired
    EntityManagerFactory emf;

    @Test
    void openInViewIsDisabled() {
        // Boot chỉ đăng ký interceptor này khi spring.jpa.open-in-view là true (mặc định). Có nó thì EntityManager và
        // connection sống tới hết request, và truy vấn lazy chạy ngoài transaction, tức ngoài set_config của RLS
        // (ticket 03).
        assertThat(context.getBeanNamesForType(OpenEntityManagerInViewInterceptor.class)).isEmpty();
    }

    @Test
    void schemaIsValidatedNotGenerated() {
        // Flyway sở hữu schema (ADR-0020): Hibernate chỉ đối chiếu, lệch thì context không khởi động.
        // Mặc định của Boot với DB không nhúng là none (khóa vắng mặt, ra null).
        assertThat(emf.getProperties().get("hibernate.hbm2ddl.auto")).isEqualTo("validate");
    }

    @Test
    void N11_secondLevelCacheIsDisabled() {
        // Cache cấp SessionFactory dùng chung mọi Workspace: cache hit không chạy SQL nên RLS không chạy.
        // unwrap: SessionFactoryOptions là API của Hibernate, JPA không có.
        var options = emf.unwrap(SessionFactory.class).getSessionFactoryOptions();
        assertThat(options.isSecondLevelCacheEnabled()).isFalse();
        assertThat(options.isQueryCacheEnabled()).isFalse();
    }
}
