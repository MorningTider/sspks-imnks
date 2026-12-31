package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto.BuildLocation;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto.SourcePlan;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.impl.HttpsGitVersionLookup.BuildFiles;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** 原生入口和嵌入资源的静态分析回归。 */
class NativeSourcePlansTest {

    private final UpstreamAnalysisServiceImpl analysis =
        new UpstreamAnalysisServiceImpl();

    NativeSourcePlansTest() {
        ReflectionTestUtils.setField(analysis,
            "objectMapper",
            new ObjectMapper());
    }

    private BuildLocation node(String start, String extra) {
        return analysis
            .buildLocations(new BuildFiles(List.of("package.json", "package-lock.json"),
                    Map.of("package.json",
                        "{\"scripts\":{\"build\":\"tsc\",\"start\":\"" +
                            start +
                            "\"}" +
                            extra +
                            "}"),
                    List.of(),
                    false))
            .getFirst();
    }

    @Test
    void acceptsOnlyPlainNodeProgramsInDeclaredOutput() {
        assertEquals("dist/bin/http.mjs",
            node("node ./dist/bin/http.mjs", "").plan().nodeEntry());
        assertEquals("dist/app.cjs",
            node("node dist/app.cjs", "").plan().nodeEntry());
        for (String start : List.of("node dist/index.js && echo bad",
            "node -e hello",
            "node dist/../app.js",
            "node dist/a.js --token",
            "node dist/$BAD.js",
            "node src/server.js")) {
            assertNull(node(start, "").plan());
        }
        assertNull(node("node dist/index.js", ",\"type\":\"module\"").plan());
        assertNull(node("node dist/index.js",
                ",\"dependencies\":{\"external\":\"1.0.0\"}").plan());
    }

    @Test
    void keepsStandaloneBuildAndDistEntryWithOrWithoutFiles() {
        for (String fields : List.of("",
            ",\"files\":[\"dist\"]",
            ",\"files\":[\"dist/api.cjs\"],\"type\":\"module\",\"dependencies\":{}")) {
            BuildLocation location = node("node ./dist/api.cjs", fields);
            assertNull(location.packageMode());
            assertEquals("dist/api.cjs", location.plan().nodeEntry());
        }
        for (String key : List.of("dependencies",
            "peerDependencies",
            "optionalDependencies",
            "imports")) {
            String dependency = ",\"" + key + "\":{\"runtime\":\"1\"}";
            assertNull(node("node dist/index.js", dependency).plan());
            assertEquals("app/dist/index.js",
                node("node dist/index.js", dependency + ",\"files\":[\"dist\"]")
                    .plan()
                    .nodeEntry());
        }
        assertEquals("app/dist/index.js",
            node("node dist/index.js",
                ",\"type\":\"module\",\"files\":[\"dist\"]")
                .plan()
                .nodeEntry());
    }

    @Test
    void onlyLaunchesShippedNodeAppFilesAndKeepsOldDistBindingsSeparate() {
        String fields =
            ",\"type\":\"module\",\"files\":[\"build/\"],\"dependencies\":{\"dep\":\"1.2.3\"}";
        BuildLocation app = node("node ./build/web.js", fields);
        assertEquals("app/build/web.js", app.plan().nodeEntry());
        assertNull(node("node ./dist/not-included.js", fields).plan());
        assertNull(node("node build/unsafe.js; echo bad", fields).plan());
        assertNull(node("node build/web.js", "").plan());
        assertThrows(UpstreamException.class, () ->
            NativePlanAdaptation.node("#!/bin/sh\n# sspks-node=dist/web.js\n",
                app.plan()));
    }

    @Test
    void acceptsUniqueApplicationUnderCmdOnly() {
        String entry = "api/cmd/serve/main.go";
        assertEquals(entry,
            NativeSourcePlans.goSource("api/",
                Set.of(entry, "other/cmd/web/main.go")));
        assertNull(NativeSourcePlans.goSource("api/",
                Set.of(entry, "api/cmd/cli/main.go")));
        assertNull(NativeSourcePlans.goSource("api/",
                Set.of("api/cmd/evil;echo/main.go")));
        List<BuildLocation> found = analysis.buildLocations(new BuildFiles(List.of(),
                Map.of("api/go.mod",
                    "module example.com/api\ngo 1.22",
                    entry,
                    "package main\nfunc main() {}"),
                List.of("api/go.mod"),
                false,
                Set.of(entry)));
        assertEquals("cmd/serve", found.getFirst().plan().goTarget());
    }

