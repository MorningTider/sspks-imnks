package com.morningtider.spk.platform.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.build.component.WorkerRoutePolicy;
import com.morningtider.spk.build.dto.BuildEnvironmentPlan;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.dto.BuildScriptDto;
import com.morningtider.spk.build.entity.BuildTaskDo;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.toolchain.MirrorCatalog;
import com.morningtider.spk.platform.dto.ResourceFetchSettings;
import com.morningtider.spk.platform.dto.ServicePolicy;
import com.morningtider.spk.platform.service.NetworkCatalogService;
import java.net.Proxy;
import java.net.URI;
import java.util.List;
import java.util.Set;
import javax.net.ssl.SSLException;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** 出口不能由请求提供地址，检测信息和执行租约只携带标识。 */
class NetworkRoutesTest {

    @Test
    void dependencyProbeUsesTheSelectedOriginAndNeverOverwritesGeneralDiagnostics() {
        NetworkRoutes routes = new NetworkRoutes() {
            @Override
            int connect(URI uri,
                Proxy proxy,
                boolean managed,
                int timeoutMillis) {
                assertEquals(17000, timeoutMillis);
                assertEquals("https://repo.example:8443/archive/v1",
                    uri.toString());
                assertEquals(Proxy.Type.HTTP, proxy.type());
                assertFalse(managed);
                return 401;
            }
        };
        ReflectionTestUtils.setField(routes, "proxies", registered(""));
        NetworkRoutes.Check check = routes.probeDependency(URI.create("https://repo.example:8443/archive/v1"),
            "gateway",
            false,
            17);
        assertEquals(401, check.status());
        assertEquals("可达，需核对授权", check.result());
        assertEquals(1, check.attempts());
        assertEquals("repo.example:8443", check.target());
    }

    private DeploymentProxies registered(String mirrors) {
        DeploymentProxies proxies = new DeploymentProxies();
        ReflectionTestUtils.setField(proxies,
            "entries",
            "gateway=http://egress.example:8080");
        ReflectionTestUtils.setField(proxies, "mirrorEntries", mirrors);
        proxies.load();
        return proxies;
    }

    @Test
    void githubInheritedProxyIsUsedOnceAndRevokedGatewaysAlwaysBlock() {
        DeploymentProxies proxies = registered("");
        Proxy inherited = proxies.resolve("gateway", null);
        ServicePolicy policy = mock(ServicePolicy.class);
        when(policy.githubFallbackProxies()).thenReturn(List.of("gateway"));
        assertEquals(List.of(inherited),
            proxies.githubRoutes(policy, inherited));
        when(policy.githubFallbackProxies()).thenReturn(List.of("gateway", "revoked"));
        assertThrows(BuildException.class, () ->
            proxies.githubRoutes(policy, inherited));
        when(policy.githubFallbackProxies()).thenReturn(List.of("@direct"));
        assertThrows(BuildException.class, () ->
            proxies.githubRoutes(policy, inherited));
    }

    private MirrorCatalog.Endpoint endpoint(String host, boolean managed) {
        return new MirrorCatalog.Endpoint(host, null, managed ? 1 : 0);
    }

    @Test
    void publicCatalogProbeRejectsProxyAndPrivateDestination() {
        NetworkRoutes routes = new NetworkRoutes();
        MirrorCatalog catalog = mock(MirrorCatalog.class);
        when(catalog.current()).thenReturn(endpoint("localhost", true));
        ReflectionTestUtils.setField(routes, "catalog", catalog);
        ReflectionTestUtils.setField(routes, "proxies", registered(""));
        BuildException proxy = assertThrows(BuildException.class, () ->
            routes.probe(new NetworkRoutes.Test(NetworkRoutes.Kind.toolchain, "gateway")));
        assertEquals(BuildErrorCode.TOOLCHAIN_PUBLIC_DIRECT.getCode(),
            proxy.getErrorCode());
        BuildException direct = assertThrows(BuildException.class, () ->
            routes.probe(new NetworkRoutes.Test(NetworkRoutes.Kind.toolchain, "@direct")));
        assertEquals(BuildErrorCode.TOOLCHAIN_PUBLIC_ADDRESS.getCode(),
            direct.getErrorCode());
        assertTrue(routes.recent().isEmpty());
    }

