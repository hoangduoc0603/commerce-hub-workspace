package io.github.hoangduoc0603.commercehub.workspace.adapter.out.persistence;

import io.github.hoangduoc0603.commercehub.workspace.application.CurrentWorkspace;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;

import java.util.UUID;

/**
 * @author duochv on 12/1/26 00:29
 */
// Đưa Workspace của CurrentWorkspace vào PostgreSQL ở đầu mỗi transaction (N11, ADR-0010, ADR-0012).
// Boot tự gắn bean này vào transaction manager nó tạo. Transaction manager tự tạo bằng new thì phải gọi addListener.
// Method @Transactional tham gia transaction có sẵn (REQUIRED) không gọi lại listener; CurrentWorkspace chặn việc đổi
// Workspace giữa transaction.
@Component
class WorkspaceTransactionListener implements TransactionExecutionListener {
    private final JdbcClient jdbc;

    WorkspaceTransactionListener(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // Chạy TRƯỚC khi mượn connection. Chưa khai báo thì ném exception ở đây: chưa có gì phải dọn.
    // Không kiểm ở afterBegin: exception ném ra từ đó làm Spring không trả connection về pool.
    @Override
    public void beforeBegin(TransactionExecution transaction) {
        CurrentWorkspace.declared();
    }

    // Chạy sau khi transaction đã mở và connection đã gắn với luồng.
    // beginFailure khác null: mở transaction thất bại, không có transaction để dùng.
    // callOutside thì không đặt gì: app.workspace_id là NULL hoặc '', bảng có RLS trả 0 dòng.
    @Override
    public void afterBegin(TransactionExecution transaction, @Nullable Throwable beginFailure) {
        if (beginFailure == null) {
            CurrentWorkspace.declared().ifPresent(this::setWorkspace);
        }
    }

    // JdbcClient lấy connection qua DataSourceUtils, nên dùng đúng connection đang gắn với transaction, kể cả khi
    // transaction do JPA mở. Không gọi dataSource.getConnection(): đó là connection khác, đặt giá trị ở đó là vô ích.
    // true: giá trị chỉ sống trong transaction này, an toàn qua PgBouncer transaction.
    private void setWorkspace(UUID workspaceId) {
        jdbc.sql("select set_config('app.workspace_id', ?, true)")
                .param(workspaceId.toString())
                .query(String.class)
                .single();
    }
}
