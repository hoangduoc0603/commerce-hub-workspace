package io.github.hoangduoc0603.commercehub.workspace.adapter.in.web;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.ErrorResponseException;

// Danh tính người dùng từ token đã xác thực. Token không có sub hoặc email (ví dụ của service account) thì trả 403:
// token hợp lệ nên không phải 401, request không sai nên không phải 400.
// Phải tự kiểm sub: các validator của Boot (iss, aud, exp, nbf) không bắt buộc sub, thiếu thì INSERT account thành 500.
record TokenIdentity(String subject, String email) {

    static TokenIdentity from(Jwt jwt) {
        return new TokenIdentity(required(jwt, "sub"), required(jwt, "email"));
    }

    private static String required(Jwt jwt, String claim) {
        String value = jwt.getClaimAsString(claim);
        if (value == null || value.isBlank()) {
            // ErrorResponseException đi qua ApiExceptionHandler nên body có traceId như mọi lỗi khác.
            throw new ErrorResponseException(HttpStatus.FORBIDDEN, ProblemDetail.forStatusAndDetail(
                    HttpStatus.FORBIDDEN, "Token has no " + claim + " claim"), null);
        }
        return value;
    }
}
