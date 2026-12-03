package io.github.hoangduoc0603.commercehub.workspace.adapter.in.web;

import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Header Idempotency-Key (rest-api.md, draft-ietf-httpapi-idempotency-key-header §2.1): Structured Field String,
// tức chuỗi trong ngoặc kép. Dự án thu hẹp thêm: 1–255 ký tự ASCII nhìn thấy được, trừ " và \, không escape.
final class IdempotencyKeyHeader {

    static final String NAME = "Idempotency-Key";

    // %x21 / %x23-5B / %x5D-7E: ASCII nhìn thấy được trừ " (0x22) và \ (0x5C). Không có khoảng trắng.
    private static final Pattern FORMAT = Pattern.compile("\"([\\x21\\x23-\\x5B\\x5D-\\x7E]{1,255})\"");

    private IdempotencyKeyHeader() {
    }

    // Rỗng khi không có header: endpoint chạy như không có idempotency (header không bắt buộc, G1-04).
    // Nhiều header thì Spring gộp thành "a","b", không khớp mẫu nên cũng là 400.
    static Optional<String> parse(@Nullable String value) {
        if (value == null) {
            return Optional.empty();
        }
        Matcher matcher = FORMAT.matcher(value);
        if (!matcher.matches()) {
            // detail cố định, không lặp lại giá trị đã gửi (rest-api.md).
            throw new ErrorResponseException(HttpStatus.BAD_REQUEST, ProblemDetail.forStatusAndDetail(
                    HttpStatus.BAD_REQUEST,
                    NAME + " must be a quoted string of 1-255 visible ASCII characters without '\"' or '\\'"),
                    null);
        }
        return Optional.of(matcher.group(1));
    }
}
