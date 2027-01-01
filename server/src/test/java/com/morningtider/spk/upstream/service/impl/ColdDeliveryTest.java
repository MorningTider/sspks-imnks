package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.support.SpkInspector;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

/** 独立核对 Worker 从零试构建的来源、包体、阶段和运行证据。 */
@EnabledIfEnvironmentVariable(named = "SPK_COLD_DELIVERY", matches = ".+")
class ColdDeliveryTest {

    private static final List<String> STAGES = List.of("fetching",
        "planning",
        "preparing",
        "ready",
        "building",
        "packaging",
        "verifying",
        "passed");
    private final ObjectMapper mapper = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

    /**
     * 将批次汇总逐条关联到输入清单、实际提交、依赖准备记录、制品和运行日志。
     *
     * @param inspection Git 分析专用临时目录，保证不向试验源码目录写入分析结果
     * @throws Exception 读取证据、检查 Git 提交或解析制品失败
     */
    @Test
    void verifyWorkerBatch(@TempDir Path inspection) throws Exception {
        Path root = Path.of(System.getenv("SPK_COLD_DELIVERY")).toRealPath();
        JsonNode batch = read(root, "result.json");
        JsonNode manifest = read(root, "batch.json");
        for (String field : List.of("id",
            "worker",
            "catalog",
            "platform",
            "started")) {
            assertEquals(manifest.required(field),
                batch.required(field),
                field);
        }
        assertTrue(batch.required("id").asText().matches("[a-f0-9]{32}"));
        assertTrue(batch.required("worker").asText().matches("[a-f0-9]{64}"));
        assertTrue(batch.required("sameWorker").asBoolean());
        JsonNode inputs = read(root.getParent(), "projects.json");
        JsonNode projects = batch.required("projects");
        assertTrue(inputs.isArray() && !inputs.isEmpty());
        assertTrue(projects.isArray());
        assertEquals(inputs.size(), projects.size());
        assertEquals(inputs.size(), batch.required("passed").asInt());

        HttpsGitVersionLookup git = new HttpsGitVersionLookup();
        ReflectionTestUtils.setField(git, "httpsProxy", "");
        ReflectionTestUtils.setField(git, "caFile", "");
        Set<String> identities = new HashSet<>();
        Set<String> proofs = new HashSet<>();
        for (int i = 0; i < projects.size(); i++) {
            JsonNode row = projects.get(i);
            JsonNode input = inputs.get(i);
            String repo = input.isTextual()
                ? input.asText()
                : input.required("repository").asText();
            String ref = input.path("ref").asText("HEAD");
            Path directory = root.resolve(String.format(Locale.ROOT, "%03d", i + 1));
            assertEquals(i + 1, row.required("index").asInt(), repo);
            assertEquals(repo, row.required("repository").asText());
            assertEquals(ref, row.required("ref").asText(), repo);
            assertEquals("passed", row.required("state").asText(), repo);
            assertEquals(row, read(directory, "result.json"), repo);
            JsonNode source = read(directory, "source.json");
            JsonNode plan = read(directory, "plan.json");
            JsonNode prepared = read(directory, "prepared.json");
            for (String field : List.of("repository", "ref", "commit")) {
                assertEquals(row.required(field),
                    source.required(field),
                    field);
            }
            for (String field : List.of("entry", "image", "versions")) {
                assertEquals(row.required(field), plan.required(field), field);
            }
            assertEquals(row.required("modules"),
                prepared.required("modules"),
                repo);
            verifyTimeline(batch, row, source, prepared);
            verifyCommit(git,
                directory.resolve("source"),
                inspection.resolve("checkout-" + i),
                source);
            verifyPackage(directory, row, identities);
            verifyLogs(directory, row, proofs);
        }
    }

    private JsonNode read(Path directory, String filename) throws IOException {
        return mapper.readTree(directory.resolve(filename).toFile());
    }

    private static double timestamp(JsonNode data, String key) {
        JsonNode node = data.required(key);
        assertTrue(node.isNumber() &&
                Double.isFinite(node.doubleValue()) &&
                node.doubleValue() > 0,
            key);
        return node.doubleValue();
    }

