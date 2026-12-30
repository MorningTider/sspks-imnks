package com.morningtider.spk.build.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.platform.component.DeploymentProxies;
import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.dto.NetworkCatalog;
import com.morningtider.spk.platform.dto.NetworkCatalog.Mirror;
import com.morningtider.spk.platform.dto.ServicePolicy;
import com.morningtider.spk.platform.service.NetworkCatalogService;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** 镜像站故障切换是单跳显式授权，仓库名单不隐含站点绑定。 */
class ImageMirrorRoutesTest {

    private static final String ALLOWED =
        "docker.io,one.example,two.example,private.example";
    private static final String PAIRED = "a=b,b=a";

    private ImageMirrorRoutes routes(String pairs,
        String allowed,
        String selected) {
        DeploymentProxies approved = new DeploymentProxies();
        ReflectionTestUtils.setField(approved, "entries", "");
        ReflectionTestUtils.setField(approved,
            "mirrorEntries",
            "a=https://one.example,b=https://two.example");
        ReflectionTestUtils.setField(approved, "mirrorFallbacks", pairs);
        ReflectionTestUtils.setField(approved, "registries", allowed);
        approved.load();
        PlatformSettingsService settings = mock(PlatformSettingsService.class);
        AutomationSettings automation = mock(AutomationSettings.class);
        ServicePolicy policy = mock(ServicePolicy.class);
        when(settings.automation()).thenReturn(automation);
        when(automation.services()).thenReturn(policy);
        when(policy.imageMirror()).thenReturn(selected);
        ImageMirrorRoutes routes = new ImageMirrorRoutes();
        ReflectionTestUtils.setField(routes, "approved", approved);
        ReflectionTestUtils.setField(routes, "settings", settings);
        return routes;
    }

    @Test
    void selectsOnlyOneExplicitFallbackAndPreservesOtherNamespaces() {
        ImageMirrorRoutes routes = routes(PAIRED, ALLOWED, "a");
        List<String> order = List.of("one.example", "two.example");
        assertEquals(order, routes.hosts("docker.io", "library/alpine"));
        assertEquals(order.reversed(),
            routes.hosts("two.example", "acme/base"));
        assertEquals(order, routes.hosts("one.example", "library/python"));
        assertEquals(List.of("registry-1.docker.io"),
            routes.hosts("docker.io", "acme/base"));
        assertEquals(List.of("private.example"),
            routes.hosts("private.example", "acme/base"));
        assertEquals(3, routes.configured().size());
        assertThrows(BuildException.class, () ->
            routes.hosts("other.example", "library/python"));
    }

    @Test
    void usesManagedOrderAndFiltersUnauthorizedManualRegistries() {
        ImageMirrorRoutes routes = routes(PAIRED, ALLOWED, "a");
        DeploymentProxies approved =
            (DeploymentProxies) ReflectionTestUtils.getField(routes,
                "approved");
        NetworkCatalogService catalogs = mock(NetworkCatalogService.class);
        ReflectionTestUtils.setField(approved, "catalogs", catalogs);
        NetworkCatalog catalog = new NetworkCatalog(1,
            true,
            List.of("docker.io", "one.example", "three.example"),
            List.of(new Mirror("a", "one.example", null, null, List.of("b", "c")),
                new Mirror("b", "two.example", null, null, List.of("a")),
                new Mirror("c", "three.example", null, null, List.of())),
            List.of(new NetworkCatalog.Gateway("egress",
                    "http://proxy.example:9000")));
        when(catalogs.current()).thenReturn(catalog);
        assertEquals(List.of("one.example", "two.example", "three.example"),
            routes.hosts("docker.io", "library/python"));
        assertEquals(List.of("one.example", "three.example"),
            routes.hosts("one.example", "library/python"));
        assertThrows(BuildException.class, () ->
            routes.hosts("two.example", "library/python"));
        assertEquals(java.net.Proxy.Type.HTTP,
            approved.resolve("egress", null).type());
    }

    @Test
    void defaultsAndRevocationDoNotIntroduceANewRoute() {
        ImageMirrorRoutes old = routes("", ALLOWED, "a");
        assertEquals(List.of("one.example"),
            old.hosts("docker.io", "library/alpine"));
        assertEquals(List.of(), old.configured());
        ImageMirrorRoutes limited = routes(PAIRED,
            "docker.io,one.example",
            null);
        assertEquals(List.of("one.example"),
            limited.hosts("one.example", "library/python"));
        assertEquals(List.of("registry-1.docker.io"),
            limited.hosts("docker.io", "library/python"));
        assertEquals(List.of(), limited.configured());
        for (String invalid : List.of("a=a",
            "b=none",
            "a=b,a=b",
            "a=b=c",
            "unknown=a")) {
            assertThrows(BuildException.class, () ->
                routes(invalid, ALLOWED, "a"));
        }
    }
}
