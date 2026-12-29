package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.toolchain.ToolRequirement;
import com.morningtider.spk.build.toolchain.ToolVersions;
import com.morningtider.spk.build.toolchain.ToolchainCatalog;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto.BuildLocation;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.mapper.UpstreamProjectMapper;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamWorkflowNodeTemplateService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

/** 构建工具要求必须来自固定提交，并保留来源及各工具间的边界。 */
class ToolDeclarationsTest {

    private final UpstreamAnalysisServiceImpl service =
        new UpstreamAnalysisServiceImpl();

    ToolDeclarationsTest() {
        ReflectionTestUtils.setField(service,
            "objectMapper",
            new ObjectMapper());
    }

    @Test
    void localGitDefaultBranchTagAndPinnedPythonLockAgreeAcrossAnalysisAndPackaging(@TempDir Path repository) throws Exception {
        git(repository, "init", "--quiet", "--template=");
        git(repository, "symbolic-ref", "HEAD", "refs/heads/dev/trunk");
        Path app = Files.createDirectories(repository.resolve("api"));
        Files.writeString(app.resolve("requirements.lock"),
            "demo==1.0 --hash=sha256:" + "3".repeat(64) + "\n");
        Files.writeString(app.resolve("requirements.txt"), "obsolete==1.0\n");
        git(repository, "add", ".");
        git(repository,
            "-c",
            "user.email=test@example.invalid",
            "-c",
            "user.name=Test",
            "commit",
            "--no-gpg-sign",
            "-qm",
            "fixed");
        String tag = "v1.2.3+build.5";
        git(repository, "tag", "--no-sign", tag);
        String commit = git(repository, "rev-parse", "HEAD");
        String head = git(repository,
            "ls-remote",
            "--symref",
            "--exit-code",
            "--",
            ".",
            "HEAD");
        String tags = git(repository,
            "ls-remote",
            "--tags",
            "--refs",
            "--",
            ".");
        HttpsGitVersionLookup lookup = new HttpsGitVersionLookup();
        ReflectionTestUtils.setField(lookup, "httpsProxy", "");
        ReflectionTestUtils.setField(lookup, "caFile", "");
        ReflectionTestUtils.setField(lookup,
            "allowedOrigins",
            "https://git.example");
        assertEquals(new UpstreamCandidateDto("BRANCH", "dev/trunk", commit),
            lookup.parseHead("https://git.example/org/app.git", head));
        String selected = HttpsGitVersionLookup.bestTag(tags, "");
        assertEquals(tag, selected);
        assertEquals("1.2.3", new WorkflowBuilds().versionFromTag(selected));
        Files.writeString(app.resolve("requirements.lock"), "local==1.0\n");
        BuildLocation location = service
            .buildLocations(lookup.inspectCommit(repository, commit, null))
            .getFirst();
        assertEquals("api", location.workDirectory());
        assertEquals(List.of("pip"), location.templates());
        assertEquals(List.of("demo"), location.dependencies());
    }

    @Test
    void nearestPinIsSelectedForEachToolAcrossMixedLanguageModules() {
        Map<String, String> manifests = Map.of(".tool-versions",
            "nodejs 20\njava temurin-17\ngolang 1.23.4\npnpm 8",
            "services/.tool-versions",
            "node 22\njava temurin-21",
            "services/api/.tool-versions",
            "python 3.12",
            "services/api/go.mod",
            "module example.org/api\ngo 1.22",
            "services/ui/package.json",
            "{}",
            "docs/package.json",
            "{}");
        List<BuildLocation> locations = service.buildLocations(new HttpsGitVersionLookup.BuildFiles(List.of(".tool-versions"),
                manifests,
                List.of("services/api/go.mod",
                    "services/ui/package.json",
                    "services/ui/pnpm-lock.yaml",
                    "docs/package.json",
                    "docs/package-lock.json"),
                false));
        assertEquals(List.of("go 1.23.4", "go >=1.22"),
            constraints(locations.getFirst(), "go"));
        assertEquals(List.of("node 22", "pnpm 8"),
            constraints(locations.get(1), "pnpm"));
        assertEquals(List.of("node 20", "npm *"),
            constraints(locations.getLast(), "npm"));
        assertFalse(locations.toString().contains("jdk"));
    }

