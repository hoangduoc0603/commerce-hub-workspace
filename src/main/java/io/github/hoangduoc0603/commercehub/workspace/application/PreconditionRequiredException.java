package io.github.hoangduoc0603.commercehub.workspace.application;

// Thao tác ghi cần If-Match mà client không gửi (hoặc gửi *). API trả 428 (RFC 6585 §3, rest-api.md).
public class PreconditionRequiredException extends RuntimeException {

    public PreconditionRequiredException() {
        super("If-Match is required");
    }
}
