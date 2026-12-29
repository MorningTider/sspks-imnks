package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto.Container;
import com.morningtider.spk.upstream.exception.UpstreamException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ContainerAutomationTest {

    private Container inspect(String text, boolean compose) {
        String file = compose ? "compose.yml" : "Dockerfile";
        return ContainerAnalysis.inspect(Map.of(file, text),
            compose ? List.of() : List.of(file),
            compose ? List.of(file) : List.of(),
            new ArrayList<>()).getFirst();
    }

    @Test
    void mapsFinalEntrypointToPackageAndDataPaths() {
        Container app = inspect("""
            FROM node AS build
            ENV KEY=hidden
            CMD ["node"]
            FROM alpine
            WORKDIR /opt/app
            VOLUME ["/data"]
            EXPOSE 8080
            ENV PORT=8080
            ENTRYPOINT ["/opt/app/bin/web", "serve"]
            CMD ["--data-dir", "/data", "--port=8080"]
            """,
            false);
        assertEquals("opt/app", app.nativeLaunch().directory());
        assertEquals("bin/web", app.nativeLaunch().program());
        assertEquals(List.of("serve", "--data-dir @data", "--port=8080"),
            app.nativeLaunch().arguments());
        assertEquals(List.of("PORT"), app.nativeLaunch().environment());
        assertFalse(app.toString().contains("hidden"));
        assertEquals("bin/program",
            inspect("FROM scratch\nCMD [\"/bin/program\"]", false)
                .nativeLaunch()
                .program());
    }

    @Test
    void refusesToGuessShellCommandsCredentialsAndRuntimePaths() {
        for (String lines : List.of("ENTRYPOINT /app",
            "CMD [\"/app\",\"--token=hidden\"]",
            "CMD [\"/../bin/x\"]",
            "CMD [\"/start.sh\"]",
            "VOLUME $DATA\nCMD [\"/app\"]",
            "ENV SECRET=hidden\nCMD [\"/bin/app\"]",
            "VOLUME /data\nCMD [\"/app\"]",
            "WORKDIR /app\nCMD [\"/bin/python\",\"main.py\"]",
            "CMD [\"/app\",\"--port=8123\"]")) {
            Container item = inspect("FROM scratch\n" + lines, false);
            assertNull(item.nativeLaunch());
            assertFalse(item.toString().contains("hidden"));
        }
    }

    @Test
    void acceptsPinnedComposeDefaultsAndListsOnlyInputNames() {
        String text = """
        services:
          api:
            build:
              args: ["VERSION=${VERSION:-1.2.3}", "MODE=hidden"]
            ports: ["${WEB_PORT:-8181}:80"]
            volumes: ["./data:/var/data"]
        """;
        Container app = inspect(text, true);
        assertEquals(List.of("VERSION", "MODE"), app.buildArguments());
        assertEquals(List.of("8181:80"), app.ports());
        assertEquals(List.of("./data"), app.dataMounts());
        assertTrue(app.checks().isEmpty());
        assertFalse(app.toString().contains("hidden"));
        assertEquals(List.of("MODE"),
            inspect("services: {app: {build: {args: {MODE: release}}}}",
                true).buildArguments());
    }

    @Test
    void detectsLanguageServicesAndCompatibleChanges() {
        String source =
            "FROM base\nARG VERSION=1.2.3\nWORKDIR /app\nCMD [\"python3\",\"main.py\"]";
        Container python = inspect(source, false);
        assertEquals("python", python.nativeLaunch().runtime());
        assertEquals("1910411dd1a35d55e1488f012d8fc07c93b6b8a9d2152f29a35a1dea5229db47",
            python.compatibleDigest());
        assertEquals(python.compatibleDigest(),
            inspect("# update\n" + source.replace("1.2.3", "1.3.0"),
                false).compatibleDigest());
        assertFalse(python
                .compatibleDigest()
                .equals(inspect(source.replace("main.py", "new.py"),
                        false).compatibleDigest()));
        assertEquals("java",
            inspect("FROM java\nWORKDIR /app\nCMD [\"java\",\"-jar\",\"app.jar\"]",
                false)
                .nativeLaunch()
                .runtime());
        Container node = inspect("FROM node\nWORKDIR /app\nENV NODE_ENV=production\nCMD [\"node\",\"main.js\"]",
            false);
        assertEquals("node", node.nativeLaunch().runtime());
        assertEquals(List.of("NODE_ENV=production"),
            node.nativeLaunch().environment());
        assertEquals(List.of("PYTHONUNBUFFERED=1"),
            inspect(source.replace("WORKDIR", "ENV PYTHONUNBUFFERED=1\nWORKDIR"),
                false)
                .nativeLaunch()
                .environment());
    }

    @Test
    void acceptsOnlyPinnedExternalContextsAndPublicParameters() {
        String url = "https://example.org/org/lib.git#" + "a".repeat(40);
        String source =
            "services:\n  api:\n    build:\n      context: " +
            url +
            "\n      additional_contexts: { shared: ./lib }\n    ports: [\"$" +
            "{PORT}:80\"]";
        Container report = ContainerAnalysis.inspect(Map.of("compose.yml", source),
            List.of(),
            List.of("compose.yml"),
            new ArrayList<>(),
            ComposeInputs.parameters(List.of("PORT=8080"))).getFirst();
        assertEquals(url, report.context());
        assertTrue(report.checks().isEmpty());
        assertEquals(List.of("8080:80"), report.ports());
        assertFalse(inspect(source
                    .replace("a".repeat(40), "main")
                    .replace("$" + "{PORT}", "8080"),
                true)
                .checks()
                .isEmpty());
    }

    @Test
    void expandsNestedParametersAndGitSubdirectories() {
        Map<String, String> input = ComposeInputs.parameters(List.of("PORT=8080", "EMPTY=", "MODE=on"));
        assertEquals("8080-prod",
            ComposeInputs.defaults("$" + "{HTTP:-$" + "{PORT:?required}}-$" + "{MODE:+prod}",
                input));
        assertEquals("/app",
            ComposeInputs.defaults("$" + "{EMPTY:-/app}", input));
        assertEquals("", ComposeInputs.defaults("$" + "{EMPTY-/app}", input));
        assertEquals("8080", ComposeInputs.defaults("$PORT", input));
        assertEquals("8080",
            ComposeInputs.defaults("$" + "{PORT:-$" + "{MISSING:?required}}",
                input));
        String git =
            "https://example.org/app/svc.git#" +
            "a".repeat(40) +
            ":service/prod";
        assertTrue(ComposeInputs.git(git));
        assertFalse(ComposeInputs.git(git + "/.."));
    }

    @Test
    void refusesImplicitAndSecretBuildInputs() {
        for (String item : List.of("TOKEN=hidden",
            "VERSION",
            "HTTP_PROXY=hidden",
            "VERSION=$HOME",
            "VERSION=${SECRET:-hidden}",
            "KEY=hidden")) {
            Container app = inspect("services: {web: {build: {args: ['" + item + "']}}}",
                true);
            assertFalse(app.checks().isEmpty());
            assertFalse(app.toString().contains("hidden"));
        }
    }

    @Test
    void rebindsPortAndInterpreterForNewCommitWithoutChangingOriginal() {
        String original =
            "FROM python:3.12\nWORKDIR /srv\nCOPY main.py .\nENV PORT=8080\nEXPOSE 8080\nCMD [\"python3\",\"main.py\"]";
        Container before = inspect(original, false);
        String next = original
            .replace("main.py", "backend.py")
            .replace("8080", "9191")
            .replace("/srv", "/app");
        Container after = inspect(next, false);
        BuildPipelineDto base = base(before, false);
        BuildPipelineDto changed = WorkflowAdaptation.derive(base,
            report(after, false));
        assertTrue(changed.packageInfo().contains("adminport=\"9191\""));
        assertTrue(changed.serviceScript().contains("PORT=9191"));
        assertTrue(changed
                .stages()
                .getFirst()
                .command()
                .contains(after.digest() + " app backend.py --runtime python"));
        assertTrue(base.serviceScript().contains("PORT=8080"));
        assertThrows(UpstreamException.class, () ->
            WorkflowAdaptation.derive(base,
                report(inspect(next.replace("FROM python", "FROM other"), false),
                    false)));
    }

    @Test
    void adaptsCompatiblePatchAndRecognizesSimpleForegroundLaunchers() {
        String text =
            "FROM python:3.12.4-slim\nWORKDIR /srv\nEXPOSE 8080\nCMD [\"sh\",\"-c\",\"exec python3 -u main.py --host 0.0.0.0 --port 8080\"]";
        Container before = inspect(text, false);
        assertEquals(List.of("PYTHONUNBUFFERED=1"),
            before.nativeLaunch().environment());
        assertEquals(List.of("--host 0.0.0.0", "--port 8080"),
            before.nativeLaunch().arguments());
        BuildPipelineDto pipeline = base(before, false);
        Container patch = inspect(text.replace("3.12.4", "3.12.5"), false);
        assertTrue(WorkflowAdaptation.derive(pipeline, report(patch, false))
                .stages()
                .getFirst()
                .command()
                .contains(patch.digest()));
        assertThrows(UpstreamException.class, () ->
            WorkflowAdaptation.derive(pipeline,
                report(inspect(text.replace("3.12.4", "3.13.0"), false), false)));
        assertNull(inspect(text.replace("exec python3", "exec $RUNTIME"),
                false).nativeLaunch());
        assertNull(inspect(text.replace("main.py", "main.py; id"),
                false).nativeLaunch());
    }

    @Test
    void parsesSimpleShellCommandsAndRefreshesGeneratedLaunchArguments() {
        String source =
            "FROM python:3.12\nWORKDIR /srv\nEXPOSE 8080\nCMD python3 -Bu main.py --port 8080";
        Container before = inspect(source, false);
        assertEquals("python", before.nativeLaunch().runtime());
        assertEquals(List.of("PYTHONUNBUFFERED=1", "PYTHONDONTWRITEBYTECODE=1"),
            before.nativeLaunch().environment());
        String next = source
            .replace("--port 8080", "--port=8080")
            .replace("8080", "9191");
        assertThrows(UpstreamException.class, () ->
            WorkflowAdaptation.derive(base(before, false),
                report(inspect(source + " --host 0.0.0.0", false), false)));
        BuildPipelineDto derived = WorkflowAdaptation.derive(base(before, false),
            report(inspect(next, false), false));
        assertTrue(derived
                .serviceScript()
                .contains("'exec env PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1 ./sspks-run --port=9191'"));
        Container node = inspect("FROM node\nWORKDIR /app\nEXPOSE 8080\nENV NODE_ENV=production PORT=8080\nCMD node main.js",
            false);
        assertEquals(List.of("NODE_ENV=production", "PORT"),
            node.nativeLaunch().environment());
        assertEquals("java",
            inspect("FROM java\nWORKDIR /app\nCMD java -jar app.jar", false)
                .nativeLaunch()
                .runtime());
        for (String invalid : List.of("CMD node main.js && exit 1",
            "CMD python3 $FILE",
            "ENTRYPOINT exec ./server\nCMD [\"serve\"]",
            "ENTRYPOINT [\"node\"]\nCMD main.js",
            "ENV NODE_ENV=production SECRET=foo\nCMD node main.js")) {
            assertNull(inspect("FROM base\nWORKDIR /app\n" + invalid,
                    false).nativeLaunch());
        }
    }

    @Test
    void composeKeepsDataSourceWhileRebindingTargets() {
        String yaml =
            "services:\n  web:\n    image: example/web:1.2.3\n    ports:\n      - \"8080:80\"\n    volumes:\n      - ./data:/old";
        BuildPipelineDto base = base(inspect(yaml, true), true);
        String updated = yaml
            .replace("8080:80", "9191:90")
            .replace("/old", "/new");
        BuildPipelineDto result = WorkflowAdaptation.derive(base,
            report(inspect(updated, true), true));
        assertTrue(result.serviceScript().contains("127.0.0.1:9191"));
        for (String unsafe : List.of(updated.replace("9191", "22"),
            updated.replace("./data", "./another"),
            updated + "\n    privileged: true")) {
            assertThrows(UpstreamException.class, () ->
                WorkflowAdaptation.derive(base,
                    report(inspect(unsafe, true), true)));
        }
    }

    private UpstreamAnalysisDto report(Container item, boolean compose) {
        return new UpstreamAnalysisDto("b".repeat(40),
            List.of(),
            List.of(),
            List.of(),
            true,
            List.of(),
            compose ? List.of(item.file()) : List.of(),
            true,
            List.of(item),
            true,
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            false,
            0,
            List.of());
    }

    private BuildPipelineDto base(Container item, boolean compose) {
        String command =
            "# sspks-cache=project\npython3 -I /sspks-" +
            (compose ? "compose" : "native") +
            ".py " +
            item.file() +
            " " +
            item.digest() +
            (compose ? "" : " srv main.py --runtime python --bundle-runtime") +
            " --compatible " +
            item.compatibleDigest() +
            "\n# sspks-adapt=" +
            "a".repeat(40) +
            ":" +
            item.adaptationDigest();
        BuildPipelineStageDto stage = new BuildPipelineStageDto("app",
            "image",
            ".",
            command,
            "out",
            "buildkit-shell",
            "app",
            List.of(),
            null);
        String info = "adminport=\"8080\"\n";
        return new BuildPipelineDto("id",
            "project",
            "buildkit-shell",
            "image",
            ".",
            "out",
            info,
            compose
                ? "curl http://127.0.0.1:8080/"
                : "nohup /bin/sh -c 'exec env " +
                      (item.nativeLaunch().environment().contains("PORT")
                          ? "PORT=8080"
                          : String.join(" ",
                                item.nativeLaunch().environment())) +
                      " ./sspks-run" +
                      (item.nativeLaunch().arguments().isEmpty()
                          ? ""
                          : " " +
                            String.join(" ", item.nativeLaunch().arguments())) +
                      "' >> \"$SYNOPKG_PKGVAR/service.log\" 2>&1 </dev/null &",
            "admin",
            null,
            null,
            null,
            null,
            "app",
            14,
            List.of(stage),
            null,
            null,
            info);
    }
}