    @Test
    void nodeWorkspaceIncludesOnlyItsDeclaredMembersAndPreservesEvidence() {
        Map<String, String> manifests = Map.of("ui/package.json",
            """
            {"workspaces":{"packages":["packages/*","./app/"]},"engines":{"node":">=18"}}
            """,
            "ui/packages/core/package.json",
            """
            {"engines":{"node":">=22","npm":">=10"},"scripts":{"build":"hidden"}}
            """,
            "ui/app/package.json",
            """
            {"engines":{"node":"<24"}}
            """,
            "ui/packages/core/example/package.json",
            """
            {"engines":{"node":"16"}}
            """,
            "other/package.json",
            """
            {"engines":{"node":"18"}}
            """);
        BuildLocation workspace = service
            .buildLocations(new HttpsGitVersionLookup.BuildFiles(List.of(),
                    manifests,
                    List.of("ui/package.json", "ui/package-lock.json"),
                    false))
            .getFirst();
        assertEquals(List.of("node >=18", "node <24", "node >=22", "npm >=10"),
            constraints(workspace, "npm"));
        assertTrue(workspace
                .tools()
                .contains(new ToolRequirement("node",
                        ">=22",
                        "ui/packages/core/package.json engines.node")));
        assertTrue(ToolVersions.conflicts(workspace.tools()).isEmpty());
        assertFalse(workspace.toString().contains("hidden"));
    }

    @Test
    void conflictingWorkspaceRequirementsAndDynamicPatternsRequireReview() {
        Map<String, String> workspace = Map.of("package.json",
            """
            {"workspaces":["services/*"],"engines":{"node":"20"}}
            """,
            "services/api/package.json",
            """
            {"engines":{"node":">=22"}}
            """);
        BuildLocation root = service
            .buildLocations(new HttpsGitVersionLookup.BuildFiles(List.of("package.json", "yarn.lock"),
                    workspace,
                    List.of("services/api/package.json"),
                    false))
            .getFirst();
        assertEquals(Set.of("node"), ToolVersions.conflicts(root.tools()));
        BuildLocation dynamic = service
            .buildLocations(new HttpsGitVersionLookup.BuildFiles(List.of("package.json", "package-lock.json"),
                    Map.of("package.json",
                        """
                        {"workspaces":["**/hidden"]}
                        """),
                    List.of(),
                    false))
            .getFirst();
        assertTrue(constraints(dynamic, "npm").contains("node ?"));
        assertTrue(dynamic
                .checks()
                .stream()
                .anyMatch(item -> item.contains("workspaces")));
        assertFalse(dynamic.toString().contains("hidden"));
    }

    @Test
    void competingLocksRequireAnExplicitPackageManagerEvenWithBom() {
        List<String> names = List.of("package.json",
            "package-lock.json",
            "pnpm-lock.yaml",
            "go.mod");
        BuildLocation ambiguous = service
            .buildLocations(new HttpsGitVersionLookup.BuildFiles(names,
                    Map.of("package.json", "{}"),
                    List.of(),
                    false))
            .getFirst();
        assertTrue(ambiguous
                .checks()
                .stream()
                .anyMatch(item -> item.contains("packageManager")));
        BuildLocation explicit = service
            .buildLocations(new HttpsGitVersionLookup.BuildFiles(names,
                    Map.of("package.json",
                        "\uFEFF{\"packageManager\":\"pnpm@9.10.0\"}"),
                    List.of(),
                    false))
            .getFirst();
        assertEquals(List.of("pnpm", "go"), explicit.templates());
        assertEquals(List.of("pnpm 9.10.0", "node *"),
            constraints(explicit, "pnpm"));
    }

