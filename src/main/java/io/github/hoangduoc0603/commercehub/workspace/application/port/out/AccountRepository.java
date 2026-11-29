package io.github.hoangduoc0603.commercehub.workspace.application.port.out;

import io.github.hoangduoc0603.commercehub.workspace.domain.Account;

import java.util.Optional;

/**
 * @author duochv on 11/29/26 23:24
 */
public interface AccountRepository {
    Optional<Account> findBySubject(String subject);

    Account save(Account account);
}
