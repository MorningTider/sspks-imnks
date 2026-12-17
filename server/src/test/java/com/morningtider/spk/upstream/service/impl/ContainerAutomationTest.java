package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto.Container;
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
        assertEquals("node",
            inspect("FROM node\nWORKDIR /app\nCMD [\"node\",\"main.js\"]",
                false)
                .nativeLaunch()
                .runtime());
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
}
