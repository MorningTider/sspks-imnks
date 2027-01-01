package com.morningtider.spk.platform.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.dto.DependencyDirectoryDto;
import com.morningtider.spk.platform.dto.DependencySources.Ecosystem;
import com.morningtider.spk.platform.dto.DependencySources.Group;
import com.morningtider.spk.platform.dto.DependencySources.Repository;
import com.morningtider.spk.platform.dto.DependencySources.Route;
import com.morningtider.spk.platform.dto.OperationsPolicy;
import com.morningtider.spk.platform.dto.ServicePolicy;
import com.morningtider.spk.platform.service.DependencySourcesService;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import java.io.IOException;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** 使用替代传输层覆盖已启用代理的启动巡检和授权变化，不访问外部网络。 */
class PlatformProxyMonitorTest {

    @Test
    void probesOnlyApprovedActiveDestinationsWithoutOverwritingManualResults() {
        List<URI> seen = new ArrayList<>();
        NetworkRoutes routes = new NetworkRoutes() {
            @Override
            int connect(URI uri,
                Proxy proxy,
                boolean managed,
                int timeout) throws IOException {
                assertEquals(Proxy.Type.HTTP, proxy.type());
                assertFalse(managed);
                seen.add(uri);
                if ("github.com".equals(uri.getHost()) && timeout == 2500) throw new SocketTimeoutException("internal-address");
                return 200;
            }
        };
        DeploymentProxies proxies = new DeploymentProxies();
        ReflectionTestUtils.setField(proxies,
            "entries",
            "approved=http://egress.example:8080");
        proxies.load();
        ReflectionTestUtils.setField(routes, "proxies", proxies);
        PlatformSettingsService settings = mock(PlatformSettingsService.class);
        AutomationSettings automation = mock(AutomationSettings.class);
        OperationsPolicy operations = mock(OperationsPolicy.class);
        ServicePolicy policy = mock(ServicePolicy.class);
        when(settings.automation()).thenReturn(automation);
        when(settings.operations()).thenReturn(operations);
        when(automation.services()).thenReturn(policy);
        when(policy.gitProxy()).thenReturn("approved");
        when(policy.githubProxy()).thenReturn("@direct");
        when(policy.toolchainProxy()).thenReturn("approved");
        when(policy.externalProxy()).thenReturn("revoked");
        DependencySourcesService sources = mock(DependencySourcesService.class);
        DependencyDirectoryDto approved = new DependencyDirectoryDto(3,
            "catalog",
            List.of(new Group("nuget",
                    List.of(new Route("@official", "approved"),
                        new Route("disabled", "approved"),
                        new Route("private", "approved"))),
                new Group("tool-pypi",
                    List.of(new Route("@official", "approved")))),
            List.of(new Ecosystem("nuget", "NuGet", "api.nuget.org", ""),
                new Ecosystem("tool-pypi", "PyPI", "pypi.org", "")),
            List.of(new Repository("private",
                    "nuget",
                    "PRIVATE",
                    "https://private.example",
                    true)),
            List.of("approved"),
            false,
            List.of(),
            List.of(new Repository("@official",
                    "nuget",
                    "OFFICIAL",
                    "https://registry.example/mirror",
                    false)));
        when(sources.read()).thenReturn(approved);
        PlatformProxyMonitor monitor = new PlatformProxyMonitor();
        ReflectionTestUtils.setField(monitor, "routes", routes);
        ReflectionTestUtils.setField(monitor, "settings", settings);
        ReflectionTestUtils.setField(monitor, "sources", sources);
        assertTrue(monitor.recent().isEmpty());
        routes.probe(new NetworkRoutes.Test(NetworkRoutes.Kind.git, "approved"));
        seen.clear();
        monitor.poll();
        assertEquals(List.of(URI.create("https://github.com/"),
                URI.create("https://registry.example/mirror/v3/index.json")),
            seen);
        assertEquals("连接或读取超时", monitor.recent().getFirst().result());
        assertEquals("可达", monitor.recent().getLast().result());
        assertEquals("可达", routes.recent().getFirst().result());
        assertFalse(monitor.recent().toString().contains("egress.example"));
        assertFalse(monitor.recent().toString().contains("internal-address"));
        monitor.poll();
        assertEquals(2, seen.size());
        when(policy.gitProxy()).thenReturn("@direct");
        assertEquals(1, monitor.recent().size());
        when(sources.read()).thenReturn(new DependencyDirectoryDto(3,
                "other",
                approved.groups(),
                approved.ecosystems(),
                approved.repositories(),
                List.of(),
                true,
                List.of(),
                approved.defaults()));
        assertTrue(monitor.recent().isEmpty());
        monitor.poll();
        assertEquals(2, seen.size());
        when(policy.githubFallbackProxies()).thenReturn(List.of("approved"));
        monitor.poll();
        assertEquals(URI.create("https://api.github.com/rate_limit"),
            seen.getLast());
        assertEquals("approved", monitor.recent().getFirst().selection());
        when(policy.githubFallbackProxies()).thenReturn(List.of());
        assertTrue(monitor.recent().isEmpty());
        monitor.stop();
    }
}
