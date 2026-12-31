package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.toolchain.LanguageRules;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto.BuildLocation;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto.Container;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** 只暴露固定输入中的路径与依赖名，不执行清单命令。 */
class BuildLocationTest {

    @Test
    void pythonWithUvLockDoesNotIncludeOldPipRequirements() {
        UpstreamAnalysisServiceImpl service = new UpstreamAnalysisServiceImpl();
        List<BuildLocation> result = service.buildLocations(new HttpsGitVersionLookup.BuildFiles(List.of("uv.lock",
                    "pyproject.toml",
                    "requirements.lock",
                    "requirements.txt"),
                Map.of("pyproject.toml",
                    "[project]\ndependencies=['from-uv>=1']",
                    "requirements.lock",
                    "stale==1.0",
                    "requirements.txt",
                    "old",
                    "app/requirements.txt",
                    "stale==1.0"),
                List.of("app/requirements.lock", "app/requirements.txt"),
                false));
        assertEquals(List.of("from-uv"), result.getFirst().dependencies());
        assertTrue(result.get(1).dependencies().isEmpty());
    }

    @Test
    void prioritizesPinnedPythonRequirementsAtRootAndInNestedProjects() {
        UpstreamAnalysisServiceImpl service = new UpstreamAnalysisServiceImpl();
        ReflectionTestUtils.setField(service,
            "objectMapper",
            new ObjectMapper());
        List<BuildLocation> result = service.buildLocations(new HttpsGitVersionLookup.BuildFiles(List.of("requirements.lock", "requirements.txt"),
                Map.of("requirements.lock",
                    "root==1.0.0",
                    "requirements.txt",
                    "old",
                    "api/requirements.lock",
                    "nested==2.0.0",
                    "api/requirements.txt",
                    "other"),
                List.of("api/requirements.lock", "api/requirements.txt"),
                false));
        assertEquals(List.of("root"), result.get(0).dependencies());
        assertEquals(List.of("nested"), result.get(1).dependencies());
    }

    @Test
    void matchesOnlyCompleteManagedMarkerSetsInsideOneDirectory() {
        LanguageRules rules = mock(LanguageRules.class);
        String template = "custom:crystal:long";
        when(rules.current()).thenReturn(Map.of(template,
                new LanguageRules.Rule(template,
                    true,
                    List.of(List.of("shard.yml", "shard.lock")),
                    "1.x",
                    "compiler"),
                "go",
                new LanguageRules.Rule("go", false, List.of(), "*", "")));
        UpstreamAnalysisServiceImpl service = new UpstreamAnalysisServiceImpl();
        ReflectionTestUtils.setField(service, "languageRules", rules);
        ReflectionTestUtils.setField(service,
            "objectMapper",
            new ObjectMapper());
        List<BuildLocation> found = service.buildLocations(new HttpsGitVersionLookup.BuildFiles(List.of("go.mod"),
                Map.of(".tool-versions", "crystal 1.7.3"),
                List.of(),
                false,
                Set.of("one/shard.yml", "two/shard.yml", "two/shard.lock")));
        assertEquals(1, found.size());
        assertEquals("two", found.getFirst().workDirectory());
        assertEquals(List.of(template), found.getFirst().templates());
        assertEquals("crystal", found.getFirst().tools().getFirst().tool());
        assertEquals("1.7.3", found.getFirst().tools().getFirst().constraint());
    }

