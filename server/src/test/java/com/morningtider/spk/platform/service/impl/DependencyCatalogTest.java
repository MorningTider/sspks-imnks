package com.morningtider.spk.platform.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.platform.dto.DependencyCatalog;
import com.morningtider.spk.platform.dto.DependencySources;
import com.morningtider.spk.platform.dto.DependencySources.Group;
import com.morningtider.spk.platform.dto.DependencySources.Route;
import com.morningtider.spk.platform.exception.ResourceFetchException;
import com.morningtider.spk.platform.service.DependencySourcesService;
import jakarta.annotation.Resource;
import java.net.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 管理员目录、下载策略和 Worker 私有副本共享同一次修订校验。
 */
@SpringBootTest(properties = {
        "platform.admin-password=test-sources",
        "platform.repository-base-url=https://repository.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "SPK_APPROVED_PROXIES=edge=http://localhost:8123",
        "SPK_DEPENDENCY_REPOSITORIES=[{\"id\":\"team\",\"ecosystem\":\"npm\",\"kind\":\"PRIVATE\",\"base\":\"https://private.example/team\",\"credential\":true}]",
    })
@AutoConfigureMockMvc
@WithMockUser(roles = "ADMIN")
class DependencyCatalogTest {

    private static final String API =
        "/api/admin/platform/settings/dependency-sources";
    private static final String CATALOG = API + "/catalog";

