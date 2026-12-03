package io.github.hoangduoc0603.commercehub.workspace.adapter.in.web;

import io.github.hoangduoc0603.commercehub.workspace.application.IdempotentRequest;
import io.github.hoangduoc0603.commercehub.workspace.application.WorkspaceService;
import io.github.hoangduoc0603.commercehub.workspace.application.WorkspaceService.MyWorkspace;
import io.github.hoangduoc0603.commercehub.workspace.domain.Role;
import io.github.hoangduoc0603.commercehub.workspace.domain.Workspace;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.util.List;
import java.util.Set;
import java.util.UUID;

// Account luôn lấy từ token, không nhận accountId từ request (BR-04).
@RestController
class WorkspaceController {
    private final WorkspaceService workspaces;
    private final RequestFingerprint fingerprint;

    WorkspaceController(WorkspaceService workspaces, RequestFingerprint fingerprint) {
        this.workspaces = workspaces;
        this.fingerprint = fingerprint;
    }

    // Gửi lại cùng Idempotency-Key thì nhận lại đúng response lần đầu, kể cả Location (rest-api.md).
    @PostMapping("/v1/workspaces")
    ResponseEntity<WorkspaceResponse> create(@AuthenticationPrincipal Jwt jwt,
                                             @RequestHeader(name = IdempotencyKeyHeader.NAME, required = false)
                                             @Nullable String idempotencyKey,
                                             @Valid @RequestBody CreateWorkspaceRequest request) {
        TokenIdentity identity = TokenIdentity.from(jwt);
        // request đã qua @Valid và đã bỏ khoảng trắng hai đầu tên: fingerprint tính trên request đã chuẩn hóa.
        IdempotentRequest idempotency = IdempotencyKeyHeader.parse(idempotencyKey)
                .map(key -> new IdempotentRequest(key, fingerprint.of("POST /v1/workspaces", request)))
                .orElse(null);
        MyWorkspace created = workspaces.create(identity.subject(), identity.email(), request.name(), idempotency);
        URI location = UriComponentsBuilder.fromPath("/v1/workspaces/{id}").buildAndExpand(created.id()).toUri();
        return ResponseEntity.created(location).body(WorkspaceResponse.from(created));
    }

    @GetMapping("/v1/me/workspaces")
    WorkspaceListResponse mine(@AuthenticationPrincipal Jwt jwt) {
        return new WorkspaceListResponse(workspaces.findMine(TokenIdentity.from(jwt).subject()).stream()
                .map(WorkspaceResponse::from)
                .toList());
    }

    // Filter đã kiểm X-Workspace-Id. Cần header dù id đã có trong đường dẫn: mọi API trong Workspace đi chung một luật.
    @GetMapping("/v1/workspaces/{id}")
    WorkspaceResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return workspaces.findById(id, TokenIdentity.from(jwt).subject())
                .map(WorkspaceResponse::from)
                .orElseThrow(WorkspaceHeaderFilter::workspaceNotFound);
    }

    // Bọc trong object để sau này thêm nextCursor mà không phá client.
    record WorkspaceListResponse(List<WorkspaceResponse> items) {
    }

    record CreateWorkspaceRequest(
            // @Size bỏ qua null nên cần thêm @NotNull.
            @NotNull @Size(min = 1, max = Workspace.MAX_NAME_LENGTH)
            // PostgreSQL không lưu đúng được NUL và surrogate lẻ (nửa emoji).
            @Pattern(regexp = "[^\\x00\\p{Cs}]*", message = "must not contain NUL or unpaired surrogate characters")
            @Nullable String name) {

        // Chạy trước @Valid, nên 1–100 ký tự được tính trên tên đã bỏ khoảng trắng hai đầu.
        CreateWorkspaceRequest {
            name = name == null ? null : name.strip();
        }
    }

    record WorkspaceResponse(UUID id, String name, Set<Role> roles) {
        static WorkspaceResponse from(MyWorkspace workspace) {
            return new WorkspaceResponse(workspace.id(), workspace.name(), workspace.roles());
        }
    }
}
