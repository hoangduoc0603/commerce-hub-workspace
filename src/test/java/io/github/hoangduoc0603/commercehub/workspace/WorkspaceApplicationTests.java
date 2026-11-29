package io.github.hoangduoc0603.commercehub.workspace;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class WorkspaceApplicationTests {

    @Test
    void contextLoads() {
    }

}
