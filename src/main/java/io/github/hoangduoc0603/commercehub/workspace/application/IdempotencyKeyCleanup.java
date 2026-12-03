package io.github.hoangduoc0603.commercehub.workspace.application;

import io.github.hoangduoc0603.commercehub.workspace.application.port.out.IdempotencyKeyRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;

// Dọn Idempotency-Key quá 24 giờ (G1-04, rest-api.md mục "Giữ và dọn"). Lịch chạy ở adapter (ScheduledJobs).
@Service
public class IdempotencyKeyCleanup {
    private static final Logger log = LoggerFactory.getLogger(IdempotencyKeyCleanup.class);

    // Giữ ít nhất 24 giờ (draft §2.3, Stripe). Job chạy mỗi giờ, nên key sống 24–25 giờ.
    static final Duration RETENTION = Duration.ofHours(24);

    private final IdempotencyKeyRepository idempotencyKeys;
    private final TransactionTemplate transaction;

    public IdempotencyKeyCleanup(IdempotencyKeyRepository idempotencyKeys, TransactionTemplate transaction) {
        this.idempotencyKeys = idempotencyKeys;
        this.transaction = transaction;
    }

    public int deleteExpired() {
        // Bảng toàn cục, không thuộc Workspace nào: khai báo "ngoài Workspace" cho hook RLS (ADR-0010).
        Integer deleted = CurrentWorkspace.callOutside(() -> transaction.execute(status ->
                idempotencyKeys.deleteOlderThan(RETENTION)));
        log.info("Expired Idempotency-Keys deleted count={}", deleted);
        return deleted;
    }
}