    @Test
    void describesFinalStageAndIndependentComposeServicesWithoutValues() {
        String file = "deploy/compose.yml";
        List<String> issues = new ArrayList<>();
        List<Container> result = ContainerAnalysis.inspect(Map.of("Containerfile",
                """
                FROM node AS builder
                ENV SECRET=hidden
                EXPOSE 3123
                FROM scratch AS export
                FROM alpine
                ENV PORT=9000 KEY=hidden
                VOLUME ["/config", "/media"]
                EXPOSE 9000 9010/udp
                ENTRYPOINT ["/app/server", "--password=hidden"]
                """,
                file,
                """
                services:
                  app:
                    build: {context: ./api, dockerfile: Containerfile, target: prod}
                    ports: ["8080:80", {target: 443, published: 8443}]
                    environment: {TOKEN: hidden}
                    depends_on: [db]
                    volumes: ["data:/config"]
                  db:
                    image: postgres:18
                volumes: {data: {}}
                """),
            List.of("Containerfile"),
            List.of(file),
            issues);
        assertTrue(issues.isEmpty());
        assertEquals(3, result.size());
        assertEquals("export", result.getFirst().target());
        assertEquals(List.of("9000", "9010/udp"), result.getFirst().ports());
        assertEquals(List.of("PORT", "KEY"), result.getFirst().variables());
        assertEquals("/app/server", result.getFirst().executable());
        assertEquals("api", result.get(1).context());
        assertEquals("prod", result.get(1).target());
        assertEquals(List.of("8080:80", "8443:443"), result.get(1).ports());
        assertEquals(List.of("TOKEN"), result.get(1).variables());
        assertEquals(List.of("/config"), result.get(1).volumes());
        assertEquals(List.of("db"), result.get(1).dependencies());
        assertEquals("postgres:18", result.getLast().image());
        assertFalse(result.toString().contains("hidden"));
    }

    @Test
    void refusesUnsafeYamlAndReportsExternalBuilds() {
        for (String yaml : List.of("services: {app: {image: hidden, image: other}}",
            "services: {app: !!java.lang.String hidden}",
            "services: {app: &a {image: hidden}, db: *a}")) {
            List<String> issues = new ArrayList<>();
            assertTrue(ContainerAnalysis.inspect(Map.of("compose.yaml", yaml),
                    List.of(),
                    List.of("compose.yaml"),
                    issues).isEmpty());
            assertFalse(issues.isEmpty());
            assertFalse(issues.toString().contains("hidden"));
        }
        Container unsafe = ContainerAnalysis.inspect(Map.of("compose.yml",
                "services: {app: {build: ../api, privileged: true, volumes: ['/etc:/host']}}"),
            List.of(),
            List.of("compose.yml"),
            new ArrayList<>()).getFirst();
        assertTrue(unsafe.context().isEmpty());
        assertFalse(unsafe.checks().isEmpty());
    }

    @Test
    void onlyExplicitRuntimeFilesEnableProductionPackagingWithoutAnNpmLock() {
        UpstreamAnalysisServiceImpl service = new UpstreamAnalysisServiceImpl();
        ReflectionTestUtils.setField(service,
            "objectMapper",
            new ObjectMapper());
        String source = """
        {"name":"lib","version":"1.0.0","files":["lib/","index.js"],"dependencies":{"sample":"^1.0"}}
        """;
        Map<String, String> manifests = Map.of("package.json",
            source,
            "alt/package.json",
            source.replace("lib/", "src/"),
            "foreign/package.json",
            source,
            "other/package.json",
            source.replace("dependencies", "workspaces"),
            "scripts/package.json",
            source
                .replace("dependencies", "scripts")
                .replace("sample", "prepare"));
        List<BuildLocation> found = service.buildLocations(new HttpsGitVersionLookup.BuildFiles(List.of("package.json"),
                manifests,
                List.of("alt/package.json",
                    "foreign/package.json",
                    "foreign/bun.lock",
                    "other/package.json",
                    "scripts/package.json"),
                false));
        assertEquals(List.of("npm"), found.getFirst().templates());
        assertTrue(found.getFirst().checks().isEmpty());
        assertEquals("NODE_PACKAGE", found.get(1).packageMode());
        for (BuildLocation row : found.subList(2, 5)) {
            assertTrue(row.templates().isEmpty());
            assertFalse(row.checks().isEmpty());
        }
    }

    @Test
    void identifiesRuntimeWithoutCopyingPrivateCommandsIntoTheRecommendation() {
        UpstreamAnalysisServiceImpl service = new UpstreamAnalysisServiceImpl();
        ReflectionTestUtils.setField(service,
            "objectMapper",
            new ObjectMapper());
        Map<String, String> manifests = Map.of("package.json",
            """
            {"scripts":{"compile":"secret","start":"node build/main.js"},"files":["build/"]}
            """,
            "php/composer.json",
            """
            {"autoload":{"psr-4":{"Acme":"lib"}}}
            """,
            "bad/composer.json",
            """
            {"autoload":{"psr-4":{"Acme":"../lib"}}}
            """);
        List<BuildLocation> found = service.buildLocations(new HttpsGitVersionLookup.BuildFiles(List.of("package.json", "pnpm-lock.yaml"),
                manifests,
                List.of("php/composer.json", "bad/composer.json"),
                false));
        assertEquals("NODE_APP", found.getFirst().packageMode());
        assertTrue(found.getFirst().checks().isEmpty());
        assertFalse(found.toString().contains("secret"));
        assertEquals("PHP_LIBRARY", found.get(1).packageMode());
        assertEquals(List.of("lib"), found.get(1).outputs());
        assertFalse(found.getLast().checks().isEmpty());
    }