    private SourcePlan embedded(String pattern, Set<String> paths) {
        BuildFiles files = new BuildFiles(List.of("go.mod"),
            Map.of("go.mod",
                "module example.com/service\ngo 1.22",
                "main.go",
                "package main\nimport \"embed\"\n//go:embed " +
                    pattern +
                    "\nvar assets embed.FS\nfunc main() {}",
                "ui/package.json",
                "{\"scripts\":{\"build\":\"vite build\"}}"),
            List.of("ui/package.json", "ui/package-lock.json"),
            false,
            paths);
        List<BuildLocation> locations = analysis.buildLocations(files);
        assertTrue(locations.getFirst().checks().isEmpty());
        return locations.getFirst().plan();
    }

    @Test
    void requiresUniqueEmbedTargetAndNeverReplacesExistingFiles() {
        assertEquals(new SourcePlan(".", null, "ui", "ui/dist"),
            embedded("all:ui/dist", Set.of("main.go")));
        assertEquals(new SourcePlan(".", null, "ui", "ui/dist"),
            embedded("ui/dist/*", Set.of("main.go")));
        assertNull(embedded("ui/dist", Set.of("main.go", "ui/dist/config.json")));
        assertNull(embedded("../ui/dist", Set.of("main.go")));
        assertNull(embedded("other/dist", Set.of("main.go")));
        assertNull(embedded("ui/dist\n//go:embed secrets", Set.of("main.go")));
    }

    @Test
    void updatesOnlyValidatedGeneratedNodeEntry() {
        String previous =
            "#!/bin/sh\n# sspks-node=dist/old.js\n        nohup /bin/sh -c 'exec /var/packages/runtime/target/bin/node ./dist/old.js' >> log\n";
        SourcePlan next = new SourcePlan(null,
            "dist/http/server.cjs",
            null,
            null);
        assertEquals(previous.replace("dist/old.js", next.nodeEntry()),
            NativePlanAdaptation.node(previous, next));
        assertEquals("custom", NativePlanAdaptation.node("custom", next));
        assertThrows(UpstreamException.class, () ->
            NativePlanAdaptation.node(previous.replace("exec ", "exec shell "),
                next));
        assertThrows(UpstreamException.class, () ->
            NativePlanAdaptation.node(previous, null));
        assertThrows(UpstreamException.class, () ->
            NativePlanAdaptation.node(previous,
                new SourcePlan(null, "dist/bad.js\necho abandon", null, null)));
    }

    private static BuildPipelineStageDto stage(String command,
        List<String> inputs) {
        return new BuildPipelineStageDto("Go",
            "locked",
            ".",
            command,
            "dist",
            "go",
            "app",
            inputs,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            "go",
            "lock");
    }

    @Test
    void updatesGeneratedGoTargetAndRejectsChangedFrontendBinding() {
        String command =
            "# sspks-go=cmd/api:\nGOPROXY=\"${GOPROXY:-off}\" go build -mod=readonly -o dist/app ./cmd/api";
        SourcePlan next = new SourcePlan("cmd/service", null, null, null);
        assertEquals(stage(command.replace("cmd/api", "cmd/service"), List.of()),
            NativePlanAdaptation.go(stage(command, List.of()), next));
        assertThrows(UpstreamException.class, () ->
            NativePlanAdaptation.go(stage(command + " --edited", List.of()),
                next));
        BuildPipelineStageDto web = stage("# sspks-go=.:ui/dist\nbuild",
            List.of("web"));
        assertEquals(web,
            NativePlanAdaptation.go(web,
                new SourcePlan(".", null, "ui", "ui/dist")));
        assertThrows(UpstreamException.class, () ->
            NativePlanAdaptation.go(web,
                new SourcePlan(".", null, "app", "app/dist")));
        assertThrows(UpstreamException.class, () ->
            NativePlanAdaptation.go(web, next));
    }
}
