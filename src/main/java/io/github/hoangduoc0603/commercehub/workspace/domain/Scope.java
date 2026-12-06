package io.github.hoangduoc0603.commercehub.workspace.domain;

import java.util.List;
import java.util.UUID;

// Phạm vi của một Role (F1.2b, GLOSSARY): mọi Shop/Warehouse (all = true), hoặc chỉ các ID trong danh sách.
// Danh sách rỗng với all = false nghĩa là không có gì. Không kiểm ID tồn tại: Shop, Warehouse thuộc service khác.
public record Scope(boolean all, List<UUID> ids) {

    public static final Scope ALL = new Scope(true, List.of());

    // Compact constructor: chạy với MỌI cách tạo Scope, nên không tồn tại Scope sai bất biến.
    public Scope {
        // Bỏ trùng, giữ thứ tự; copy không sửa được, nên danh sách bên ngoài đổi sau đó không ảnh hưởng.
        // ids null thì NullPointerException: lỗi của nơi gọi.
        ids = ids.stream().distinct().toList();
        // Cùng bất biến với CHECK member_shop_scope_check trong DB; báo sớm ở đây thay vì lỗi lúc ghi.
        if (all && !ids.isEmpty()) {
            throw new IllegalArgumentException("Scope with all = true must not list ids");
        }
    }
}
