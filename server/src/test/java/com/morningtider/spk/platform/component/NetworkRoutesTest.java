package com.morningtider.spk.platform.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.build.component.WorkerRoutePolicy;
import com.morningtider.spk.build.dto.BuildScriptDto;
import com.morningtider.spk.build.entity.BuildTaskDo;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.platform.dto.ResourceFetchSettings;
import com.morningtider.spk.platform.dto.ServicePolicy;
import java.net.Proxy;
import java.net.URI;
import javax.net.ssl.SSLException;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** 出口不能由请求提供地址，检测信息和执行租约只携带标识。 */
class NetworkRoutesTest {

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
    void routesOnlyUseDeploymentEndpointsAndRetryTransientErrors() {
        DeploymentProxies proxies = registered("mirror=https://mirror.example");
        NetworkRoutes routes = new NetworkRoutes() {
            int calls;

            @Override
            int connect(URI uri, Proxy proxy) throws SSLException {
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
        assertFalse(request.contains("catalog-only"));
        assertTrue(request.contains("gateway"));
        assertEquals(new ResourceFetchSettings.WorkerRoutes("gateway",
                null,
                "@direct",
                "mirror"),
            mapper.readValue(request, ResourceFetchSettings.class).network());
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
