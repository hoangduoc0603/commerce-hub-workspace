package io.github.hoangduoc0603.commercehub.workspace.adapter.in.web;

import org.jspecify.annotations.Nullable;
import org.springframework.http.ETag;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

// Header If-Match (rest-api.md mục ETag, RFC 9110 §13.1.1). Đổi cú pháp HTTP sang tập version cho tầng application.
final class IfMatchHeader {

    // Dạng chuẩn tắc của Long.toString(version) với version >= 0: "0", hoặc chữ số không bắt đầu bằng 0.
    // Tối đa 18 chữ số: luôn vừa long, Long.parseLong không bao giờ ném. Version không bao giờ tới 10^18.
    private static final Pattern CANONICAL_VERSION = Pattern.compile("0|[1-9][0-9]{0,17}");

    private IfMatchHeader() {
    }

    // null: không có header, hoặc có * (quyết định G1-05: * không mang version, xử lý như thiếu header).
    // Tập rỗng: có header nhưng không tag nào có thể khớp (yếu, sai cú pháp, không phải version), sẽ thành 412.
    // lines là từng dòng header thô: không dùng HttpHeaders.getIfMatch(), nó ném IllegalArgumentException (500)
    // khi một dòng không tách được tag nào.
    static @Nullable Set<Long> versions(@Nullable List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            return null;
        }
        Set<Long> versions = new HashSet<>();
        for (String line : lines) {
            // ETag.parse bỏ qua phần sai cú pháp thay vì ném lỗi.
            for (ETag tag : ETag.parse(line)) {
                if (tag.isWildcard()) {
                    return null;
                }
                // So sánh mạnh: tag yếu không bao giờ khớp. So chuỗi: "00" không khớp version 0.
                if (!tag.weak() && CANONICAL_VERSION.matcher(tag.tag()).matches()) {
                    versions.add(Long.parseLong(tag.tag()));
                }
            }
        }
        return versions;
    }
}
