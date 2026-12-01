package com.morningtider.spk.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.Resource;
import jakarta.servlet.http.Cookie;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(
    properties = {
        "platform.admin-password=local-test-password",
        "platform.repository-base-url=https://spk.example",
    }
)
@AutoConfigureMockMvc
@TestExecutionListeners(DependencyInjectionTestExecutionListener.class)
class DsmPublishingFlowTest {

    @TempDir
    static Path directory;

    @Resource
    private MockMvc mvc;

    @Resource
    private ObjectMapper objectMapper;

    @Resource
    private JdbcTemplate jdbcTemplate;

    @DynamicPropertySource
    static void configureStorage(DynamicPropertyRegistry registry) {
        registry.add(
            "spring.datasource.url",
            () -> "jdbc:sqlite:" + directory.resolve("test.db")
        );
        registry.add("platform.storage", () ->
            directory.resolve("artifacts").toString()
        );
    }

    @Test
    void publishesDownloadsAndWithdrawsAnUploadedPackage() throws Exception {
        MockHttpSession session = login();
        Cookie writeToken = csrfCookie();
        byte[] spk = spk();

        MockHttpServletResponse uploaded = mvc
            .perform(
                multipart("/api/admin/packages")
                    .file(
                        new MockMultipartFile(
                            "file",
                            "demo.spk",
                            "application/octet-stream",
                            spk
                        )
                    )
                    .session(session)
                    .cookie(writeToken)
                    .header("X-XSRF-TOKEN", writeToken.getValue())
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("DRAFT"))
            .andReturn()
            .getResponse();
        JsonNode result = objectMapper.readTree(
            uploaded.getContentAsByteArray()
        );
        String id = result.path("data").path("id").asText();
        String download = "/downloads/" + id + ".spk";
        mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages").isEmpty());
        mvc.perform(get(download)).andExpect(status().isNotFound());

        mvc.perform(
            post("/api/admin/packages/" + id + "/publish")
                .session(session)
                .cookie(writeToken)
                .header("X-XSRF-TOKEN", writeToken.getValue())
        ).andExpect(status().isOk());
        mvc.perform(dsmQuery()).andExpect(
            jsonPath("$.packages[0].link").value(
                "https://spk.example" + download
            )
        );
        Path index = directory
            .resolve("artifacts")
            .resolve(id + ".spk.dsm-v1.json");
        assertTrue(Files.isRegularFile(index));
        mvc.perform(dsmQuery()).andExpect(
            jsonPath("$.packages[0].package").value("demo")
        );
        mvc.perform(get(download))
            .andExpect(status().isOk())
            .andExpect(content().bytes(spk));
        mvc.perform(get(download).header("Range", "bytes=0-15")).andExpect(
            status().isPartialContent()
        );

        mvc.perform(
            post("/api/admin/packages/" + id + "/withdraw")
                .session(session)
                .cookie(writeToken)
                .header("X-XSRF-TOKEN", writeToken.getValue())
        ).andExpect(status().isOk());
        mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages").isEmpty());
        mvc.perform(get(download)).andExpect(status().isNotFound());
        String history = "/api/admin/packages/" + id + "/publication-history";
        mvc.perform(get(history)).andExpect(status().isUnauthorized());
        mvc.perform(get(history).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(2))
            .andExpect(jsonPath("$.data[0].newState").value("WITHDRAWN"))
            .andExpect(jsonPath("$.data[1].actor").value("admin"));
        assertEquals(
            "admin",
            jdbcTemplate.queryForObject(
                "SELECT actor FROM spk_publication_events WHERE artifact_id = ? AND previous_state = 'DRAFT' AND new_state = 'PUBLISHED'",
                String.class,
                id
            )
        );
        assertEquals(
            1,
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM spk_publication_events WHERE artifact_id = ? AND previous_state = 'PUBLISHED' AND new_state = 'WITHDRAWN'",
                Integer.class,
                id
            )
        );
    }

    @Test
    void savesAndUpdatesProjectConfigurationForAuthenticatedAdministrator() throws Exception {
        String path = "/api/admin/upstream/projects";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        MockHttpSession session = login();
        mvc.perform(get(path + "/missing/candidate").session(session))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.errorCode").value("0030006"));
        Cookie token = csrfCookie();
        String original = """
        {"name":"BookOrbit","repository":"https://github.com/MorningTider/bookorbit",
        "source":"FALLBACK","refName":"v1","fallbackBranch":"codex/bookorbit-custom"}
        """;
        MockHttpServletResponse created = mvc
            .perform(
                post(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(original)
            )
            .andExpect(status().isOk())
            .andExpect(
                jsonPath("$.data.fallbackBranch").value(
                    "codex/bookorbit-custom"
                )
            )
            .andReturn()
            .getResponse();
        String id = objectMapper
            .readTree(created.getContentAsByteArray())
            .path("data")
            .path("id")
            .asText();
        String updated = original.replace("FALLBACK", "RELEASE");
        mvc.perform(
            put(path + "/" + id)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(updated)
        )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.refName").value(""));
        mvc.perform(get(path).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].id").value(id))
            .andExpect(jsonPath("$.data[0].source").value("RELEASE"));
    }

    private MockHttpSession login() throws Exception {
        Cookie loginToken = csrfCookie();
        MockHttpSession session = (MockHttpSession) mvc
            .perform(
                post("/api/login")
                    .cookie(loginToken)
                    .header("X-XSRF-TOKEN", loginToken.getValue())
                    .param("username", "admin")
                    .param("password", "local-test-password")
            )
            .andExpect(status().isNoContent())
            .andReturn()
            .getRequest()
            .getSession(false);
        assertNotNull(session);
        return session;
    }

    private Cookie csrfCookie() throws Exception {
        Cookie cookie = mvc
            .perform(get("/api/public/csrf"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getCookie("XSRF-TOKEN");
        assertNotNull(cookie);
        return cookie;
    }

    private MockHttpServletRequestBuilder dsmQuery() {
        return get("/repository")
            .param("unique", "synology_geminilake_920+")
            .param("arch", "geminilake")
            .param("major", "7")
            .param("minor", "4")
            .param("build", "90080")
            .param("package_update_channel", "beta");
    }

    private byte[] spk() throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(output)) {
            byte[] info = """
            package="demo"
            version="1.0-1"
            arch="geminilake"
            os_min_ver="7.0-40000"
            """.getBytes(StandardCharsets.UTF_8);
            entry(tar, "INFO", info);
            entry(tar, "package.tgz", new byte[] { 0 });
        }
        return output.toByteArray();
    }

    private void entry(
        TarArchiveOutputStream tar,
        String name,
        byte[] data
    ) throws IOException {
        TarArchiveEntry entry = new TarArchiveEntry(name);
        entry.setSize(data.length);
        tar.putArchiveEntry(entry);
        tar.write(data);
        tar.closeArchiveEntry();
    }
}