    @Test
    void alternateNodeScriptsAreOnlySafeManualHints() {
        UpstreamAnalysisServiceImpl service = new UpstreamAnalysisServiceImpl();
        ReflectionTestUtils.setField(service,
            "objectMapper",
            new ObjectMapper());
        Map<String, String> manifests = Map.of("package.json",
            """
            {"scripts":{"prepare":"hidden","compile":"echo hidden","build:prod":"echo hidden","build:private-name":"hidden","build:release":false}}
            """,
            "web/package.json",
            """
            {"scripts":{"build":" ","build:client":"secret","start":"secret","compile; hidden":"secret"}}
            """,
            "normal/package.json",
            """
            {"scripts":{"build":"hidden","compile":"hidden"}}
            """,
            "missing/package.json",
            """
            {"scripts":{"deploy":"secret","compile":{},"build:dist":" "}}
            """);
        List<BuildLocation> found = service.buildLocations(new HttpsGitVersionLookup.BuildFiles(List.of("package.json", "package-lock.json"),
                manifests,
                List.of("web/package.json",
                    "web/pnpm-lock.yaml",
                    "normal/package.json",
                    "normal/package-lock.json",
                    "missing/package.json",
                    "missing/yarn.lock"),
                false));
        assertEquals(List.of("npm"), found.getFirst().templates());
        assertTrue(found.getFirst().checks().getFirst().contains("compile、build:prod"));
        assertTrue(found.getFirst().checks().getFirst().contains("手动"));
        assertTrue(found.getFirst().entries().isEmpty());
        assertTrue(found.get(1).checks().getFirst().contains("build:client"));
        assertEquals(List.of("scripts.start"), found.get(1).entries());
        assertTrue(found.get(2).checks().isEmpty());
        assertEquals(List.of("缺少 build 脚本"), found.getLast().checks());
        for (String value : List.of("hidden",
            "secret",
            "private-name",
            "prepare",
            "build:release",
            "deploy")) {
            assertFalse(found.toString().contains(value));
        }
    }

    @Test
    void nestedManifestsRemainScopedAndDoNotLeakScriptContents() {
        UpstreamAnalysisServiceImpl service = new UpstreamAnalysisServiceImpl();
        ReflectionTestUtils.setField(service,
            "objectMapper",
            new ObjectMapper());
        Map<String, String> files = Map.of("Dockerfile",
            "FROM scratch AS out",
            "app/package.json",
            """
            {"scripts":{"start":"echo secret"},"main":"../secret","files":["dist"],"dependencies":{"ws":"*"}}
            """,
            "cli/Cargo.toml",
            "[dependencies]\nserde='1'\n[[bin]]\nname='display'",
            "lib/go.mod",
            "require example.org/m v1.2.3",
            "doc/pyproject.toml",
            "[project.scripts]\nhello='abc.cli:main'");
        List<BuildLocation> found = service.buildLocations(new HttpsGitVersionLookup.BuildFiles(List.of("Dockerfile"),
                files,
                List.of("app/package.json",
                    "cli/Cargo.toml",
                    "lib/go.mod",
                    "doc/pyproject.toml"),
                false));
        assertEquals(List.of("stage/out"), found.get(0).entries());
        assertEquals(List.of("scripts.start"), found.get(1).entries());
        assertEquals(List.of("ws"), found.get(1).dependencies());
        assertEquals(List.of("dist"), found.get(1).outputs());
        assertTrue(found.get(1).checks().size() >= 2);
        assertEquals(List.of("target/release/display"), found.get(2).outputs());
        assertEquals(List.of("serde"), found.get(2).dependencies());
        assertEquals(List.of("example.org/m"), found.get(3).dependencies());
        assertEquals(List.of("hello"), found.get(4).entries());
        assertFalse(found.toString().contains("secret"));
    }
}
