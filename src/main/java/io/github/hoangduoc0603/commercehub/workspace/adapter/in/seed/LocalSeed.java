package io.github.hoangduoc0603.commercehub.workspace.adapter.in.seed;

import io.github.hoangduoc0603.commercehub.workspace.application.WorkspaceService;
import io.github.hoangduoc0603.commercehub.workspace.application.WorkspaceService.MyWorkspace;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

// Dữ liệu khởi đầu cho dev trên Mac (spec G1 story 118): một Account, một Workspace, Account đó là Owner.
// Không chạy ở "local,migrate": profile migrate dùng role workspace_migrator, chỉ được đổi schema.
@Component
@Profile("local & !migrate")
class LocalSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(LocalSeed.class);

    private final WorkspaceService workspaces;
    private final String subject;
    private final String email;
    private final String workspaceName;

    LocalSeed(WorkspaceService workspaces,
              @Value("${commerce-hub.local-seed.subject}") String subject,
              @Value("${commerce-hub.local-seed.email}") String email,
              @Value("${commerce-hub.local-seed.workspace-name}") String workspaceName) {
        this.workspaces = workspaces;
        this.subject = subject;
        this.email = email;
        this.workspaceName = workspaceName;
    }

    // Đi qua đúng đường của API (tạo Account nếu chưa có, RLS, khóa BR-03), không INSERT tay.
    @Override
    public void run(ApplicationArguments args) {
        // Idempotent: Account dev đã là Member của Workspace nào thì thôi. Mỗi lần bootRun đều gọi lại.
        if (!workspaces.findMine(subject).isEmpty()) {
            log.info("Local seed skipped: dev Account already has a Workspace");
            return;
        }
        // Không cần Idempotency-Key: seed đã tự kiểm "có Workspace chưa" ở trên.
        MyWorkspace created = workspaces.create(subject, email, workspaceName, null);
        log.info("Local seed created Workspace id={}", created.id());
    }
}
