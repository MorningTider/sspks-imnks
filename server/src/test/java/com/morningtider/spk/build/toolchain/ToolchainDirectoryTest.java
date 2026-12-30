package com.morningtider.spk.build.toolchain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.morningtider.spk.build.exception.BuildException;
import jakarta.annotation.Resource;
import java.net.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** 在独立 SQLite 中验证管理员维护、授权与版本目录启用的边界。 */
@SpringBootTest(properties = {
        "platform.admin-password=directory-test",
        "platform.repository-base-url=https://repo.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "SPK_TOOLCHAIN_MIRRORS=old=https://legacy.example.org",
        "SPK_TOOLCHAIN_DEFAULT_SOURCE=old",
        "SPK_TOOLCHAIN_HTTPS_PROXY=",
        "SPK_BUILD_IMAGE_REGISTRIES=docker.io",
    })
@AutoConfigureMockMvc
@Transactional
class ToolchainDirectoryTest {

    private static final String API = "/api/admin/toolchains/mirrors";
    private static final String HOST = "mirror.example.org";
    private static final String PLATFORM = "linux/amd64";

    @TempDir
    static Path storage;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + storage.resolve("directory.db"));
        properties.add("platform.storage", () ->
            storage.resolve("spks").toString());
    }

    @Resource
    private MockMvc mvc;

    @Resource
    private MirrorCatalog catalog;

    @Resource
    private TrustedToolImages images;

    @MockitoBean
    private RegistryIndex registry;

    @Test
    @WithMockUser(roles = "ADMIN")
    void enqueuesOnlyTheResolvedPlatformManifestAndKeepsDigestRetriesOffline() throws Exception {
        String api = "/api/admin/build-images";
        String digest = "sha256:" + "f".repeat(64);
        String pinned = "docker.io/library/alpine@" + digest;
        when(registry.pinTag(anyList(),
                eq("library/alpine"),
                eq("3.21.3"),
                eq(PLATFORM),
                eq(Proxy.NO_PROXY))).thenReturn(digest);
        for (String name : List.of("alpine:3.21.3", pinned)) {
            mvc.perform(post(api)
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"image\":\"" + name + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.image").value(pinned))
                .andExpect(jsonPath("$.data.state").value("QUEUED"));
        }
        mvc.perform(get(api))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.images.length()").value(1));
    }

    private String write(String id, String host, long revision) {
        return """
        {"id":"%s","url":"https://%s","cdn":"cdn.example.org","revision":%d}
        """.formatted(id, host, revision);
    }

    @Test
    @WithMockUser(roles = "USER")
    void userCannotRegister() throws Exception {
        mvc.perform(put(API + "/entries")
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(write("edge", HOST, 0))).andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void registrationDoesNotChangeSelection() throws Exception {
        mvc.perform(put(API + "/entries")
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(write("edge", HOST, 0))).andExpect(status().isOk());
        assertEquals("legacy.example.org", catalog.origin());
        assertEquals(HOST, catalog.options().mirrors().get("edge"));
    }

    private long save(String id, String host, long previous) throws Exception {
        mvc.perform(put(API + "/entries")
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(write(id, host, previous))).andExpect(status().isOk());
        return catalog
            .options()
            .managed()
            .stream()
            .filter(m -> m.id().equals(id))
            .findFirst()
            .orElseThrow()
            .revision();
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void publicSiteRequiresVerificationAndActiveEntryCannotBeChanged() throws Exception {
        long revision = save("edge", HOST, 0);
        mvc.perform(get(API))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.selected").value("old"))
            .andExpect(jsonPath("$.data.managed[0].cdn").value("cdn.example.org"));
        String probe = """
        {"id":"edge","revision":%d,"template":"go","platform":"linux/amd64"}
        """.formatted(revision);
        RegistryIndex.Result success = new RegistryIndex.Result(true,
            true,
            true,
            true,
            new TrustedToolImages.Candidate("docker.io/library/golang@sha256:" + "a".repeat(64),
                "1.22.4",
                Map.of("go", "1.22.4")),
            null);
        when(registry.checkPublic(eq(HOST),
                eq("cdn.example.org"),
                eq("go"),
                eq(PLATFORM),
                anyList(),
                eq(Proxy.NO_PROXY),
                eq(true))).thenReturn(new RegistryIndex.Result(false,
                false,
                false,
                false,
                null,
                "unavailable"),
            success);
        mvc.perform(put(API)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(probe))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.download").value(false));
        assertEquals("old", catalog.options().selected());
        mvc.perform(post(API + "/test")
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(probe))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.download").value(true));
        assertEquals("old", catalog.options().selected());
        mvc.perform(put(API)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(probe)).andExpect(status().isOk());
        assertTrue(catalog.current().managed());
        assertEquals(HOST, images.access("go").origin());
        assertEquals(revision, images.access("go").revision());
        when(registry.checkPublic(HOST,
                "cdn.example.org",
                "go",
                PLATFORM,
                List.of(),
                Proxy.NO_PROXY,
                false)).thenReturn(success);
        assertEquals(success.candidate(),
            catalog
                .resolve(images.access("go"), "go", PLATFORM, List.of())
                .getFirst());
        String removal = "{\"id\":\"edge\",\"revision\":" + revision + "}";
        mvc.perform(post(API + "/entries/remove")
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(removal)).andExpect(status().isConflict());
        mvc.perform(put(API + "/entries")
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(write("edge", "new.example.org", revision))).andExpect(status().isConflict());
        mvc.perform(put(API)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"id\":\"@official\"}")).andExpect(status().isOk());
        mvc.perform(post(API + "/entries/remove")
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(removal)).andExpect(status().isOk());
        assertTrue(catalog.options().managed().isEmpty());
        assertEquals("hub.docker.com", catalog.origin());
        save("edge", HOST, 0);
        mvc.perform(put(API)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(probe)).andExpect(status().isConflict());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void staleAndConcurrentEditsCannotActivateAnotherEndpoint() throws Exception {
        long previous = save("test2", HOST, 0);
        long next = save("test2", "second.example.org", previous);
        mvc.perform(put(API + "/entries")
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(write("test2", HOST, previous))).andExpect(status().isConflict());
        when(registry.checkPublic(eq("second.example.org"),
                eq("cdn.example.org"),
                eq("python"),
                eq("linux/arm64"),
                anyList(),
                eq(Proxy.NO_PROXY),
                eq(true))).thenAnswer(i -> {
            save("test2", "third.example.org", next);
            return new RegistryIndex.Result(true, true, true, true, null, null);
        });
        assertThrows(BuildException.class, () ->
            catalog.probe(new MirrorCatalog.Probe("test2", "python", "linux/arm64", next),
                images,
                "operator"));
        assertEquals("legacy.example.org", catalog.origin());
        assertEquals("third.example.org",
            catalog.options().mirrors().get("test2"));
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void rejectsUntrustedInputsAndReservedNames() throws Exception {
        for (String host : List.of("127.0.0.1",
            "machine.local",
            "user@repo.example.org",
            "repo.example.org:443",
            "repo.example.org/path",
            "a..example.org",
            "repo.example.org?k=v",
            "hub.docker.com")) {
            mvc.perform(put(API + "/entries")
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(write("direct", host, 0))).andExpect(status().is4xxClientError());
        }
        mvc.perform(put(API + "/entries")
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(write("edge", HOST, 0).replace("cdn.example.org",
                        "localhost"))).andExpect(status().isBadRequest());
        mvc.perform(put(API + "/entries")
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(write("old", HOST, 0))).andExpect(status().isConflict());
        mvc.perform(put(API + "/entries")
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(write("@official", HOST, 0))).andExpect(status().isBadRequest());
        mvc.perform(put(API + "/entries")
                .contentType(MediaType.APPLICATION_JSON)
                .content(write("edge", HOST, 0))).andExpect(status().isForbidden());
        assertTrue(catalog.options().managed().isEmpty());
    }
}
