package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
// jwt(): đặt sẵn JwtAuthenticationToken vào SecurityContext, không qua JwtDecoder (JwtAuthenticationTests kiểm).
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.util.UUID;

import com.jayway.jsonpath.JsonPath;

import io.github.hoangduoc0603.commercehub.workspace.application.WorkspaceService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.CannotCreateTransactionException;

// Lỗi DB lúc filter X-Workspace-Id kiểm Member (review kết ticket G1-03). Kiểm Member chạy trong filter, trước
// DispatcherServlet, nên exception không tự tới ApiExceptionHandler: phải ra cùng 500 Problem Details như lỗi trong
// controller (rest-api.md mục "Lỗi 500", UnexpectedErrorTests), không rơi xuống /error của Boot.
// Lớp riêng: @MockitoSpyBean tạo context riêng.
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class WorkspaceHeaderFilterFailureTests {

    @Autowired
    MockMvcTester mvc;

    @MockitoSpyBean
    WorkspaceService workspaces;

    @Test
    void BR04_databaseErrorDuringMemberCheckReturns500Problem(CapturedOutput output) throws Exception {
        // Message giống lỗi thật khi PgBouncer hay PostgreSQL sập: có chuỗi kết nối, không được ra tới client.
        doThrow(new CannotCreateTransactionException(UnexpectedErrorTests.SECRET))
                .when(workspaces).isMember(anyString(), any(UUID.class));
        UUID workspaceId = UUID.randomUUID();

        MvcTestResult result = mvc.get().uri("/v1/workspaces/{id}", workspaceId)
                .with(jwt().jwt(token -> token.subject(UUID.randomUUID().toString()).claim("email", "db@shop.vn")))
                .header("X-Workspace-Id", workspaceId.toString())
                .exchange();

        ProblemDetailsTests.assertGenericProblem(result, HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("Unexpected error");
        assertThat(result).bodyText().doesNotContain("s3cr3t");
        // Log ERROR của ApiExceptionHandler có traceId của body: nối được lỗi với stack trace.
        String traceId = JsonPath.read(result.getResponse().getContentAsString(), "$.traceId");
        assertThat(output).contains("ERROR").contains(traceId).contains("CannotCreateTransactionException");
    }
}
