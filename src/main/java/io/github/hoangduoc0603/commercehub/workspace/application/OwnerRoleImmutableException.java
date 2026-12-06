package io.github.hoangduoc0603.commercehub.workspace.application;

// PUT Member muốn gán hoặc gỡ OWNER (quyết định G1-05). API trả 409 owner-role-immutable.
public class OwnerRoleImmutableException extends RuntimeException {

    public OwnerRoleImmutableException() {
        super("OWNER cannot be granted or removed");
    }
}
