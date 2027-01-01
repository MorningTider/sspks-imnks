package com.morningtider.spk.build.scheduling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 长任务的本地资源报告只消费一次，观察失败不影响续租。
 */
class PythonResourceSampleTest {

    @Test
    void catalogProtocolRequiresAnExplicitRegularMarker(@TempDir Path exchange) throws IOException {
        Path legacy = Files.writeString(exchange.resolve("dependency-catalog"),
            "1");
        Path v2 = exchange.resolve("dependency-catalog-v2");
        assertTrue(PythonBuildExecutor.hasMarker(legacy));
        assertFalse(PythonBuildExecutor.hasMarker(v2));
        Files.writeString(v2, "10");
        assertFalse(PythonBuildExecutor.hasMarker(v2));
        Files.writeString(v2, "1");
        assertTrue(PythonBuildExecutor.hasMarker(v2));
        Path link = Files.createSymbolicLink(exchange.resolve("marker-link"),
            v2);
        assertFalse(PythonBuildExecutor.hasMarker(link));
    }

    @Test
    void processReadingsAreOptionalAndSeparateFromHostReports(@TempDir Path exchange) throws IOException {
        Path report = exchange.resolve("process.json");
        String body = "{\"cpuPercent\":73.5,\"rssBytes\":4096}";
        assertNull(PythonBuildExecutor.readProcessSample(exchange));
        Files.writeString(report, body);
        assertNull(PythonBuildExecutor.readResources(exchange));
        assertEquals(73.5,
            PythonBuildExecutor.readProcessSample(exchange).cpuPercent());
        assertNull(PythonBuildExecutor.readProcessSample(exchange));
        Files.writeString(report, body + " ".repeat(256));
        assertNull(PythonBuildExecutor.readProcessSample(exchange));
        Files.createSymbolicLink(report,
            Files.writeString(exchange.resolve("other"), body));
        assertNull(PythonBuildExecutor.readProcessSample(exchange));
    }

    @Test
    void samplesAreConsumedOnlyOnceAndInvalidReportsAreIgnored(@TempDir Path exchange) throws IOException {
        Path report = exchange.resolve("resources.json");
        String body =
            "{\"hostId\":\"" +
            "a".repeat(64) +
            "\",\"os\":\"macos\",\"taskCpuMillis\":1500}";
        assertNull(PythonBuildExecutor.readResources(exchange));
        Files.writeString(report, body);
        assertEquals(1500,
            PythonBuildExecutor.readResources(exchange).taskCpuMillis());
        assertNull(PythonBuildExecutor.readResources(exchange));
        Files.writeString(report, "{");
        assertNull(PythonBuildExecutor.readResources(exchange));
        Files.writeString(report, body + " ".repeat(2048));
        assertNull(PythonBuildExecutor.readResources(exchange));
        Files.createSymbolicLink(report,
            Files.writeString(exchange.resolve("foreign"), body));
        assertNull(PythonBuildExecutor.readResources(exchange));
    }
}
