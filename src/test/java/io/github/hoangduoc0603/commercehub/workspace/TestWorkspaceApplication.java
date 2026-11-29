package io.github.hoangduoc0603.commercehub.workspace;

import org.springframework.boot.SpringApplication;

public class TestWorkspaceApplication {

    public static void main(String[] args) {
        SpringApplication.from(WorkspaceApplication::main).with(TestcontainersConfiguration.class).run(args);
    }

}
