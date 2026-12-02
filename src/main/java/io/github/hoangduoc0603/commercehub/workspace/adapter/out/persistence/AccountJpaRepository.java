package io.github.hoangduoc0603.commercehub.workspace.adapter.out.persistence;

import io.github.hoangduoc0603.commercehub.workspace.application.port.out.AccountRepository;
import io.github.hoangduoc0603.commercehub.workspace.domain.Account;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

/**
 * @author duochv on 11/29/26 23:25
 */
// Package-private: application chỉ lấy được bean này qua kiểu port AccountRepository, không thấy toàn bộ
// JpaRepository (deleteAll, flush...). Spring Data vẫn sinh proxy cho interface package-private.
interface AccountJpaRepository extends JpaRepository<Account, UUID>, AccountRepository {

    // JPA không có upsert nguyên tử: native query (ADR-0012). ON CONFLICT trên unique constraint account_subject_key:
    // PostgreSQL kiểm trùng và chèn trong một thao tác trên index. Transaction khác đang chèn cùng subject thì câu này
    // CHỜ nó kết thúc (commit: không làm gì; rollback: chèn), không ném duplicate key.
    // created_at không có trong câu: DEFAULT now() của migration lo.
    // Tham số lấy từ Account bằng SpEL: email đi qua constructor nên luôn đã chuẩn hóa (BR-01).
    // Native SQL KHÔNG được kiểm lúc khởi động (khác JPQL và query suy từ tên method): sai cú pháp chỉ lộ ra khi chạy,
    // nên MeApiTests và MeConcurrencyTests là thứ canh câu này.
    // @Modifying: câu ghi, Spring gọi executeUpdate() và trả số dòng bị ảnh hưởng; bắt buộc chạy trong transaction.
    @Override
    @Modifying
    @Query(nativeQuery = true, value = """
            INSERT INTO account (id, subject, email)
            VALUES (:#{#account.id}, :#{#account.subject}, :#{#account.email})
            ON CONFLICT (subject) DO NOTHING
            """)
    int insertIfAbsent(@Param("account") Account account);

    @Override
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Account a where a.id = :id")
    Optional<Account> lockById(@Param("id") UUID id);
}