    @TempDir
    static Path home;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry values) {
        values.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + home.resolve("sources.db"));
        values.add("platform.storage", () ->
            home.resolve("packages").toString());
        values.add("SPK_NETWORK_CATALOG_DIR", () ->
            home.resolve("private").toString());
    }

    @Resource
    private DependencySourcesService sources;

    @Resource
    private DependencyCatalogs catalogs;

    @Resource
    private NetworkCatalogFiles files;

    @Resource
    private MockMvc mvc;

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private ObjectMapper json;

    @BeforeEach
    void clear() {
        jdbc.update("UPDATE spk_dependency_catalog SET revision=0,digest='',content='' WHERE id=1");
        jdbc.update("UPDATE spk_dependency_sources SET revision=0,catalog='',groups_json='[]' WHERE id=1");
    }

    private ObjectNode current() throws Exception {
        byte[] bytes = mvc
            .perform(get(CATALOG))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
        return (ObjectNode) json.readTree(bytes).path("data");
    }

    private ResultActions save(ObjectNode input) throws Exception {
        return mvc.perform(put(CATALOG)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(input)));
    }

    private ObjectNode add(ObjectNode input,
        String id,
        String ecosystem,
        String base) {
        return ((ArrayNode) input.path("repositories"))
            .addObject()
            .put("id", id)
            .put("base", base)
            .put("ecosystem", ecosystem)
            .put("kind", "DOMESTIC")
            .put("credential", false)
            .put("builtin", false)
            .put("enabled", true);
    }

    private ObjectNode entry(ObjectNode input, String id) {
        for (JsonNode item : input.path("repositories")) {
            if (id.equals(item.path("id").asText())) return (ObjectNode) item;
        }
        throw new AssertionError("missing repository");
    }

    @Test
    @WithMockUser(roles = "USER")
    void requiresAdministrator() throws Exception {
        mvc.perform(get(CATALOG)).andExpect(status().isForbidden());
        mvc.perform(get(API + "/timeouts/composer")).andExpect(status().isForbidden());
        mvc.perform(get(API + "/verifications/other")).andExpect(status().isForbidden());
        save(json.createObjectNode()).andExpect(status().isForbidden());
    }

    @Test
    void staleJobCannotBeReadAsAPassingCheckForANewCatalog() throws Exception {
        ObjectNode before = current();
        ObjectNode request = json
            .createObjectNode()
            .put("catalog", before.path("catalog").asText())
            .put("ecosystem", "npm")
            .put("source", "team")
            .put("proxy", "@direct");
        String api = API + "/verifications";
        byte[] response = mvc
            .perform(post(api)
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsBytes(request)))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
        String id = json.readTree(response).at("/data/id").asText();
        mvc.perform(get(api + "/" + id)).andExpect(status().isOk());
        save(before).andExpect(status().isOk());
        mvc.perform(get(api + "/" + id)).andExpect(status().isConflict());
    }

    @Test
    void validatesCatalogBeforeActivatingRoutesAndPreservesExistingLeases() throws Exception {
        ObjectNode first = current();
        String original = first.path("catalog").asText();
        assertTrue(first.path("managed").asBoolean());
        assertTrue(entry(first, "team").path("builtin").asBoolean());
        assertTrue(entry(first, "tool-npm-cn").path("builtin").asBoolean());
        Group initial = new Group("npm", List.of(new Route("team", "edge")));
        sources.save(new DependencySources(0, original, List.of(initial)),
            "admin");
        assertTrue(sources.compatible(original, false));
        assertFalse(json
                .writeValueAsString(sources.snapshot())
                .contains("managedCatalog"));
        entry(first, "go-cn").put("enabled", false);
        add(first, "py", "python", "https://files.example.org/region");
        add(first, "query", "tool-npm", "https://query.example.org");
        save(first)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.revision").value(1));
        save(first).andExpect(status().isConflict());
        String active = sources.read().catalog();
        assertFalse(sources.read().requiresReview());
        assertEquals(1, sources.read().revision());
        assertFalse(sources
                .read()
                .repositories()
                .stream()
                .anyMatch(item -> "go-cn".equals(item.id())));
        assertFalse(sources.compatible(original, false));
        assertTrue(sources.compatible(original, true));
        assertFalse(sources.compatible(active, true));
        assertEquals("https://goproxy.cn",
            sources
                .verificationSource(active, "go", new Route("go-cn", "@direct"))
                .base());
        assertEquals("https://repo.maven.apache.org/maven2",
            sources
                .verificationSource(active,
                    "maven",
                    new Route("@official", "@inherit"))
                .base());
        Group python = new Group("python",
            List.of(new Route("py", "edge"), new Route("@official", "@direct")));
        Group tools = new Group("tool-npm",
            List.of(new Route("query", "@inherit")));
        sources.save(new DependencySources(1, active, List.of(python, tools)),
            "admin");
        assertEquals("https://query.example.org",
            sources.metadata("pnpm", "direct", Proxy.NO_PROXY).getFirst().base());
        DependencySources lease = sources.snapshot();
        assertEquals(List.of(python), lease.groups());
        assertEquals(original, lease.catalog());
        assertEquals(active, lease.managedCatalog());
        assertFalse(json.writeValueAsString(lease).contains("example.org"));
        Path file = home.resolve("private").resolve(active + ".json");
        byte[] bytes = Files.readAllBytes(file);
        assertEquals(original, json.readTree(bytes).path("catalog").asText());
        assertEquals(active,
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
        assertEquals("rw-------",
            PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        Files.delete(file);
        catalogs.restore();
        assertTrue(Files.exists(file));

        ObjectNode editing = current();
        entry(editing, "py").put("enabled", false);
        save(editing)
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0090195"));
        entry(editing, "py")
            .put("enabled", true)
            .put("base", "https://new.example.org");
        save(editing).andExpect(status().isConflict());
        ObjectNode deleting = current();
        ((ArrayNode) deleting.path("repositories")).remove(deleting.path("repositories").size() - 1);
        save(deleting).andExpect(status().isConflict());
        sources.save(new DependencySources(2, active, List.of()), "admin");
        save(editing).andExpect(status().isOk());
        ObjectNode refreshed = current();
        entry(refreshed, "go-cn").put("enabled", true);
        ((ArrayNode) refreshed.path("repositories")).remove(refreshed.path("repositories").size() - 1);
        save(refreshed).andExpect(status().isOk());
        assertTrue(sources
                .read()
                .repositories()
                .stream()
                .anyMatch(item -> "go-cn".equals(item.id())));
        assertTrue(Files.exists(file));
        assertNull(sources.snapshot());
    }

    @Test
    void deploymentChangeRequiresFreshCatalogAndExplicitRouteReview() throws Exception {
        String original = catalogs.fingerprint();
        DependencyCatalog first = sources.saveCatalog(sources.catalog(),
            "admin");
        Group group = new Group("npm",
            List.of(new Route("npm-cn", "@inherit")));
        sources.save(new DependencySources(0, first.catalog(), List.of(group)),
            "admin");
        ObjectNode old = current();
        try {
            ReflectionTestUtils.setField(catalogs,
                "fingerprint",
                "1".repeat(64));
            assertTrue(sources.read().requiresReview());
            save(old).andExpect(status().isConflict());
            save(current()).andExpect(status().isOk());
            assertTrue(sources.read().requiresReview());
            sources.save(new DependencySources(1,
                    sources.read().catalog(),
                    List.of(group)),
                "admin");
            assertFalse(sources.read().requiresReview());
            assertEquals("1".repeat(64), sources.snapshot().catalog());
        } finally {
            ReflectionTestUtils.setField(catalogs, "fingerprint", original);
        }
    }

    @Test
    void malformedAddressesAndAlteredBuiltinRejected() throws Exception {
        ObjectNode original = current();
        for (String base : List.of("https://name:pass@repo.example",
            "http://insecure.example",
            "https://repo.example/../path",
            "https://repo.example?a=secret",
            "https://repo.example:99999",
            "https://registry.npmmirror.com")) {
            ObjectNode draft = original.deepCopy();
            add(draft, "extra", "npm", base);
            save(draft).andExpect(status().isBadRequest());
        }
        ObjectNode draft = original.deepCopy();
        entry(draft, "npm-cn").put("base", "https://different.example");
        save(draft).andExpect(status().isBadRequest());
        draft = original.deepCopy();
        ((ArrayNode) draft.path("repositories")).remove(0);
        save(draft).andExpect(status().isBadRequest());
        draft = original.deepCopy();
        add(draft, "extra", "tool-npm", "https://metadata.example")
            .put("kind", "PRIVATE")
            .put("credential", true);
        save(draft).andExpect(status().isBadRequest());
        assertEquals(original, current());
    }

    @Test
    void rejectsOldPermissionAndConcurrentWriters() throws Exception {
        DependencyCatalog current = sources.catalog();
        CountDownLatch start = new CountDownLatch(1);
        Callable<String> action = () -> {
            start.await();
            try {
                return String.valueOf(sources.saveCatalog(current, "admin").revision());
            } catch (ResourceFetchException conflict) {
                return conflict.getErrorCode();
            }
        };
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<String> first = pool.submit(action);
            Future<String> second = pool.submit(action);
            start.countDown();
            assertEquals(List.of("0090192", "1"),
                List.of(first.get(), second.get()).stream().sorted().toList());
        }
        assertEquals(1, sources.catalog().revision());
        mvc.perform(put(API)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(new DependencySources(0, current.catalog(), List.of())))).andExpect(status().isConflict());
        assertEquals(0, sources.read().revision());
    }

    @Test
    void rejectsUnsafeDirectoryAndRollsBackBothChanges(@TempDir Path dir) throws Exception {
        DependencyCatalog current = sources.saveCatalog(sources.catalog(),
            "admin");
        Group npm = new Group("npm", List.of(new Route("npm-cn", "@inherit")));
        sources.save(new DependencySources(0, current.catalog(), List.of(npm)),
            "admin");
        String normal = home.resolve("private").toString();
        Path link = Files.createSymbolicLink(dir.resolve("link"),
            home.resolve("private"));
        try {
            ReflectionTestUtils.setField(files, "directory", link.toString());
            save(current())
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.errorCode").value("0090196"));
            assertEquals(current, sources.catalog());
            assertEquals(current.catalog(),
                sources.snapshot().managedCatalog());
            assertEquals(1, sources.read().revision());
        } finally {
            ReflectionTestUtils.setField(files, "directory", normal);
        }
    }

    @Test
    void separatesNugetAndFileRoutesAndCountsTwoProjects() throws Exception {
        Group group = new Group("nuget-files",
            List.of(new Route("@official", "@inherit")));
        mvc.perform(put(API)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(new DependencySources(0,
                            sources.read().catalog(),
                            List.of(group)))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0090197"));
        ObjectNode draft = current();
        add(draft,
            "regional",
            "nuget-files",
            "https://mirrors.example.org/nuget/flat");
        add(draft,
            "private-team",
            "python",
            "https://private.example.org/python")
            .put("kind", "PRIVATE")
            .put("credential", true);
        save(draft).andExpect(status().isOk());
        List<Group> groups = List.of(new Group("nuget", List.of(new Route("@official", "@direct"))),
            new Group("nuget-files",
                List.of(new Route("regional", "edge"),
                    new Route("@official", "@direct"))),
            new Group("python", List.of(new Route("private-team", "@direct"))));
        sources.save(new DependencySources(0, sources.read().catalog(), groups),
            "admin");
        assertEquals(groups, sources.snapshot().groups());
        assertEquals("https://api.nuget.org/v3-flatcontainer",
            sources
                .verificationSource(sources.read().catalog(),
                    "nuget-files",
                    new Route("@official", "edge"))
                .base());
        String summary = """
        [dependency-summary] [{"origin":"api.nuget.org","source":"regional","proxy":"edge","requests":2,"successes":1,"transient":1,"bytes":123,"elapsedMillis":345,"cooling":false}]
        """;
        for (String name : List.of("nuget-app", "python-library")) {
            jdbc.update("INSERT INTO spk_build_attempt_logs(task_id,attempt_id,output) VALUES(?,'attempt','ok')",
                name);
            String value = name.equals("nuget-app")
                ? summary
                : summary
                      .replace("api.nuget.org", "files.pythonhosted.org")
                      .replace("regional", "private-team")
                      .replace("edge", "@direct");
            sources.recordTransfers(name, "attempt", value);
            sources.recordTransfers(name, "attempt", value);
        }
        assertEquals(2, sources.read().activity().size());
    }
}
