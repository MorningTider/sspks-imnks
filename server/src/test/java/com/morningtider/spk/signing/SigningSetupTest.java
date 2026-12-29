package com.morningtider.spk.signing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** 仅在全新的 SQLite、密钥和安装包目录里演练首次配置。 */
@SpringBootTest(properties = {
        "platform.admin-password=temporary-setup-test",
        "SPK_SIGNING_MASTER_KEY=",
        "SPK_SIGNING_MASTER_KEY_FILE=",
        "SPK_DEFAULT_WORKFLOW_ONLY=true",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
    })
@AutoConfigureMockMvc
class SigningSetupTest {

    private static final String ROOT = "/api/admin/signing";
    private static final String CREATE = ROOT + "/master-key";
    private static final String ENABLE = ROOT + "/initialize";
    private static final Map<String, Boolean> YES = Map.of("confirmed", true);

    @TempDir
    static Path temp;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) throws IOException {
        Path root = temp.toRealPath();
        registry.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + root.resolve("platform.db"));
        registry.add("platform.storage", () ->
            root.resolve("packages").toString());
        registry.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            root.resolve("images").toString());
        registry.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            root.resolve("deps").toString());
    }

    @Resource
    private MockMvc mvc;

    @Resource
    private JdbcTemplate db;

    @Resource
    private ObjectMapper json;

    private MockHttpServletResponse send(String path,
        Object body) throws Exception {
        return mvc
            .perform(post(path)
                    .with(user("admin").roles("ADMIN"))
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsBytes(body)))
            .andReturn()
            .getResponse();
    }

    private JsonNode overview() throws Exception {
        MockHttpServletResponse response = mvc
            .perform(get(ROOT).with(user("admin").roles("ADMIN")))
            .andReturn()
            .getResponse();
        assertEquals(200, response.getStatus());
        return json.readTree(response.getContentAsByteArray()).path("data");
    }

    @Test
    void onlyAdminMayProvisionOnceAndEnableAfterBackupAndFreshReview() throws Exception {
        Path key = temp.resolve(".sspks-signing/master.key");
        assertEquals("MISSING", overview().path("masterKeySource").asText());
        assertFalse(Files.exists(key.getParent()));
        assertEquals(403,
            mvc
                .perform(post(CREATE).with(user("admin").roles("ADMIN")))
                .andReturn()
                .getResponse()
                .getStatus());
        assertEquals(403,
            mvc
                .perform(post(CREATE).with(user("viewer").roles("USER")).with(csrf()))
                .andReturn()
                .getResponse()
                .getStatus());
        assertEquals(400, send(CREATE, Map.of("confirmed", false)).getStatus());
        assertEquals(400,
            send(CREATE,
                Map.of("confirmed", true, "masterKey", "forbidden")).getStatus());
        assertFalse(Files.exists(key.getParent()));
        CountDownLatch release = new CountDownLatch(1);
        try (ExecutorService tasks = Executors.newFixedThreadPool(2)) {
            Future<MockHttpServletResponse> first = tasks.submit(() -> {
                release.await();
                return send(CREATE, YES);
            });
            Future<MockHttpServletResponse> second = tasks.submit(() -> {
                release.await();
                return send(CREATE, YES);
            });
            release.countDown();
            List<MockHttpServletResponse> responses = List.of(first.get(),
                second.get());
            assertEquals(List.of(200, 409),
                responses
                    .stream()
                    .map(MockHttpServletResponse::getStatus)
                    .sorted()
                    .toList());
            for (MockHttpServletResponse response : responses) {
                assertFalse(response
                        .getContentAsString()
                        .contains(Files.readString(key)));
                assertFalse(response.getContentAsString().contains(temp.toString()));
            }
        }
        assertEquals("rwx------",
            PosixFilePermissions.toString(Files.getPosixFilePermissions(key.getParent())));
        assertEquals("rw-------",
            PosixFilePermissions.toString(Files.getPosixFilePermissions(key)));
        String original = Files.readString(key);
        assertTrue(original.matches("[0-9a-f]{64}"));
        JsonNode state = overview();
        assertEquals("MANAGED", state.path("masterKeySource").asText());
        assertTrue(state.path("masterKeyConfigured").asBoolean());
        assertFalse(state.path("enabled").asBoolean());
        assertEquals(0, state.path("certificates").size());
        assertEquals(409, send(CREATE, YES).getStatus());
        String review = state.path("preflight").path("reviewId").asText();
        assertEquals(400,
            send(ENABLE,
                Map.of("confirmed", true, "reviewId", review)).getStatus());
        db.update("""
            INSERT INTO spk_artifacts(id,package_id,version,arch,display_name,sha256,size_bytes,state,created_at)
            VALUES('one','a','1','noarch','a',?,1,'PUBLISHED','2026-01-01'),
                ('two','b','2','x86_64','b',?,2,'DRAFT','2026-01-02')
            """,
            "1".repeat(64),
            "2".repeat(64));
        assertEquals(409, send(ENABLE, approval(review)).getStatus());
        JsonNode checked = overview().path("preflight");
        assertEquals(1, checked.path("publishedCount").asInt());
        assertEquals(2, checked.path("blockedCount").asInt());
        assertFalse(overview().path("enabled").asBoolean());
        MockHttpServletResponse activated = send(ENABLE,
            approval(checked.path("reviewId").asText()));
        assertEquals(200, activated.getStatus());
        assertFalse(activated.getContentAsString().contains(original));
        assertEquals(2, overview().path("unsignedCount").asInt());
        assertTrue(original.equals(Files.readString(key)));
        Files.delete(key);
        assertTrue(overview().path("enabled").asBoolean());
        assertFalse(overview().path("masterKeyConfigured").asBoolean());
        assertEquals(409, send(CREATE, YES).getStatus());
        assertFalse(Files.exists(key));
        for (String name : List.of("platform.db", "platform.db-wal")) {
            Path file = temp.resolve(name);
            if (Files.exists(file)) assertFalse(new String(Files.readAllBytes(file),
                    StandardCharsets.ISO_8859_1).contains(original));
        }
    }

    private Map<String, Object> approval(String reviewId) {
        return Map.of("confirmed",
            true,
            "backupConfirmed",
            true,
            "reviewId",
            reviewId);
    }
}