    @Test
    void matchesStableNumericVersionsWithoutLexicalSorting() {
        assertTrue(ToolVersions.compare("v3.10.0", "3.9.99") > 0);
        assertEquals(0, ToolVersions.compare("1", "1.0.0"));
        for (String constraint : List.of("3.10",
            "3.x",
            "3.10.*",
            ">=3.9,<4",
            ">= 4 || >=3 <3.11",
            "[3.10, 4)",
            "(,3.11)",
            "3.9 - 3.10",
            "^3.9.1",
            "~3.10",
            "~=3.10.2",
            "!=3.9.*")) {
            assertTrue(ToolVersions.matches("3.10.9", constraint), constraint);
        }
        for (String constraint : List.of(">3.10.9",
            "<=3.10.8",
            ">=4 || <3.10",
            "[2,3.10)",
            "^2.9.1",
            "~3.9",
            "~=3.9.9",
            "!=3.10.*",
            "==3.10",
            "3 || unknown",
            "")) {
            assertFalse(ToolVersions.matches("3.10.9", constraint), constraint);
            assertFalse(ToolVersions.matches("3.10.9-rc1", constraint));
        }
        assertFalse(ToolVersions.matches("3.10.9-rc1", "*"));
        assertFalse(ToolVersions.matches("0.2", "^0.1.1"));
        assertFalse(ToolVersions.matches("3.10", ">=3 ||"));
        assertFalse(ToolVersions.matches("3.10", "?"));
    }

    @Test
    void conflictsAreReportedBeforeContactingAnyCatalog() {
        List<ToolRequirement> rules = List.of(new ToolRequirement("node",
                ">=18 <20 || >=22",
                "package.json engines.node"),
            new ToolRequirement("node", "20.x", ".nvmrc"));
        assertEquals(Set.of("node"), ToolVersions.conflicts(rules));
        ToolchainCatalog catalog = new ToolchainCatalog();
        BuildException error = assertThrows(BuildException.class, () ->
            catalog.resolve(new ToolchainCatalog.Query("npm", "linux/amd64", rules)));
        assertEquals(BuildErrorCode.TOOLCHAIN_CONFLICT.getCode(),
            error.getErrorCode());
        assertEquals(Set.of("python", "jdk"),
            ToolVersions.conflicts(List.of(new ToolRequirement("python",
                        ">=3.10,<3.11,!=3.10.*",
                        "pyproject.toml"),
                    new ToolRequirement("jdk", "[17,21)", "pom.xml"),
                    new ToolRequirement("jdk", "21", ".java-version"),
                    new ToolRequirement("node", "^20.1 || ^22", "package.json"),
                    new ToolRequirement("node", "22.1.0", ".node-version"))));
        assertTrue(ToolVersions.conflicts(List.of(new ToolRequirement("node", "^20.1 || ^22", "package.json"),
                    new ToolRequirement("node",
                        ">=20 <23",
                        "package.json engines.node"),
                    new ToolRequirement("node", "!=20.*", ".nvmrc"),
                    new ToolRequirement("node", "22.1.0", ".node-version"))).isEmpty());
    }

    @Test
    void recognizesDependencyLocksWithoutRequiringAnUnrelatedExecutable() {
        Map<String, String> files = Map.of("go.mod",
            "module example\ngo 1.21",
            "pyproject.toml",
            "[project]\nrequires-python='~=3.11'",
            "uv.lock",
            "",
            "package.json",
            "{\"scripts\":{\"build\":\"hidden\"}}",
            "npm-shrinkwrap.json",
            "");
        BuildLocation location = service
            .buildLocations(new HttpsGitVersionLookup.BuildFiles(List.copyOf(files.keySet()),
                    files,
                    List.of(),
                    false))
            .getFirst();
        assertTrue(location.checks().isEmpty());
        assertTrue(location.templates().containsAll(List.of("npm", "python", "go")));
        assertEquals(List.of("python ~=3.11", "pip *"),
            constraints(location, "python"));
        assertEquals(List.of("pip"),
            UpstreamAnalysisServiceImpl.templates(List.of("requirements.lock")));
    }

    @Test
    void usesDotnetTargetFrameworkOnlyWhenNoSdkIsSpecified() {
        String file = "site/App.csproj";
        String body =
            "\uFEFF<Project><PropertyGroup><TargetFramework>net8.0</TargetFramework></PropertyGroup></Project>";
        assertEquals(List.of(new ToolRequirement("dotnet", "8.0", file + " TargetFramework")),
            ToolDeclarations.inspect(new ObjectMapper(),
                "site",
                List.of("dotnet"),
                List.of("App.csproj"),
                Map.of(file, body),
                new ArrayList<>()));
        assertEquals(List.of(new ToolRequirement("dotnet",
                    "9.0.201",
                    "global.json sdk.version")),
            ToolDeclarations.inspect(new ObjectMapper(),
                "site",
                List.of("dotnet"),
                List.of("App.csproj"),
                Map.of(file,
                    body,
                    "global.json",
                    "{\"sdk\":{\"version\":\"9.0.201\"}}"),
                new ArrayList<>()));
    }

