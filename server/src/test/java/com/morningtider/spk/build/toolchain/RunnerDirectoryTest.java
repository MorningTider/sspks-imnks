package com.morningtider.spk.build.toolchain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import com.morningtider.spk.build.dto.BuildEnvironmentPlan.Release;
import com.morningtider.spk.build.toolchain.TrustedToolImages.Access;
import com.morningtider.spk.build.toolchain.TrustedToolImages.Candidate;
import com.morningtider.spk.platform.dto.OperationsPolicy;
import java.net.Proxy;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** 项目候选只包含可信仓库的稳定版本和匹配架构的摘要。 */
class RunnerDirectoryTest {

    private static final String DIGEST = "@sha256:" + "2".repeat(64);
    private static final String PYTHON = "docker.io/library/python" + DIGEST;

    @Test
    void deduplicatesAndOrdersStableSeriesWithMatchingRestrictions() {
        Candidate old = new Candidate(PYTHON,
            "3.12.1",
            Map.of("python", "3.12.1"));
        Candidate current = new Candidate(PYTHON,
            "3.13.2",
            Map.of("python", "3.13.2"));
        Candidate bad = new Candidate("docker.io/other/python" + DIGEST,
            "3.13.7",
            Map.of("python", "3.13.7"));
        List<Candidate> rows = List.of(old, current, bad, current);
        assertEquals(List.of("3.13.2", "3.12.1"),
            RunnerDirectory.select("python", "*", rows)
                .stream()
                .map(Release::version)
                .toList());
        assertEquals(List.of("3.12.1"),
            RunnerDirectory.select("python", "<3.13", rows)
                .stream()
                .map(Release::version)
                .toList());
        assertTrue(RunnerDirectory.select("python", "3.14", rows).isEmpty());
    }

    @Test
    void capturesJdkFromDualToolImage() {
        Candidate java = new Candidate("docker.io/library/maven" + DIGEST,
            "3.9.9-eclipse-temurin-21",
            Map.of("maven", "3.9.9", "jdk", "21"));
        assertEquals(List.of("jdk", "maven"),
            RunnerDirectory.select("maven", "*", List.of(java))
                .stream()
                .map(Release::tool)
                .sorted()
                .toList());
    }

    @Test
    void failingRepositoryDoesNotSuppressPythonAndRouteChangesInvalidateFrozenEntries() {
        var catalog = mock(ToolchainCatalog.class);
        var rules = mock(LanguageRules.class);
        var cache = mock(ToolchainCache.class);
        var images = spy(new TrustedToolImages());
        var directory = new RunnerDirectory();
        for (var entry : Map.of("catalog",
            catalog,
            "rules",
            rules,
            "cache",
            cache,
            "images",
            images).entrySet()) {
            ReflectionTestUtils.setField(directory,
                entry.getKey(),
                entry.getValue());
        }
        when(rules.current()).thenReturn(Map.of());
        when(catalog.automaticTemplates(Map.of())).thenReturn(List.of("cargo", "python"));
        when(cache.policy()).thenReturn(new OperationsPolicy(15, 0, true, true, 1L, 1L, 5000L, 5000L));
        Access first = new Access("mirror.example", "direct", Proxy.NO_PROXY);
        doReturn(first).when(images).access(anyString());
        doThrow(new IllegalStateException("remote detail"))
            .when(images)
            .releases(eq("cargo"), anyString(), anyList(), eq(true));
        doReturn(List.of(new Candidate(PYTHON, "3.13.2", Map.of("python", "3.13.2"))))
            .when(images)
            .releases(eq("python"), anyString(), anyList(), eq(true));
        try {
            directory.synchronize(true);
            var status = directory.status();
            assertEquals(1, status.failures());
            assertEquals("SYNC_FAILED", status.sources().getFirst().failure());
            assertEquals(List.of("python 3.13.2"),
                status.sources().getLast().versions().get("linux/amd64"));
            var frozen = directory.freeze("linux/amd64");
            assertEquals(1, frozen.rows().size());
            assertTrue(directory.current(frozen.scope()));
            doReturn(new Access("second.example", "direct", Proxy.NO_PROXY))
                .when(images)
                .access(anyString());
            assertTrue(directory.freeze("linux/amd64").rows().isEmpty());
            assertTrue(!directory.current(frozen.scope()));
        } finally {
            directory.close();
        }
    }
}
