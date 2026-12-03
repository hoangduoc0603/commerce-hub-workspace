package io.github.hoangduoc0603.commercehub.workspace.application;

// Lệnh có header Idempotency-Key (rest-api.md). fingerprint: SHA-256 của request đã chuẩn hóa, do adapter web tính,
// vì chỉ ở đó mới biết method, path và JSON của request.
public record IdempotentRequest(String key, byte[] fingerprint) {
}