    @Test
    void onlyInfersExplicitInstalledCmakeBinary() {
        String single =
            "project(Demo)\nadd_executable(api src/main.cpp)\ninstall(TARGETS api RUNTIME DESTINATION bin)\n";
        for (String extra : List.of("",
            "add_executable(other a.c)",
            "add_subdirectory(nested)",
            "set_target_properties(api PROPERTIES OUTPUT_NAME other)")) {
            List<BuildLocation> locations = service.buildLocations(new HttpsGitVersionLookup.BuildFiles(List.of("CMakeLists.txt"),
                    Map.of("CMakeLists.txt", single + extra),
                    List.of(),
                    false));
            assertEquals(extra.isEmpty() ? List.of("dist/bin/api") : List.of(),
                locations.getFirst().outputs());
        }
    }

    @Test
    void ancestorSdkPinDoesNotIntroduceAPhantomBuildLocation() {
        List<BuildLocation> locations = service.buildLocations(new HttpsGitVersionLookup.BuildFiles(List.of("global.json"),
                Map.of("global.json",
                    "\uFEFF{\"sdk\":{\"version\":\"8.0.413\"}}",
                    "src/Api.csproj",
                    "<Project/>"),
                List.of("src/Api.csproj"),
                false));
        assertEquals(1, locations.size());
        assertEquals("src", locations.getFirst().workDirectory());
        assertEquals(List.of("dotnet 8.0.413"),
            constraints(locations.getFirst(), "dotnet"));
        assertTrue(locations.getFirst().checks().isEmpty());
    }

    @Test
    void boundsDynamicRootProjectReadsAndFlagsAmbiguousTargets(@TempDir Path repository) throws Exception {
        git(repository, "init", "--quiet", "--template=");
        for (int i = 0; i < 25; i++) {
            Files.writeString(repository.resolve("App" + i + ".csproj"),
                "<Project/>");
        }
        git(repository, "add", ".");
        git(repository,
            "-c",
            "user.email=test@example.invalid",
            "-c",
            "user.name=Test",
            "commit",
            "--no-gpg-sign",
            "-qm",
            "fixed");
        HttpsGitVersionLookup lookup = new HttpsGitVersionLookup();
        ReflectionTestUtils.setField(lookup, "httpsProxy", "");
        ReflectionTestUtils.setField(lookup, "caFile", "");
        HttpsGitVersionLookup.BuildFiles files = lookup.inspectCommit(repository,
            git(repository, "rev-parse", "HEAD"),
            null);
        assertTrue(files.nestedScanTruncated());
        assertEquals(24, files.manifests().size());
        assertFalse(service.buildLocations(files).getFirst().checks().isEmpty());
    }

