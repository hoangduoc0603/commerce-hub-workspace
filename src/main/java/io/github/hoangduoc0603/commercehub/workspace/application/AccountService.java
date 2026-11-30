package io.github.hoangduoc0603.commercehub.workspace.application;

import io.github.hoangduoc0603.commercehub.workspace.application.port.out.AccountRepository;
import io.github.hoangduoc0603.commercehub.workspace.application.port.out.IdGenerator;
import io.github.hoangduoc0603.commercehub.workspace.domain.Account;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * @author duochv on 11/29/26 23:50
 */
// Use case của Account (F1.1a). Chỉ phụ thuộc port, không import adapter (arc42 5.2).
@Service
public class AccountService {
    private static final Logger log = LoggerFactory.getLogger(AccountService.class);

    private final AccountRepository accounts;
    private final IdGenerator ids;

    public AccountService(AccountRepository accounts, IdGenerator ids) {
        this.accounts = accounts;
        this.ids = ids;
    }

    // JIT provisioning (F1.1a): Account của sub này có rồi thì trả, chưa có thì tạo.
    // Đường thường gặp (đã có Account) chỉ một SELECT. Đường lần đầu: chèn có điều kiện rồi đọc lại.
    // An toàn khi đồng thời (MeConcurrencyTests): request thua cuộc chờ ở INSERT ... ON CONFLICT tới khi request thắng
    // commit, rồi SELECT lần hai thấy dòng đó (READ COMMITTED: mỗi câu lệnh một snapshot mới), nên mọi request trả cùng
    // Account. DỰA VÀO READ COMMITTED (mặc định của PostgreSQL): ở REPEATABLE READ, SELECT lần hai dùng snapshot đầu
    // transaction, không thấy dòng của request khác.
    // @Transactional của Spring (không phải jakarta.transaction): chỉ bản Spring có readOnly, isolation, timeout,
    // propagation đặt tên; ticket 03 (hook RLS) dựa trên transaction của Spring. @Modifying cần transaction.
    @Transactional
    public Account me(String subject, String email) {
        return accounts.findBySubject(subject).orElseGet(() -> {
            Account candidate = new Account(ids.next(), subject, email);
            // 1 = chính request này đã chèn. Thua cuộc (0) thì không log: request đồng thời chỉ ghi một dòng.
            // Chỉ ghi id, KHÔNG ghi email hay subject: PII không vào log (N11, TracingExportTests quét toàn bộ log).
            // Ghi trước khi commit: commit lỗi thì log sai. Chấp nhận cho log vận hành; event (ticket 07) phát ở
            // AFTER_COMMIT.
            if (accounts.insertIfAbsent(candidate) == 1) {
                log.info("Account created id={}", candidate.getId());
            }
            // orElseThrow: sau khi chèn có điều kiện, dòng chắc chắn tồn tại (của mình hoặc của request thắng cuộc).
            // Không có nghĩa là bug, nên để ném và thành 500 có traceId.
            return accounts.findBySubject(subject).orElseThrow();
        });
    }
}