    @Test
    void routesOnlyUseDeploymentEndpointsAndRetryTransientErrors() {
        DeploymentProxies proxies = registered("mirror=https://mirror.example");
        NetworkRoutes routes = new NetworkRoutes() {
            int calls;

            @Override
            int connect(URI uri,
                Proxy proxy,
                boolean managed,
                int timeoutMillis) throws SSLException {
                assertFalse(managed);
                assertEquals("https", uri.getScheme());
                return switch (uri.getHost()) {
                    case "hub.docker.com" -> {
                        assertSame(proxies.resolve("gateway", null), proxy);
                        yield ++calls == 1 ? 503 : 200;
                    }
                    case "mirror.example" -> {
                        assertSame(Proxy.NO_PROXY, proxy);
                        assertEquals("/v2/", uri.getPath());
                        yield 401;
                    }
                    case "api.github.com" -> {
                        assertSame(Proxy.NO_PROXY, proxy);
                        throw new SSLException("secret");
                    }
                    default -> throw new AssertionError(uri);
                };
            }
        };
        ReflectionTestUtils.setField(routes, "proxies", proxies);
        MirrorCatalog catalog = mock(MirrorCatalog.class);
        when(catalog.current()).thenReturn(endpoint("hub.docker.com", false));
        ReflectionTestUtils.setField(routes, "catalog", catalog);
        NetworkRoutes.Check check = routes.probe(new NetworkRoutes.Test(NetworkRoutes.Kind.toolchain, "gateway"));
        assertEquals(2, check.attempts());
        assertEquals(200, check.status());
        assertFalse(check.toString().contains("egress.example"));
        assertEquals(401,
            routes
                .probe(new NetworkRoutes.Test(NetworkRoutes.Kind.docker, "mirror"))
                .status());
        NetworkRoutes.Check invalid = routes.probe(new NetworkRoutes.Test(NetworkRoutes.Kind.github, "@direct"));
        assertEquals(1, invalid.attempts());
        assertFalse(invalid.toString().contains("secret"));
        assertEquals(3, routes.recent().size());
        NetworkCatalogService catalogs = mock(NetworkCatalogService.class);
        ReflectionTestUtils.setField(proxies, "catalogs", catalogs);
        when(catalogs.digest()).thenReturn("a".repeat(64));
        assertTrue(routes.recent().isEmpty());
        assertThrows(BuildException.class, () ->
            routes.probe(new NetworkRoutes.Test(NetworkRoutes.Kind.git,
                    "https://evil.example")));
        assertThrows(BuildException.class, () ->
            routes.probe(new NetworkRoutes.Test(NetworkRoutes.Kind.docker, "gateway")));
        assertThrows(BuildException.class, () ->
            registered("mirror=https://guest:secret@mirror.example"));
        assertThrows(BuildException.class, () ->
            registered("mirror=https://127.0.0.1"));
        assertThrows(BuildException.class, () ->
            registered("mirror=https://one.example,mirror=https://two.example"));
    }

    @Test
    void checksTheSelectedVersionDirectoryAndHidesPreviousOriginResult() {
        NetworkRoutes routes = new NetworkRoutes() {
            @Override
            int connect(URI uri,
                Proxy proxy,
                boolean managed,
                int timeoutMillis) {
                assertFalse(managed);
                assertEquals("https://mirror.example/v2/library/golang/tags/list",
                    uri.toString());
                assertSame(Proxy.NO_PROXY, proxy);
                return 200;
            }
        };
        MirrorCatalog catalog = mock(MirrorCatalog.class);
        when(catalog.current()).thenReturn(endpoint("mirror.example", false));
        ReflectionTestUtils.setField(routes, "catalog", catalog);
        ReflectionTestUtils.setField(routes,
            "proxies",
            registered("edge=https://mirror.example"));
        NetworkRoutes.Check result = routes.probe(new NetworkRoutes.Test(NetworkRoutes.Kind.toolchain, "@direct"));
        assertEquals("mirror.example", result.target());
        assertEquals(1, routes.recent().size());
        when(catalog.current()).thenReturn(endpoint("hub.docker.com", false));
        assertTrue(routes.recent().isEmpty());
    }

