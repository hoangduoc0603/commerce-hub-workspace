package io.github.hoangduoc0603.commercehub.workspace.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.UUID;

// Bảng có RLS: chỉ đọc, ghi được trong transaction của chính Workspace này (BR-04).
@Entity
@Table(name = "workspace")
public class Workspace {

    // Dùng chung với @Size của request.
    public static final int MAX_NAME_LENGTH = 100;

    // UUIDv7 gán trước khi lưu, nên không có @GeneratedValue.
    @Id
    @Column(name = "workspace_id")
    private UUID id;

    @Column(nullable = false)
    private String name;

    // Hibernate cần constructor này để tạo object khi đọc từ DB.
    protected Workspace() {
    }

    public Workspace(UUID id, String name) {
        // API đã kiểm và trả 400. Tới đây mà tên vẫn sai là bug ở nơi gọi.
        // Không in name: dữ liệu người dùng không vào log.
        String stripped = name.strip();
        if (stripped.isEmpty() || stripped.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("Workspace name must have 1 to " + MAX_NAME_LENGTH + " characters");
        }
        this.id = id;
        this.name = stripped;
    }

    public UUID getId() {
        return id;
    }

    public String getName() {
        return name;
    }
}
