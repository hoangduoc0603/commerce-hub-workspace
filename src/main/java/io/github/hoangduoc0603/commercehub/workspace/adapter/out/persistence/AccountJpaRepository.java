package io.github.hoangduoc0603.commercehub.workspace.adapter.out.persistence;

import io.github.hoangduoc0603.commercehub.workspace.application.port.out.AccountRepository;
import io.github.hoangduoc0603.commercehub.workspace.domain.Account;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

/**
 * @author duochv on 11/29/26 23:25
 */
// Package-private: application chỉ lấy được bean này qua kiểu port AccountRepository, không thấy toàn bộ
// JpaRepository (deleteAll, flush...). Spring Data vẫn sinh proxy cho interface package-private.
interface AccountJpaRepository extends JpaRepository<Account, UUID>, AccountRepository {

}
