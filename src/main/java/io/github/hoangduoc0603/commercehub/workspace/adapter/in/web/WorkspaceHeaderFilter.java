package io.github.hoangduoc0603.commercehub.workspace.adapter.in.web;

import io.github.hoangduoc0603.commercehub.workspace.application.CurrentWorkspace;
import io.github.hoangduoc0603.commercehub.workspace.application.WorkspaceService;
import io.micrometer.common.KeyValue;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.filter.ServerHttpObservationFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.pathPattern;

/**
 * @author duochv on 12/2/26 23:58
 */
// Đọc X-Workspace-Id, kiểm người gọi là Member, rồi khai báo Workspace cho cả request (ADR-0008, ADR-0010).
// Không phải Member, header thiếu, sai định dạng hay lặp: cùng một 404, để không đoán được Workspace nào tồn tại (BR-04).
// Không là @Component: Boot sẽ đăng ký thêm một lần nữa ngoài chain của Spring Security.
class WorkspaceHeaderFilter extends OncePerRequestFilter {
    static final String HEADER = "X-Workspace-Id";
    // Khóa trong MDC và attribute của span (observability.md).
    static final String WORKSPACE_ID = "workspace_id";

    // Mặc định mọi API /v1 đều cần Workspace: thêm API mới mà quên khai báo thì nhận 404, không lộ dữ liệu.
    private static final RequestMatcher API = pathPattern("/v1/**");
    // Các API không thuộc Workspace nào. Không ghi method: method sai vẫn phải ra 405, không ra 404.
    private static final RequestMatcher OUTSIDE_WORKSPACE = new OrRequestMatcher(
            pathPattern("/v1/me"), pathPattern("/v1/me/workspaces"), pathPattern("/v1/workspaces"));

    private final WorkspaceService workspaces;
    private final HandlerExceptionResolver resolver;

    WorkspaceHeaderFilter(WorkspaceService workspaces, HandlerExceptionResolver resolver) {
        this.workspaces = workspaces;
        this.resolver = resolver;
    }

    // Controller dùng chung, để 404 của controller giống hệt 404 của filter.
    static ErrorResponseException workspaceNotFound() {
        return new ErrorResponseException(HttpStatus.NOT_FOUND,
                ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "Workspace not found"), null);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !API.matches(request) || OUTSIDE_WORKSPACE.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Optional<UUID> workspaceId = parse(request);
        Optional<String> subject = subject();
        boolean member;
        try {
            member = workspaceId.isPresent() && subject.isPresent()
                    && workspaces.isMember(subject.get(), workspaceId.get());
        } catch (RuntimeException ex) {
            // DB lỗi lúc kiểm Member: cũng phải qua resolver, để ra 500 Problem Details có traceId và log ERROR như lỗi
            // trong controller. Không thì exception rơi xuống /error của Boot.
            reject(request, response, ex);
            return;
        }
        if (!member) {
            reject(request, response, workspaceNotFound());
            return;
        }
        String id = workspaceId.get().toString();
        // Span HTTP của request (ServerHttpObservationFilter mở trước chain của Security) mang workspace_id.
        // High cardinality: chỉ vào span, không thành nhãn của metric http.server.requests.
        ServerHttpObservationFilter.findObservationContext(request)
                .ifPresent(context -> context.addHighCardinalityKeyValue(KeyValue.of(WORKSPACE_ID, id)));
        // MDC: có trong mọi dòng log JSON của request. Đóng là gỡ: request sau trên cùng luồng không mang ID cũ.
        // Không dùng baggage (observability.md): scope baggage mở trong chain của Security đóng lệch thứ tự với scope
        // observation của Security, Workspace rò sang request sau (đo ở bước 11 ticket G1-03).
        try (MDC.MDCCloseable ignored = MDC.putCloseable(WORKSPACE_ID, id)) {
            // Từ đây tới hết request, mọi transaction chạy với app.workspace_id = workspaceId.
            CurrentWorkspace.callIn(workspaceId.get(), () -> {
                chain.doFilter(request, response);
                return null;
            });
        } catch (IOException | ServletException | RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            // callIn khai báo "throws X"; lambda ném hai loại checked exception nên X thành Exception.
            throw new ServletException(ex);
        }
    }

    // Lỗi trong filter không tới @RestControllerAdvice: chuyển cho resolver như SecurityConfig.
    // Resolver không xử lý được thì ném lại: im lặng trả một mã lỗi sẽ giấu mất exception.
    private void reject(HttpServletRequest request, HttpServletResponse response, Exception ex) {
        if (resolver.resolveException(request, response, null, ex) == null) {
            throw ex instanceof RuntimeException runtime ? runtime : new IllegalStateException(ex);
        }
    }

    // Đúng một header, giá trị là UUID. Lặp header hay "a,b" đều bị từ chối: không đoán client muốn Workspace nào.
    private static Optional<UUID> parse(HttpServletRequest request) {
        List<String> values = Collections.list(request.getHeaders(HEADER));
        if (values.size() != 1) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(values.getFirst()));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    // Filter đứng sau AuthorizationFilter nên tới đây request đã có JWT hợp lệ. Token không có sub thì không là Member.
    private static Optional<String> subject() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt && jwt.getSubject() != null) {
            return Optional.of(jwt.getSubject());
        }
        return Optional.empty();
    }
}