    @Test
    void readsOnlyRegularFilesInFixedGitTree(@TempDir Path repository) throws Exception {
        git(repository, "init", "--quiet", "--template=");
        Files.writeString(repository.resolve(".nvmrc"), "v22");
        Files.writeString(repository.resolve("global.json"),
            "{\"sdk\":{\"version\":\"9.0.100\"}}");
        Path ui = Files.createDirectories(repository.resolve("app/ui"));
        Files.writeString(ui.resolve("package.json"),
            """
            {"engines":{"node":">=20 <23"},"packageManager":"pnpm@9.1.2+sha512.aa","scripts":{"build":"hidden"}}
            """);
        Files.createFile(ui.resolve("package-lock.json"));
        Files.createFile(ui.resolve("custom.build"));
        Files.createFile(ui.resolve("pnpm-lock.yaml"));
        Files.createSymbolicLink(ui.resolve(".nvmrc"), Path.of("package.json"));
        Files.createFile(repository.resolve("app/Backend.csproj"));
        git(repository, "add", ".");
        git(repository,
            "-c",
            "user.email=test@example.invalid",
            "-c",
            "user.name=Test",
            "commit",
            "--no-gpg-sign",
            "-qm",
            "fixed");
        String commit = git(repository, "rev-parse", "HEAD");
        Files.writeString(repository.resolve(".nvmrc"), "wrong");
        Files.createFile(ui.resolve("unstaged.build"));
        HttpsGitVersionLookup lookup = new HttpsGitVersionLookup();
        ReflectionTestUtils.setField(lookup, "httpsProxy", "");
        ReflectionTestUtils.setField(lookup, "caFile", "");
        HttpsGitVersionLookup.BuildFiles files = lookup.inspectCommit(repository,
            commit,
            null);
        assertFalse(files.nestedScanTruncated());
        assertFalse(files.nestedNames().contains("app/ui/.nvmrc"));
        assertTrue(files.regularPaths().contains("app/ui/custom.build"));
        assertFalse(files.regularPaths().contains("app/ui/.nvmrc"));
        assertFalse(files.regularPaths().contains("app/ui/unstaged.build"));
        assertFalse(files.manifests().containsKey("app/ui/custom.build"));
        List<BuildLocation> found = service.buildLocations(files);
        BuildLocation node = found
            .stream()
            .filter(entry -> entry.workDirectory().equals("app/ui"))
            .findFirst()
            .orElseThrow();
        assertEquals(List.of("pnpm"), node.templates());
        assertEquals(List.of("v22", ">=20 <23", "9.1.2"),
            ToolRequirement.forTemplate("pnpm", node.tools())
                .stream()
                .map(ToolRequirement::constraint)
                .toList());
        assertTrue(found
                .stream()
                .filter(entry -> entry.workDirectory().equals("app"))
                .anyMatch(entry ->
                    entry
                        .tools()
                        .contains(new ToolRequirement("dotnet",
                                "9.0.100",
                                "global.json sdk.version"))));
        assertFalse(found.toString().contains("hidden"));
    }

    @Test
    void goEntrypointsAreBoundToTheirOwnOrdinaryFiles(@TempDir Path repository) throws Exception {
        git(repository, "init", "--quiet", "--template=");
        Files.writeString(repository.resolve("openapi.json"),
            "{\"description\":\"hidden\"}");
        Map<String, String> modules = Map.of("daemon",
            "// licence\npackage main\nfunc main() { println(\"hidden\") }",
            "nested/api",
            "package main\nfunc main () {}",
            "library",
            "package library\nfunc main() {}",
            "comments",
            "package main\n/*\nfunc main() {}\n*/",
            "embedded",
            "package main\nvar example = `\nfunc main() {}\n`",
            "conditional",
            "//go:build windows\npackage main\nfunc main() {}",
            "testonly",
            "package main\nfunc main() {}");
        for (Map.Entry<String, String> module : modules.entrySet()) {
            Path directory = Files.createDirectories(repository.resolve(module.getKey()));
            Files.writeString(directory.resolve("go.mod"),
                "module example.org/project\ngo 1.23\n");
            String name = module.getKey().equals("testonly")
                ? "main_test.go"
                : "main.go";
            Files.writeString(directory.resolve(name), module.getValue());
        }
        git(repository, "add", ".");
        String sha = commit(repository);
        HttpsGitVersionLookup lookup = new HttpsGitVersionLookup();
        ReflectionTestUtils.setField(lookup, "httpsProxy", "");
        ReflectionTestUtils.setField(lookup, "caFile", "");
        UpstreamAnalysisDto report = preview(sha,
            lookup.inspectCommit(repository, sha, null));
        assertTrue(report.evidence().contains("openapi.json"));
        assertEquals(7, report.buildLocations().size());
        assertEquals(List.of("daemon", "nested/api"),
            report
                .buildLocations()
                .stream()
                .filter(item -> item.entries().contains("func main()"))
                .map(BuildLocation::workDirectory)
                .sorted()
                .toList());
        assertFalse(report.toString().contains("hidden"));
    }

