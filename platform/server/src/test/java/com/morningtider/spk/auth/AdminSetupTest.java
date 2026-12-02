package com.morningtider.spk.auth;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.annotation.Resource;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
        "spring.datasource.url=jdbc:sqlite::memory:",
        "platform.admin-password=",
        "SPK_ADMIN_SETUP_TOKEN=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
    }
)
@AutoConfigureMockMvc
@TestExecutionListeners(DependencyInjectionTestExecutionListener.class)
class AdminSetupTest {

    @Resource
    private MockMvc mvc;

    @Test
    void firstRegisteredAccountBecomesAdministrator() throws Exception {
        String path = "/api/public/admin-setup";
        mvc.perform(get(path)).andExpect(
            jsonPath("$.data.registrationAvailable").value(true)
        );
        Cookie token = mvc
            .perform(get("/api/public/csrf"))
            .andReturn()
            .getResponse()
            .getCookie("XSRF-TOKEN");
        assertNotNull(token);
        String registration = """
        {"username":"first-owner","password":"local-setup-password",
         "token":"0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"}
        """;
        mvc.perform(
            post("/api/public/register")
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    registration.replace("0123456789abcdef", "ffffffffffffffff")
                )
        ).andExpect(status().isForbidden());
        mvc.perform(
            post("/api/public/register")
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(registration)
        ).andExpect(status().isOk());
        mvc.perform(get(path)).andExpect(
            jsonPath("$.data.registrationAvailable").value(false)
        );
        mvc.perform(
            post("/api/public/register")
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"username":"second-owner","password":"local-setup-password"}
                    """
                )
        ).andExpect(status().isOk());
        mvc.perform(
            post("/api/login")
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .param("username", "first-owner")
                .param("password", "local-setup-password")
        ).andExpect(status().isNoContent());
        MockHttpSession ordinary = (MockHttpSession) mvc
            .perform(
                post("/api/login")
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .param("username", "second-owner")
                    .param("password", "local-setup-password")
            )
            .andExpect(status().isNoContent())
            .andReturn()
            .getRequest()
            .getSession(false);
        assertNotNull(ordinary);
        mvc.perform(get("/api/account/me").session(ordinary))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.administrator").value(false));
        mvc.perform(get("/api/admin/me").session(ordinary)).andExpect(
            status().isForbidden()
        );
    }
}
