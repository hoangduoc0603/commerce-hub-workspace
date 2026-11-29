package io.github.hoangduoc0603.commercehub.workspace.application;

import io.github.hoangduoc0603.commercehub.workspace.application.port.out.AccountRepository;
import io.github.hoangduoc0603.commercehub.workspace.application.port.out.IdGenerator;
import io.github.hoangduoc0603.commercehub.workspace.domain.Account;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * @author duochv on 11/29/26 23:50
 */
// Use case của Account (F1.1a). Chỉ phụ thuộc port, không import adapter (arc42 5.2).
@Service
public class AccountService {
    private final AccountRepository accounts;
    private final IdGenerator ids;

    public AccountService(AccountRepository accounts, IdGenerator ids) {
        this.accounts = accounts;
        this.ids = ids;
    }

    // JIT provisioning: Account của sub này có rồi thì trả, chưa có thì tạo.
    // @Transactional của Spring (không phải jakarta.transaction): Spring cũng nhận bản jakarta, nhưng chỉ bản Spring có
    // readOnly, isolation, timeout, propagation đặt tên; ticket 03 (hook RLS) dựa trên transaction của Spring.
    // Tìm và lưu trên cùng một connection, trong một transaction. KHÔNG chống được hai request đồng thời: cả hai cùng
    // thấy "chưa có" rồi cùng INSERT (READ COMMITTED). Bước 6 đo và sửa.
    @Transactional
    public Account me(String subject, String email) {
        return accounts.findBySubject(subject)
                .orElseGet(() -> accounts.save(
                        new Account(
                                ids.next(),
                                subject,
                                email
                        ))
                );
    }
}
