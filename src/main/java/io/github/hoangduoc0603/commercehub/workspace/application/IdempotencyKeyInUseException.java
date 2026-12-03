package io.github.hoangduoc0603.commercehub.workspace.application;

// Request khác cùng Idempotency-Key còn đang chạy, chưa commit (rest-api.md, draft §2.6). Adapter web đổi thành 409.
// Không mang key: message có thể bị log.
public class IdempotencyKeyInUseException extends RuntimeException {

    public IdempotencyKeyInUseException() {
        super("Idempotency-Key in use by a request still being processed");
    }
}