    @Test
    void gitlinksAreOnlyAnAggregateHintForTheSelectedCommit(@TempDir Path repository) throws Exception {
        git(repository, "init", "--quiet", "--template=");
        Files.writeString(repository.resolve("go.mod"),
            "module example.org/app\ngo 1.23\n");
        Files.writeString(repository.resolve(".gitmodules"),
            "[submodule \"hidden\"]\npath = vendor/private\n");
        git(repository, "add", ".");
        String ordinary = commit(repository);
        for (String path : List.of("vendor/private",
            "app/package.json",
            "Dockerfile",
            "deps/hidden\nname")) {
            git(repository,
                "update-index",
                "--add",
                "--cacheinfo",
                "160000," + "1".repeat(40) + "," + path);
        }
        String linked = commit(repository);
        HttpsGitVersionLookup lookup = new HttpsGitVersionLookup();
        ReflectionTestUtils.setField(lookup, "httpsProxy", "");
        ReflectionTestUtils.setField(lookup, "caFile", "");
        UpstreamAnalysisDto plain = preview(ordinary,
            lookup.inspectCommit(repository, ordinary, null));
        assertFalse(plain
                .unknowns()
                .stream()
                .anyMatch(item -> item.contains("子模块")));
        HttpsGitVersionLookup.BuildFiles files = lookup.inspectCommit(repository,
            linked,
            null);
        assertEquals(Set.of("go.mod", ".gitmodules"), files.regularPaths());
        assertEquals(List.of("go.mod"), files.names());
        assertTrue(files.nestedNames().isEmpty());
        assertFalse(files.nestedScanTruncated());
        UpstreamAnalysisDto report = preview(linked, files);
        assertEquals(plain.buildLocations(), report.buildLocations());
        assertEquals(0, plain.gitlinkCount());
        assertEquals(4, report.gitlinkCount());
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode persisted = mapper.valueToTree(report);
        assertEquals(4, persisted.path("gitlinkCount").asInt());
        persisted.remove("gitlinkCount");
        assertEquals(0,
            mapper
                .treeToValue(persisted, UpstreamAnalysisDto.class)
                .gitlinkCount());
        assertFalse(report.analysisTruncated());
        List<String> hints = report
            .unknowns()
            .stream()
            .filter(item -> item.contains("子模块"))
            .toList();
        assertEquals(1, hints.size());
        assertTrue(hints.getFirst().contains("4 个"));
        assertTrue(hints.getFirst().contains("归档"));
        assertFalse(report.toString().contains("hidden"));
        assertFalse(report.toString().contains("private"));
    }

    private String commit(Path repository) throws Exception {
        git(repository,
            "-c",
            "user.email=test@example.invalid",
            "-c",
            "user.name=Test",
            "commit",
            "--no-gpg-sign",
            "-qm",
            "fixed");
        return git(repository, "rev-parse", "HEAD");
    }

    private UpstreamAnalysisDto preview(String sha,
        HttpsGitVersionLookup.BuildFiles files) {
        String source = "https://example.org/app";
        UpstreamProjectService projects = mock(UpstreamProjectService.class);
        when(projects.latestCheck("p")).thenReturn(new UpstreamCheckDto(new UpstreamCandidateDto("BRANCH", "main", sha),
                "NEW",
                "now",
                source,
                null));
        HttpsGitVersionLookup lookup = mock(HttpsGitVersionLookup.class);
        when(lookup.buildFiles(source, sha, null)).thenReturn(files);
        UpstreamWorkflowNodeTemplateService templates = mock(UpstreamWorkflowNodeTemplateService.class);
        ReflectionTestUtils.setField(service, "git", lookup);
        ReflectionTestUtils.setField(service, "projects", projects);
        ReflectionTestUtils.setField(service,
            "projectMapper",
            mock(UpstreamProjectMapper.class));
        ReflectionTestUtils.setField(service, "nodeTemplates", templates);
        UpstreamAnalysisDto report = service.preview("p", sha, List.of());
        verify(templates).onboardingMatches(files.regularPaths());
        return report;
    }