    private static void verifyTimeline(JsonNode batch,
        JsonNode row,
        JsonNode source,
        JsonNode prepared) {
        String repo = row.required("repository").asText();
        JsonNode events = row.required("events");
        assertTrue(events.isArray(), repo);
        assertEquals(STAGES.size(), events.size(), repo);
        double previous = timestamp(batch, "started");
        for (int i = 0; i < STAGES.size(); i++) {
            JsonNode event = events.get(i);
            String stage = STAGES.get(i);
            assertEquals(stage, event.required("state").asText(), repo);
            double time = timestamp(event, "time");
            assertTrue(previous <= time, repo + " " + stage);
            if ("preparing".equals(stage)) {
                double received = timestamp(source, "received");
                assertTrue(previous <= received && received <= time,
                    repo + " source.json");
            }
            if ("ready".equals(stage)) {
                double finished = timestamp(prepared, "finished");
                assertTrue(previous <= finished && finished <= time,
                    repo + " prepared.json");
            }
            previous = time;
        }
        assertTrue(previous <= timestamp(batch, "finished"), repo);
    }

    private static void verifyCommit(HttpsGitVersionLookup git,
        Path checkout,
        Path inspection,
        JsonNode source) throws IOException, InterruptedException {
        String commit = source.required("commit").asText();
        String ref = source.required("ref").asText();
        assertTrue(commit.matches("[0-9a-f]{40}"));
        if (!"HEAD".equals(ref)) {
            assertEquals(ref, commit);
        }
        Path objects = checkout.resolve(".git");
        assertTrue(Files.notExists(objects.resolve("objects/info/alternates")));
        assertEquals(commit, Files.readString(objects.resolve("HEAD")).strip());
        assertTrue(Files.readString(objects.resolve("FETCH_HEAD")).startsWith(commit + "\t"));
        // inspectCommit 在当前目录生成 build-files，独立指针可避免覆盖仓库中的同名文件。
        Files.createDirectory(inspection);
        Files.writeString(inspection.resolve(".git"),
            "gitdir: " + objects.toRealPath() + "\n");
        HttpsGitVersionLookup.BuildFiles files = git.inspectCommit(inspection,
            commit,
            null);
        assertFalse(files.regularPaths().isEmpty(), commit);
    }

    private static void verifyPackage(Path directory,
        JsonNode row,
        Set<String> identities) throws Exception {
        Path spk = directory.resolve("trial.spk");
        String id = SpkInspector.inspectForStorage(spk).fields().get("package");
        assertTrue(identities.add(id), id);
        assertEquals(row.required("packageId").asText(), id);
        assertEquals(row.required("bytes").asLong(), Files.size(spk));
        assertEquals(row.required("sha256").asText(), sha256(spk));
    }

    private static void verifyLogs(Path directory,
        JsonNode row,
        Set<String> proofs) throws Exception {
        String repo = row.required("repository").asText();
        Path runtime = directory.resolve("runtime.log");
        assertEquals(row.required("buildLog").asText(),
            sha256(directory.resolve("build.log")),
            repo);
        assertEquals(row.required("runtimeLog").asText(),
            sha256(runtime),
            repo);
        String proof = row.required("proof").asText();
        assertTrue(proof.matches("SPK-PROBE-[0-9a-f]{32}"), repo);
        assertTrue(proofs.add(proof), repo);
        // 应用可能输出非 UTF-8 字节，按单字节编码逐行核对独立的 ASCII 完成标记。
        try (Stream<String> lines = Files.lines(runtime,
                StandardCharsets.ISO_8859_1)) {
            assertEquals(List.of(proof),
                lines
                    .filter(line -> line.startsWith("SPK-PROBE-"))
                    .limit(2)
                    .toList(),
                repo);
        }
        if (row.hasNonNull("dependencyLog")) {
            assertEquals(row.get("dependencyLog").asText(),
                sha256(directory.resolve("dependencies.log")),
                repo);
        }
    }

    private static String sha256(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (DigestOutputStream output = new DigestOutputStream(OutputStream.nullOutputStream(),
                digest)) {
            Files.copy(path, output);
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
