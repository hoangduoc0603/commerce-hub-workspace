package io.github.hoangduoc0603.commercehub.workspace.adapter.in.web;

import io.github.hoangduoc0603.commercehub.workspace.application.AccountService;
import io.github.hoangduoc0603.commercehub.workspace.application.CurrentWorkspace;
import io.github.hoangduoc0603.commercehub.workspace.domain.Account;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * @author duochv on 11/29/26 23:54
 */
// GET /v1/me (F1.1a): Account của người gọi, tạo ở lần đầu. Không cần X-Workspace-Id: Account không thuộc Workspace
// nào (spec G1).
@RestController
public class MeController {
    private final AccountService accounts;

    public MeController(AccountService accounts) {
        this.accounts = accounts;
    }

    // Đường dẫn có "/" đầu như mọi route khác (rest-api.md). Thiếu "/" Spring MVC vẫn tự thêm, nhưng grep "/v1/me"
    // trong repo sẽ không thấy route này.
    // @AuthenticationPrincipal: principal của JwtAuthenticationToken, tức token đã được BearerTokenAuthenticationFilter
    // kiểm chữ ký, iss, aud, exp. Danh tính chỉ lấy từ đây, không từ header hay body.
    @GetMapping("/v1/me")
    MeResponse me(@AuthenticationPrincipal Jwt jwt) {
        // Các validator của Boot (iss, aud, exp, nbf) không bắt buộc sub. Thiếu sub thì không biết Account của ai; không chặn
        // ở đây thì INSERT chạm NOT NULL của account.subject và thành 500. Token Keycloak có sub (ADR-0008), nên tới đây
        // là client cấu hình sai: 403 cùng lý do với thiếu email bên dưới.
        String subject = jwt.getSubject();
        if (subject == null || subject.isBlank()) {
            throw forbidden("Token has no sub claim");
        }
        String email = jwt.getClaimAsString("email");
        // Token người dùng Keycloak luôn có email (ADR-0008); token service account thì không. 403, không 401: token hợp
        // lệ, gửi token khác cũng vô ích. Không 400: request không sai. Quyết định của kênh HTTP nên ném ở adapter web.
        if (email == null || email.isBlank()) {
            throw forbidden("Token has no email claim");
        }

        // Account là bảng toàn cục: khai báo "không thuộc Workspace", nếu không hook từ chối mở transaction. Phải bọc ở
        // đây, ngoài accounts.me(): method đó là @Transactional nên transaction mở trước khi vào thân method.
        return MeResponse.from(CurrentWorkspace.callOutside(() -> accounts.me(subject, email)));
    }

    // ErrorResponseException đi qua ApiExceptionHandler nên body có traceId như mọi lỗi khác. null: không có exception gốc.
    private static ErrorResponseException forbidden(String detail) {
        return new ErrorResponseException(HttpStatus.FORBIDDEN,
                ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, detail), null);
    }

    // DTO lồng trong controller: chỉ lớp web dùng. Tên field là tên trong JSON, đổi là đổi API.
    // Chỉ id và email (tiêu chí nghiệm thu); thêm field sau là tương thích ngược, bớt field thì không.
    // Không trả subject: sub là định danh của Keycloak, client không cần và không nên dựa vào nó.
    record MeResponse(UUID id, String email) {
        static MeResponse from(Account account) {
            return new MeResponse(account.getId(), account.getEmail());
        }
    }
}
