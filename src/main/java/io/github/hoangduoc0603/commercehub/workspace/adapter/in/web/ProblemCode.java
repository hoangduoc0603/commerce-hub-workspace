package io.github.hoangduoc0603.commercehub.workspace.adapter.in.web;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

import java.net.URI;

// Danh mục lỗi nghiệp vụ của service (rest-api.md). Client dựa vào code để xử lý, nên đổi code là đổi API.
enum ProblemCode {

    // POST /v1/workspaces khi Account đã sở hữu 5 Workspace (BR-03).
    WORKSPACE_LIMIT_REACHED("workspace-limit-reached", HttpStatus.CONFLICT, "Workspace limit reached"),

    // Cùng Idempotency-Key nhưng request khác lần đầu (rest-api.md, draft §2.7). 422, không phải 409: gửi lại y hệt
    // cũng không bao giờ thành công, client phải sinh key mới.
    IDEMPOTENCY_KEY_REUSED("idempotency-key-reused", HttpStatus.UNPROCESSABLE_CONTENT, "Idempotency-Key reused"),

    // Request đầu cùng Idempotency-Key chưa xong (rest-api.md, draft §2.7). Khác 422: chờ rồi gửi lại y hệt sẽ nhận
    // response lần đầu. Cùng status 409 với WORKSPACE_LIMIT_REACHED, client phân biệt bằng code.
    IDEMPOTENCY_KEY_IN_USE("idempotency-key-in-use", HttpStatus.CONFLICT, "Idempotency-Key in use"),

    // PUT Member làm đổi trạng thái OWNER của Member đích (quyết định G1-05). G2 có luật chuyển và gỡ Owner.
    OWNER_ROLE_IMMUTABLE("owner-role-immutable", HttpStatus.CONFLICT, "Owner role immutable");

    private final String code;
    private final HttpStatus status;
    private final String title;

    ProblemCode(String code, HttpStatus status, String title) {
        this.code = code;
        this.status = status;
        this.title = title;
    }

    // title cố định theo code; detail mô tả lần xảy ra này.
    ProblemDetail toProblemDetail(String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create("urn:commerce-hub:problem:" + code));
        problem.setTitle(title);
        problem.setProperty("code", code);
        return problem;
    }
}