    private String git(Path repository, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("/usr/bin/git", "-c", "core.hooksPath=/dev/null"));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command)
            .directory(repository.toFile())
            .redirectErrorStream(true)
            .start();
        String response = new String(process.getInputStream().readAllBytes()).strip();
        assertEquals(0, process.waitFor(), response);
        return response;
    }

    @Test
    void readsCompilerPluginsAndDoesNotImportUnrelatedPins() {
        Map<String, String> manifests = Map.of(".tool-versions",
            "nodejs 23\ndotnet 8.0",
            "service/pom.xml",
            """
            <project>
                <properties><java.release>21</java.release></properties>
                <build><plugins><plugin>
                    <artifactId>maven-compiler-plugin</artifactId>
                    <configuration><release>${java.release}</release></configuration>
                </plugin></plugins></build>
            </project>
            """);
        BuildLocation location = service
            .buildLocations(new HttpsGitVersionLookup.BuildFiles(List.of(".tool-versions"),
                    manifests,
                    List.of("service/pom.xml"),
                    false))
            .getFirst();
        assertEquals(List.of("jdk 21", "maven *"),
            constraints(location, "maven"));
        assertEquals(2, location.tools().size());
    }

    @Test
    void separatesLanguagesAndKeepsAllConstraints() {
        Map<String, String> files = Map.ofEntries(Map.entry(".tool-versions", "gcc 13.1\nclang 14\nnodejs 18"),
            Map.entry("go.mod", "module sample\ngo 1.21.0\ntoolchain go1.22.3"),
            Map.entry("pyproject.toml",
                "[project]\nrequires-python='>=3.9,<4'\n[tool.uv]\nrequired-version='>=0.6'"),
            Map.entry("Cargo.toml", "[package]\nrust-version='1.78'"),
            Map.entry("rust-toolchain.toml", "[toolchain]\nchannel='1.80.1'"),
            Map.entry("CMakeLists.txt",
                "cmake_minimum_required(VERSION 3.25...3.29)"),
            Map.entry("composer.json",
                "{\"require\":{\"php\":\"^8.1\",\"composer/composer\":\"^2\"}}"),
            Map.entry("pom.xml",
                "<project><properties><java.version>21</java.version><maven.compiler.release>${java.version}</maven.compiler.release></properties></project>"),
            Map.entry(".mvn/wrapper/maven-wrapper.properties",
                "distributionUrl=https://hidden/apache-maven-3.9.8-bin.zip"),
            Map.entry("build.gradle.kts",
                "languageVersion.set(JavaLanguageVersion.of(21))"),
            Map.entry("gradle/wrapper/gradle-wrapper.properties",
                "distributionUrl=https://hidden/gradle-8.9-all.zip"));
        BuildLocation location = service
            .buildLocations(new HttpsGitVersionLookup.BuildFiles(List.copyOf(files.keySet()),
                    files,
                    List.of(),
                    false))
            .getFirst();
        assertEquals(List.of("go >=1.21.0", "go 1.22.3"),
            constraints(location, "go"));
        assertEquals(List.of("python >=3.9,<4", "uv >=0.6", "pip *"),
            constraints(location, "python"));
        assertEquals(List.of("rust >=1.78", "rust 1.80.1", "cargo *"),
            constraints(location, "cargo"));
        assertEquals(List.of("gcc 13.1", "clang 14", "cmake >=3.25"),
            constraints(location, "cmake"));
        assertEquals(List.of("php ^8.1", "composer ^2"),
            constraints(location, "composer"));
        assertTrue(constraints(location, "maven").containsAll(List.of("jdk 21", "maven 3.9.8")));
        assertTrue(constraints(location, "gradle").containsAll(List.of("jdk 21", "gradle 8.9")));
        assertFalse(location.toString().contains("hidden"));
    }

    private List<String> constraints(BuildLocation location, String template) {
        return ToolRequirement.forTemplate(template, location.tools())
            .stream()
            .map(item -> item.tool() + " " + item.constraint())
            .toList();
    }

    @Test
    void rejectsExpressionsAndExternalEntitiesWithoutRevealingValues() {
        Map<String, String> files = Map.of("pom.xml",
            "<!DOCTYPE project [<!ENTITY x SYSTEM 'file:///hidden'>]><project>&x;</project>",
            "package.json",
            "{\"engines\":{\"node\":\"$hidden\"},\"packageManager\":\"yarn@3\"}",
            "package-lock.json",
            "",
            "go.mod",
            "go 1.21\ngo 1.22");
        BuildLocation location = service
            .buildLocations(new HttpsGitVersionLookup.BuildFiles(List.copyOf(files.keySet()),
                    files,
                    List.of(),
                    false))
            .getFirst();
        assertFalse(location.templates().contains("npm"));
        assertTrue(location
                .checks()
                .stream()
                .anyMatch(s -> s.contains("packageManager")));
        assertFalse(location.toString().contains("hidden"));
        assertTrue(constraints(location, "maven").contains("jdk ?"));
        assertTrue(constraints(location, "npm").contains("node ?"));
        assertTrue(constraints(location, "go").contains("go ?"));
    }
}
