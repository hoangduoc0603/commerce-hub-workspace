package io.github.hoangduoc0603.commercehub.workspace.application;

// Version client đang giữ không còn là version hiện tại: có người đã ghi trước. API trả 412 (RFC 9110 §15.5.13).
public class PreconditionFailedException extends RuntimeException {

    public PreconditionFailedException() {
        super("If-Match does not match the current version");
    }
}
