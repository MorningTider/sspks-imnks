package com.morningtider.spk.common.component;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

class GlobalExceptionHandlerTest {

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
        new ErrorController())
        .setControllerAdvice(new GlobalExceptionHandler())
        .build();

    @Test
    void returnsBusinessCodeWithHttpStatus() throws Exception {
        mvc.perform(get("/business"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("1"))
            .andExpect(jsonPath("$.errorCode").value("0010003"));
    }

    @Test
    void wrapsRequestErrorsAndPreservesProtocolHeaders() throws Exception {
        mvc.perform(get("/required"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("400"));
        mvc.perform(post("/required"))
            .andExpect(status().isMethodNotAllowed())
            .andExpect(header().exists(HttpHeaders.ALLOW))
            .andExpect(jsonPath("$.errorCode").value("405"));
    }

    @Test
    void hidesUnexpectedExceptionDetails() throws Exception {
        mvc.perform(get("/unexpected"))
            .andExpect(status().isInternalServerError())
            .andExpect(jsonPath("$.errorCode").value("500"))
            .andExpect(jsonPath("$.msg").value("服务器内部错误"));
    }

    @RestController
    public static class ErrorController {

        @GetMapping("/business")
        public void business() {
            throw new ArtifactException(ArtifactErrorCode.SPK_NOT_FOUND);
        }

        @GetMapping("/required")
        public void required(@RequestParam String name) {}

        @GetMapping("/unexpected")
        public void unexpected() {
            throw new IllegalStateException("内部异常详情");
        }
    }
}
