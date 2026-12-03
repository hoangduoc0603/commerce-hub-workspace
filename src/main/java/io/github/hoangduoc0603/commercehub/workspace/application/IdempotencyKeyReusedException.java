package io.github.hoangduoc0603.commercehub.workspace.application;

// Cùng Idempotency-Key nhưng request khác lần đầu (rest-api.md, draft §2.6). Adapter web đổi thành 422.
// Không mang key hay request: message có thể bị log, và client đã biết mình gửi gì.
public class IdempotencyKeyReusedException extends RuntimeException {

    public IdempotencyKeyReusedException() {
        super("Idempotency-Key reused with a different request");
    }
}
