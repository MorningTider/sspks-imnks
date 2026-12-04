package com.morningtider.spk.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.morningtider.spk.auth.entity.AccountAuditDo;
import com.morningtider.spk.auth.mapper.AccountAuditMapper;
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

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
        "platform.admin-password=",
        "SPK_ADMIN_SETUP_TOKEN=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
    })
@AutoConfigureMockMvc
@TestExecutionListeners(DependencyInjectionTestExecutionListener.class)
class AdminSetupTest {

    @Resource
    private MockMvc mvc;

    @Resource
    private AccountAuditMapper accountAuditMapper;

    @Test
    void firstRegisteredAccountBecomesAdministrator() throws Exception {
        String path = "/api/public/admin-setup";
        mvc.perform(get(path)).andExpect(jsonPath("$.data.registrationAvailable").value(true));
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
        mvc.perform(post("/api/public/register")
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(registration.replace("0123456789abcdef", "ffffffffffffffff"))).andExpect(status().isForbidden());
        mvc.perform(post("/api/public/register")
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(registration)).andExpect(status().isOk());
        mvc.perform(get(path)).andExpect(jsonPath("$.data.registrationAvailable").value(false));
        mvc.perform(post("/api/public/register")
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"username":"second-owner","password":"local-setup-password"}
                    """)).andExpect(status().isOk());
        MockHttpSession administrator = (MockHttpSession) mvc
            .perform(post("/api/login")
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .param("username", "first-owner")
                    .param("password", "local-setup-password"))
            .andExpect(status().isOk())
            .andReturn()
            .getRequest()
            .getSession(false);
        mvc.perform(post("/api/login")
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .param("username", "second-owner")
                .param("password", "wrong-test-password")).andExpect(status().isUnauthorized());
        MockHttpSession ordinary = (MockHttpSession) mvc
            .perform(post("/api/login")
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .param("username", "second-owner")
                    .param("password", "local-setup-password"))
            .andExpect(status().isOk())
            .andReturn()
            .getRequest()
            .getSession(false);
        assertNotNull(ordinary);
        mvc.perform(get("/api/account/me").session(ordinary))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.administrator").value(false));
        mvc.perform(get("/api/admin/me").session(ordinary)).andExpect(status().isForbidden());
        String auditPath = "/api/admin/account/audit";
        mvc.perform(get(auditPath)).andExpect(status().isUnauthorized());
        mvc.perform(get(auditPath).session(ordinary)).andExpect(status().isForbidden());
        String logoutPath = "/api/logout";
        mvc.perform(post(logoutPath).session(ordinary)).andExpect(status().isForbidden());
        mvc.perform(post(logoutPath)
                .session(ordinary)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("0"))
            .andExpect(cookie().maxAge("XSRF-TOKEN", 0));
        assertTrue(ordinary.isInvalid());
        mvc.perform(get("/api/account/me").session(ordinary)).andExpect(status().isUnauthorized());
        mvc.perform(get(auditPath).session(administrator))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(4))
            .andExpect(jsonPath("$.data[0].occurredAt").isNumber());
        for (String action : new String[] {
            "LOGIN_FAILED",
            "LOGIN_SUCCEEDED",
            "LOGOUT",
        }) {
            assertEquals(1L,
                accountAuditMapper.selectCount(Wrappers.lambdaQuery(AccountAuditDo.class)
                        .eq(AccountAuditDo::getUsername, "second-owner")
                        .eq(AccountAuditDo::getAction, action)));
        }
    }
}