    @Test
    void newLeasesCarryOnlyTheSelectedWorkerIds() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ResourceFetchSettings defaults = ResourceFetchSettings.defaults();
        WorkerRoutePolicy routes = new WorkerRoutePolicy();
        ReflectionTestUtils.setField(routes,
            "approved",
            registered("mirror=https://mirror.example"));
        String image = "docker.io/library/example@sha256:" + "a".repeat(64);
        assertSame(defaults,
            routes.forImage(defaults, ServicePolicy.defaults(), image));
        ObjectNode config = mapper.valueToTree(ServicePolicy.defaults());
        config.put("gitProxy", "gateway");
        config.put("dependencyProxy", "@direct");
        config.put("toolchainProxy", "catalog-only");
        config.put("imageMirror", "mirror");
        ServicePolicy policy = mapper.treeToValue(config, ServicePolicy.class);
        assertFalse(policy.usesDependencyProxy());
        BuildTaskDo task = new BuildTaskDo();
        task.setImage(image);
        task.setRepository("https://example.org/org/project");
        BuildScriptDto script = new BuildScriptDto(image,
            ".",
            "# sspks-https=file 10 sha256:pin https://files.example/file");
        String request = mapper.writeValueAsString(routes.forTask(defaults, policy, task, null, script, null, null));
        task.setImage("sha256:" + "b".repeat(64));
        assertEquals("mirror",
            routes
                .forTask(defaults,
                    policy,
                    task,
                    null,
                    null,
                    "archive",
                    null,
                    true)
                .network()
                .imageMirror());
        assertSame(defaults,
            routes.forTask(defaults,
                policy,
                task,
                null,
                null,
                "archive",
                null,
                false));
        assertSame(defaults,
            routes.forTask(defaults,
                policy,
                task,
                null,
                null,
                "archive",
                "package",
                true));
        assertFalse(request.contains("catalog-only"));
        assertTrue(request.contains("gateway"));
        assertEquals(new ResourceFetchSettings.WorkerRoutes("gateway",
                null,
                "@direct",
                "mirror"),
            mapper.readValue(request, ResourceFetchSettings.class).network());
    }

    private BuildPipelineDto pipeline(String executor, String command) {
        BuildPipelineStageDto stage = new BuildPipelineStageDto("compile",
            "local",
            ".",
            command,
            "dist",
            executor,
            "build",
            List.of(),
            null);
        return new BuildPipelineDto("v1",
            "demo",
            "application",
            "local",
            ".",
            "dist",
            "",
            "",
            "reviewer",
            null,
            null,
            null,
            null,
            "build",
            20,
            List.of(stage),
            null,
            null,
            null);
    }

    @Test
    void pnpmIgnoresTheEntireDeclarationUnlessItIsBoundedAndExact() {
        assertEquals(Set.of("first", "second-1"),
            WorkerRoutePolicy.pnpmRevisions("first,first,second-1"));
        assertTrue(WorkerRoutePolicy.pnpmRevisions(null).isEmpty());
        for (String invalid : List.of("",
            "a,",
            "a,*",
            "a,../b",
            "a," + "b".repeat(65),
            "abcdefghijklmnopqrstuvwxyzABCDEFG".replaceAll("(.)", "$1,") +
                "tail")) {
            assertTrue(WorkerRoutePolicy.pnpmRevisions(invalid).isEmpty());
        }
    }

    @Test
    void pnpmRequiresMatchingApprovedBuildkitInputsAndOnlyExposesTheRouteId() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode config = mapper.valueToTree(ServicePolicy.defaults());
        config.put("dependencyProxy", "gateway");
        ServicePolicy policy = mapper.treeToValue(config, ServicePolicy.class);
        WorkerRoutePolicy routes = new WorkerRoutePolicy();
        ReflectionTestUtils.setField(routes, "approved", registered(""));
        BuildTaskDo task = new BuildTaskDo();
        task.setSource("BRANCH");
        BuildEnvironmentPlan plan = new BuildEnvironmentPlan(1,
            true,
            "local",
            List.of(),
            false);
        ObjectNode draft = mapper.valueToTree(pipeline("buildkit-shell", "echo build"));
        ObjectNode stage = (ObjectNode) draft.path("stages").get(0);
        stage.put("autoToolchain", "buildkit");
        stage.put("toolchainLock", "linux/amd64;bash=5;docker=28;buildx=0.21");
        BuildPipelineDto revision = mapper.treeToValue(draft,
            BuildPipelineDto.class);
        boolean prepare = WorkerRoutePolicy.buildkitPnpm(task,
            revision,
            plan,
            null);
        assertTrue(prepare);
        ResourceFetchSettings defaults = ResourceFetchSettings.defaults();
        ResourceFetchSettings fetch = routes.forTask(defaults,
            policy,
            task,
            revision,
            null,
            null,
            null,
            true,
            prepare);
        assertEquals("gateway", fetch.network().dependency());
        assertFalse(mapper.writeValueAsString(fetch).contains("egress.example"));
        assertSame(defaults,
            routes.forTask(defaults,
                policy,
                task,
                revision,
                null,
                null,
                null,
                true,
                false));

        assertFalse(WorkerRoutePolicy.buildkitPnpm(task, revision, plan, "application"));
        assertFalse(WorkerRoutePolicy.buildkitPnpm(task,
                revision,
                BuildEnvironmentPlan.disabled(),
                null));
        assertFalse(WorkerRoutePolicy.buildkitPnpm(task,
                revision,
                new BuildEnvironmentPlan(2, true, "other", List.of(), false),
                null));
        task.setReplay(true);
        assertFalse(WorkerRoutePolicy.buildkitPnpm(task, revision, plan, null));
        task.setReplay(false);
        task.setSource("WORKSPACE");
        assertFalse(WorkerRoutePolicy.buildkitPnpm(task, revision, plan, null));
        task.setSource("TAG");
        ObjectNode archived = draft.deepCopy();
        ObjectNode step = (ObjectNode) archived.path("stages").get(0);
        step.put("dependencyArchiveSha256", "a".repeat(64));
        BuildPipelineDto pinned = mapper.treeToValue(archived,
            BuildPipelineDto.class);
        assertTrue(WorkerRoutePolicy.buildkitPnpm(task, pinned, plan, null));
        assertFalse(WorkerRoutePolicy.buildkitPnpm(task, pinned, plan, "application"));
        assertFalse(WorkerRoutePolicy.buildkitPnpm(task,
                pinned,
                BuildEnvironmentPlan.disabled(),
                null));
        step.put("dependencyInput", "runtime-archive");
        assertFalse(WorkerRoutePolicy.buildkitPnpm(task,
                mapper.treeToValue(archived, BuildPipelineDto.class),
                plan,
                null));
        for (String key : List.of("dependencyArchiveSha256",
            "dependencyInput")) {
            ObjectNode copy = draft.deepCopy();
            ((ObjectNode) copy.path("stages").get(0)).put(key, "bound");
            assertFalse(WorkerRoutePolicy.buildkitPnpm(task,
                    mapper.treeToValue(copy, BuildPipelineDto.class),
                    plan,
                    null));
        }
        for (String key : List.of("autoToolchain",
            "toolchainLock",
            "executor")) {
            ObjectNode copy = draft.deepCopy();
            ((ObjectNode) copy.path("stages").get(0)).remove(key);
            assertFalse(WorkerRoutePolicy.buildkitPnpm(task,
                    mapper.treeToValue(copy, BuildPipelineDto.class),
                    plan,
                    null));
        }
        draft.remove("approvedBy");
        assertFalse(WorkerRoutePolicy.buildkitPnpm(task,
                mapper.treeToValue(draft, BuildPipelineDto.class),
                plan,
                null));
    }

    @Test
    void onlyApprovedBuildkitWheelHeadersCanRequestTheDependencyProxy() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode config = mapper.valueToTree(ServicePolicy.defaults());
        config.put("dependencyProxy", "gateway");
        ServicePolicy policy = mapper.treeToValue(config, ServicePolicy.class);
        config.put("dependencyProxy", "revoked");
        ServicePolicy revoked = mapper.treeToValue(config, ServicePolicy.class);
        WorkerRoutePolicy routes = new WorkerRoutePolicy();
        ReflectionTestUtils.setField(routes, "approved", registered(""));
        ResourceFetchSettings defaults = ResourceFetchSettings.defaults();
        BuildTaskDo task = new BuildTaskDo();
        task.setSource("WORKSPACE");
        String declaration =
            "# spk:python-wheels 3.12 demo==2.0 extra==1.2.post1";
        for (String prefix : List.of("", "# sspks-cache=project\n")) {
            BuildPipelineDto wheels = pipeline("buildkit-shell",
                prefix + declaration + "\nmake");
            assertEquals("gateway",
                routes
                    .forTask(defaults, policy, task, wheels, null, null, null)
                    .network()
                    .dependency());
            assertThrows(BuildException.class, () ->
                routes.forTask(defaults,
                    revoked,
                    task,
                    wheels,
                    null,
                    null,
                    null));
            assertSame(defaults,
                routes.forTask(defaults,
                    revoked,
                    task,
                    wheels,
                    null,
                    null,
                    "pack"));
        }
        for (String ignored : List.of("echo '" + declaration + "'",
            "# unrelated\n" + declaration,
            "cat <<EOF\n" + declaration + "\nEOF",
            declaration + "\n" + declaration,
            "# spk:python-wheels 3.12 unpinned",
            "# spk:python-wheels-invalid 3.12 demo==1.0")) {
            assertSame(defaults,
                routes.forTask(defaults,
                    revoked,
                    task,
                    pipeline("buildkit-shell", ignored),
                    null,
                    null,
                    null));
        }
        assertSame(defaults,
            routes.forTask(defaults,
                revoked,
                task,
                pipeline("shell", declaration),
                null,
                null,
                null));
        assertSame(defaults,
            routes.forTask(defaults,
                revoked,
                task,
                null,
                new BuildScriptDto("local", ".", declaration),
                null,
                null));
        task.setReplay(true);
        assertSame(defaults,
            routes.forTask(defaults,
                revoked,
                task,
                pipeline("buildkit-shell", declaration),
                null,
                null,
                null));
    }

    @Test
    void revokedIdsBlockOnlyLeasesUsingThatTransport() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode config = mapper.valueToTree(ServicePolicy.defaults());
        config.put("gitProxy", "removed");
        config.put("githubProxy", "removed");
        config.put("dependencyProxy", "removed");
        config.put("imageMirror", "removed");
        ServicePolicy policy = mapper.treeToValue(config, ServicePolicy.class);
        ResourceFetchSettings defaults = ResourceFetchSettings.defaults();
        WorkerRoutePolicy routes = new WorkerRoutePolicy();
        ReflectionTestUtils.setField(routes, "approved", registered(""));
        String image = "docker.io/library/example@sha256:" + "a".repeat(64);
        String local = "sha256:" + "b".repeat(64);
        assertSame(defaults, routes.forImage(defaults, policy, local));
        BuildException failure = assertThrows(BuildException.class, () ->
            routes.forImage(defaults, policy, image));
        assertEquals("0040105", failure.getErrorCode());
        BuildTaskDo task = new BuildTaskDo();
        task.setImage(local);
        task.setRepository("https://example.org/org/project");
        assertThrows(BuildException.class, () ->
            routes.forTask(defaults, policy, task, null, null, null, null));
        assertSame(defaults,
            routes.forTask(defaults, policy, task, null, null, "archive", null));
        task.setSource("WORKSPACE");
        assertSame(defaults,
            routes.forTask(defaults, policy, task, null, null, null, null));
        for (String type : new String[] { "https", "release" }) {
            BuildScriptDto script = new BuildScriptDto(local,
                ".",
                "# sspks-" + type + "=file");
            assertThrows(BuildException.class, () ->
                routes.forTask(defaults, policy, task, null, script, null, null));
        }
        ResourceFetchSettings prior = defaults.routed(new ResourceFetchSettings.WorkerRoutes(null, null, null, "removed"));
        assertThrows(BuildException.class, () -> routes.checked(prior));
    }
}
