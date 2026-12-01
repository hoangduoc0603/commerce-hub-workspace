package io.github.hoangduoc0603.commercehub.workspace.adapter.in.web;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

import java.net.URI;

// Danh mục lỗi nghiệp vụ của service (rest-api.md). Client dựa vào code để xử lý, nên đổi code là đổi API.
enum ProblemCode {

    // POST /v1/workspaces khi Account đã sở hữu 5 Workspace (BR-03).
    WORKSPACE_LIMIT_REACHED("workspace-limit-reached", HttpStatus.CONFLICT, "Workspace limit reached");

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
