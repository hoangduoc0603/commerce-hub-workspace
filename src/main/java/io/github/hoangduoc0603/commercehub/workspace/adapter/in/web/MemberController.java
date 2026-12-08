package io.github.hoangduoc0603.commercehub.workspace.adapter.in.web;

import io.github.hoangduoc0603.commercehub.workspace.application.MemberService;
import io.github.hoangduoc0603.commercehub.workspace.application.MemberService.MemberView;
import io.github.hoangduoc0603.commercehub.workspace.domain.Role;
import io.github.hoangduoc0603.commercehub.workspace.domain.Scope;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;
import java.util.UUID;

// Member của một Workspace (F1.2a, F1.2b). Filter X-Workspace-Id đã kiểm người gọi là Member.
@RestController
class MemberController {
    private final MemberService members;

    MemberController(MemberService members) {
        this.members = members;
    }

    @GetMapping("/v1/workspaces/{id}/members")
    MemberListResponse list(@PathVariable UUID id) {
        return members.list(id)
                .map(found -> new MemberListResponse(found.stream().map(MemberResponse::from).toList()))
                // Cùng 404 với filter: không phân biệt "Workspace không có" với "không phải Workspace của header".
                .orElseThrow(WorkspaceHeaderFilter::workspaceNotFound);
    }

    // PUT thay toàn bộ Role và Scope; chỉ Owner (F1.2a). Người gọi lấy từ token, không nhận từ body (BR-04).
    @PutMapping("/v1/workspaces/{id}/members/{accountId}")
    ResponseEntity<MemberResponse> change(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                                          @PathVariable UUID accountId,
                                          // Mọi header của request, giữ từng dòng: If-Match có thể lặp nhiều dòng.
                                          @RequestHeader HttpHeaders headers,
                                          @Valid @RequestBody ChangeMemberRequest request) {
        // Chỉ đổi cú pháp ở đây; thiếu header thì service mới trả 428, sau khi đã kiểm quyền (404 trước 428).
        return members.change(id, TokenIdentity.from(jwt).subject(), accountId, request.roles(),
                        request.shopScope().toScope(), request.warehouseScope().toScope(),
                        IfMatchHeader.versions(headers.get(HttpHeaders.IF_MATCH)))
                // eTag tự thêm ngoặc kép: 1 thành "1" (rest-api.md). Gửi ETag trong response của PUT là lệch
                // RFC 9110 §9.3.4 có chủ đích: client dùng body của response, không dùng bản nó gửi.
                .map(changed -> ResponseEntity.ok()
                        .eTag(Long.toString(changed.version()))
                        .body(MemberResponse.from(changed)))
                .orElseThrow(WorkspaceHeaderFilter::workspaceNotFound);
    }

    // Lệnh phát lại Member (story 28, chỉ Owner; Platform Admin hoãn, G1-07). Không body, không Idempotency-Key: gửi
    // lại lệnh chỉ phát thêm một lượt cùng version, vô hại.
    // 202, không 200: event mới được xếp gửi sau commit, chưa có ack của broker; lỗi gửi chỉ nằm trong log.
    @PostMapping("/v1/workspaces/{id}/members/replay")
    ResponseEntity<ReplayResponse> replay(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return members.replay(id, TokenIdentity.from(jwt).subject())
                .map(count -> ResponseEntity.accepted().body(new ReplayResponse(count)))
                .orElseThrow(WorkspaceHeaderFilter::workspaceNotFound);
    }

    // Số Member đã xếp gửi, để người vận hành biết lệnh đã chạy tới đâu.
    record ReplayResponse(int replayed) {
    }

    // Đủ cả ba field: PUT thay toàn bộ, thiếu field nào là 400 chứ không giữ giá trị cũ.
    record ChangeMemberRequest(
            // @Size bỏ qua null nên cần @NotNull. Phần tử null (["OWNER", null]) cũng là 400.
            @NotNull @Size(min = 1) @Nullable Set<@NotNull Role> roles,
            // @Valid: không có thì Spring không kiểm constraint bên trong ScopeRequest.
            @NotNull @Valid @Nullable ScopeRequest shopScope,
            @NotNull @Valid @Nullable ScopeRequest warehouseScope) {
    }

    record ScopeRequest(
            // Boolean, không boolean: thiếu "all" thì Jackson gán false cho kiểu nguyên thủy, thành "không gì cả".
            @NotNull @Nullable Boolean all,
            // Chặn body bất thường. Hạn mức thật (50 Shop mỗi Workspace, SRS mục 2) có từ Giai đoạn 3.
            @NotNull @Size(max = 1000) @Nullable List<@NotNull UUID> ids) {

        // Cùng bất biến với Scope, kiểm ở đây để thành 400 kèm pointer thay vì IllegalArgumentException (500).
        // Bean Validation coi method isX() là thuộc tính X: pointer là #/shopScope/idsEmptyWhenAll.
        @AssertTrue(message = "ids must be empty when all is true")
        public boolean isIdsEmptyWhenAll() {
            // Thiếu field thì @NotNull đã báo, ở đây không báo thêm.
            return all == null || ids == null || !all || ids.isEmpty();
        }

        // Chỉ gọi sau @Valid, nên all và ids không null.
        Scope toScope() {
            return new Scope(all, ids);
        }
    }

    // Bọc trong object như mọi response danh sách (rest-api.md).
    record MemberListResponse(List<MemberResponse> items) {
    }

    // Scope là record {all, ids} nên Jackson ghi đúng dạng của API. version: client gửi lại thành If-Match: "<version>".
    record MemberResponse(UUID accountId, Set<Role> roles, Scope shopScope, Scope warehouseScope, long version) {
        static MemberResponse from(MemberView member) {
            return new MemberResponse(member.accountId(), member.roles(), member.shopScope(),
                    member.warehouseScope(), member.version());
        }
    }
}
