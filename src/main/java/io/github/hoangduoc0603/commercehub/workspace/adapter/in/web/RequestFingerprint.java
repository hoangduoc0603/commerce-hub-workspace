package io.github.hoangduoc0603.commercehub.workspace.adapter.in.web;

import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

// Fingerprint của request cho Idempotency-Key (rest-api.md, draft §2.4): SHA-256 của "<METHOD> <path>" và JSON của
// request đã validate và chuẩn hóa. Không băm byte thô: hai body chỉ khác khoảng trắng là cùng một request.
@Component
class RequestFingerprint {

    private final JsonMapper json;

    RequestFingerprint(JsonMapper json) {
        this.json = json;
    }

    // Dùng JsonMapper chung của Boot: đổi cấu hình Jackson toàn cục hay thêm field vào request record thì request giống
    // hệt gửi trước lúc deploy ra hash khác, và lần gửi lại trong 25 giờ đó nhận 422. Chấp nhận: client sinh key mới.
    // operation có cả path: dùng lại key ở endpoint khác cũng là "khác request".
    // Jackson ghi field của record theo thứ tự khai báo, nên cùng request luôn ra cùng chuỗi byte.
    byte[] of(String operation, Object request) {
        MessageDigest sha256 = sha256();
        sha256.update(operation.getBytes(StandardCharsets.UTF_8));
        sha256.update((byte) '\n');
        sha256.update(json.writeValueAsBytes(request));
        return sha256.digest();
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            // Mọi JVM bắt buộc có SHA-256 (javadoc của MessageDigest): tới đây là JVM hỏng.
            throw new IllegalStateException(e);
        }
    }
}
