package io.github.hoangduoc0603.commercehub.workspace.application.port.out;

import io.github.hoangduoc0603.commercehub.workspace.domain.Account;

import java.util.Optional;

/**
 * @author duochv on 11/29/26 23:24
 */
// Cổng ra cho Account: application chỉ biết interface này, không biết JPA (arc42 5.2).
public interface AccountRepository {

    // Spring Data suy câu SQL từ tên: select ... from account where subject = ?
    Optional<Account> findBySubject(String subject);

    // Chèn nếu chưa có Account nào mang subject này; đã có (kể cả đang được transaction khác chèn) thì không làm gì.
    // Trả 1 nếu đã chèn, 0 nếu không. Không ném lỗi trùng subject, kể cả khi đồng thời.
    // Không còn save(): save() với id gán sẵn chạy merge (SELECT rồi INSERT), trùng subject khi đồng thời là exception.
    int insertIfAbsent(Account account);
}
