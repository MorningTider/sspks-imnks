package com.morningtider.spk.artifact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.artifact.controller.TrustedBindingController;
import com.morningtider.spk.artifact.dto.PreparedSpk;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.dto.SpkOriginInput;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.channel.component.ChannelAccess;
import jakarta.annotation.Resource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.transaction.annotation.Transactional;

/**
 * 以真实的嵌套 SPK 和隔离数据库复现两个旧版同时在线的升级路径。
 * 迁移均由测试生成，不包含用户文件、生产数据或真实验收结论。
 */
@SpringBootTest(properties = {
        "SPK_DEFAULT_WORKFLOW_ONLY=false",
        "platform.admin-password=upgrade-contract-test",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
    })
@TestExecutionListeners({
    DependencyInjectionTestExecutionListener.class,
    TransactionalTestExecutionListener.class,
})
@Transactional
class SpkUpgradeReleaseTest {

    private static final String COMMIT = "b".repeat(40);
    private static final String VERSION = "3.13.0-10108";
    private static final String PACKAGE = "bookorbit-native";

    @TempDir
    static Path storage;

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private SqlSession session;

    @Resource
    private ObjectMapper json;

    @Resource
    private PackageStore packages;

    @Resource
    private ChannelAccess channels;

    @Resource
    private TrustedBindingController bindingController;

    @Test
    void adminSeesInstalledChecksWithoutProbeDetails() {
        JsonNode summaries = json.valueToTree(bindingController.list().getData());
        assertEquals(6, summaries.size());
        for (JsonNode summary : summaries) {
            assertEquals("BASELINE", summary.path("source").asText());
            assertEquals(6, summary.size());
        }
        assertEquals("MIGRATION",
            summaries
                .findValuesAsText("protocol")
                .stream()
                .filter("MIGRATION"::equals)
                .findFirst()
                .orElseThrow());
    }

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("SPK_ACCEPTANCE_BASELINE", () ->
            Path.of("../worker/tests/fixtures/legacy")
                .toAbsolutePath()
                .normalize()
                .toString());
        properties.add("platform.storage", () ->
            storage.resolve("spks").toString());
        properties.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            storage.resolve("dependencies").toString());
        properties.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            storage.resolve("images").toString());
    }

    @Test
    void newIntermediateReleaseDoesNotHideOldBaselineAtApprovalOrPublication() throws Exception {
        dependency();
        legacy("3.13.0-10103", 157);
        legacy("3.13.0-10107", 158);
        String id = build("missing");
        assertEquals(ArtifactErrorCode.SPK_UPGRADE_RECEIPT_INVALID.getCode(),
            assertThrows(ArtifactException.class, () ->
                packages.approveFromWorkflow(id, "workflow:rules", "run")).getErrorCode());
        assertEquals("DRAFT", packages.find(id, false).getState());
        // 模拟升级服务前已通过旧审批的草稿。手工发布和工作流发布都需要重新检查。
        changeState(id, "APPROVED");
        assertEquals(ArtifactErrorCode.SPK_UPGRADE_RECEIPT_INVALID.getCode(),
            assertThrows(ArtifactException.class, () ->
                packages.state(id, "PUBLISHED", "admin")).getErrorCode());
        assertEquals(ArtifactErrorCode.SPK_UPGRADE_RECEIPT_INVALID.getCode(),
            assertThrows(ArtifactException.class, () ->
                packages.publishReviewed(packages.verifyFile(id),
                    "workflow:rules",
                    "run")).getErrorCode());
        assertEquals("APPROVED", packages.find(id, false).getState());
    }

    @Test
    void completeReceiptBindsTheOlderMigrationAndAllowsPublication() throws Exception {
        dependency();
        legacy("3.13.0-10101", 157);
        legacy("3.13.0-10102", 157);
        legacy("3.13.0-10103", 157);
        legacy("3.13.0-10107", 158);
        String id = build("covered");
        packages.approveFromWorkflow(id, "workflow:rules", "run");
        packages.state(id, "PUBLISHED", "admin");
        assertEquals("PUBLISHED", packages.find(id, false).getState());
    }

    @Test
    void changedSchemaRequiresNormalUpgradeFromLatestMatchingBaselineToo() throws Exception {
        legacy("3.13.0-10103", 157);
        legacy("3.13.0-10107", 158);
        String id = build("valid");
        assertEquals(ArtifactErrorCode.SPK_UPGRADE_RECEIPT_INVALID.getCode(),
            assertThrows(ArtifactException.class, () ->
                packages.state(id, "APPROVED", "admin")).getErrorCode());
    }

    @Test
    void noReceiptNeededForUnchangedMigrationsButNewBaselinesAreRechecked() throws Exception {
        dependency();
        legacy("3.13.0-10107", 158);
        String id = build("missing");
        packages.state(id, "APPROVED", "admin");
        legacy("3.13.0-10103", 157);
        assertEquals(ArtifactErrorCode.SPK_UPGRADE_RECEIPT_INVALID.getCode(),
            assertThrows(ArtifactException.class, () ->
                packages.state(id, "PUBLISHED", "admin")).getErrorCode());
    }

    @Test
    void channelCannotServePreGateApprovalsButPreservesPublishedDownloads() throws Exception {
        String published = legacy("3.13.0-10103", 157);
        assertEquals(published, channels.verify(published).item().getId());
        String id = build("missing");
        changeState(id, "APPROVED");
        assertEquals(ArtifactErrorCode.SPK_UPGRADE_RECEIPT_INVALID.getCode(),
            assertThrows(ArtifactException.class, () ->
                channels.verify(id)).getErrorCode());
    }

    @Test
    void newBaselineAfterBatchPrecheckBlocksApproval() throws Exception {
        String id = build("missing");
        SpkFileVerification preflight = packages.verifyForRelease(id);
        legacy("3.13.0-10103", 157);
        assertEquals(ArtifactErrorCode.SPK_UPGRADE_STALE.getCode(),
            assertThrows(ArtifactException.class, () ->
                packages.approveFromWorkflow(preflight, "workflow:rules", "run")).getErrorCode());
        assertEquals("DRAFT", packages.find(id, false).getState());
    }

    @Test
    void modifiedBaselineAfterBatchPrecheckBlocksPublication() throws Exception {
        dependency();
        String old = legacy("3.13.0-10103", 157);
        String id = build("valid");
        packages.state(id, "APPROVED", "admin");
        SpkFileVerification preflight = packages.verifyForRelease(id);
        Files.write(packages.file(old), new byte[] { 1 });
        assertEquals(ArtifactErrorCode.SPK_UPGRADE_BASE_INVALID.getCode(),
            assertThrows(ArtifactException.class, () ->
                packages.publishReviewed(preflight, "workflow:rules", "run")).getErrorCode());
        assertEquals("APPROVED", packages.find(id, false).getState());
    }

    @Test
    void changedLegacyFileCannotReuseVerifiedBaseline() throws Exception {
        dependency();
        String old = legacy("3.13.0-10103", 157);
        String id = build("valid");
        packages.state(id, "APPROVED", "admin");
        Path file = packages.file(old);
        byte[] bytes = Files.readAllBytes(file);
        bytes[bytes.length - 1] ^= 1;
        Files.write(file, bytes);
        assertEquals(ArtifactErrorCode.SPK_UPGRADE_BASE_INVALID.getCode(),
            assertThrows(ArtifactException.class, () ->
                packages.state(id, "PUBLISHED", "admin")).getErrorCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "oldSql",
            "oldTime",
            "commit",
            "version",
            "postgres",
            "required",
            "failed",
            "missingCount",
            "wrongCount",
            "invalidCount",
            "extraCount",
            "wrongBase",
            "extraBase",
            "noRuns",
            "wrongTarget",
            "wrongPrevious",
            "wrongFiles",
            "wrongSource",
            "noRetry",
            "policy",
            "inventory",
            "payload",
            "dependency",
            "migration",
            "receipt",
            "duplicate",
            "extraSql",
            "reordered",
        })
    void forgedOrIncompletePackageCannotBeApprovedManually(String fault) throws Exception {
        legacy("3.13.0-10103", 157);
        String id = build(fault);
        ArtifactErrorCode expected = switch (fault) {
            case
                "oldSql",
                "oldTime" -> ArtifactErrorCode.SPK_UPGRADE_HISTORY_CHANGED;
            case "commit" -> ArtifactErrorCode.SPK_UPGRADE_SOURCE_INVALID;
            case
                "policy",
                "inventory",
                "payload",
                "dependency",
                "migration",
                "duplicate",
                "extraSql",
                "reordered" -> ArtifactErrorCode.SPK_UPGRADE_PAYLOAD_INVALID;
            default -> ArtifactErrorCode.SPK_UPGRADE_RECEIPT_INVALID;
        };
        assertEquals(expected.getCode(),
            assertThrows(ArtifactException.class, () ->
                packages.state(id, "APPROVED", "admin")).getErrorCode());
        assertEquals("DRAFT", packages.find(id, false).getState());
    }

    private void dependency() throws Exception {
        String id = packages
            .upload(spk("postgresql18", "18.6-10020", Map.of(), ""))
            .getId();
        packages.state(id, "APPROVED", "admin");
        packages.state(id, "PUBLISHED", "admin");
    }

    private String legacy(String version, int rows) throws Exception {
        Map<String, byte[]> files = migrations(rows, "");
        files.put("acceptance-build.json",
            json.writeValueAsBytes(json
                    .createObjectNode()
                    .put("sourceCommit", COMMIT)
                    .put("packageVersion", version)
                    .put("applicationMigrationSha256", fingerprint(files))));
        String id = packages.upload(spk(PACKAGE, version, files, "")).getId();
        changeState(id, "PUBLISHED");
        return id;
    }

    private void changeState(String id, String state) {
        jdbc.update("UPDATE spk_artifacts SET state=? WHERE id=?", state, id);
        session.clearCache();
    }

    private String build(String fault) throws Exception {
        jdbc.update("""
            INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch)
            VALUES ('project','fixture','https://example.invalid/demo','TAG','v1','main')
            """);
        jdbc.update("""
            INSERT INTO spk_build_tasks(id,project_id,repository,source,ref_name,commit_sha,image,state,queued_at)
            VALUES ('job','project','https://example.invalid/demo','TAG','v1',?,'image','SUCCEEDED','now')
            """,
            COMMIT);
        Map<String, byte[]> files = migrations(158, fault);
        String migration = fingerprint(files);
        byte[] policy = "sample policy".getBytes(StandardCharsets.UTF_8);
        files.put("schema-upgrade-policy.py", policy);
        files.put("app/application", new byte[] { 1, 2, 3 });
        ObjectNode inventory = json.createObjectNode();
        ObjectNode entries = inventory.putObject("files");
        files.forEach((path, data) ->
            entries
                .putObject(path)
                .put("bytes", data.length)
                .put("sha256", DigestUtils.sha256Hex(data))
                .put("executable", false));
        byte[] manifest = json.writeValueAsBytes(inventory);
        files.put("provenance/payload.inventory.json", manifest);
        ObjectNode metadata = json
            .createObjectNode()
            .put("packageVersion", VERSION)
            .put("sourceCommit",
                "commit".equals(fault) ? "a".repeat(40) : COMMIT)
            .put("schemaUpgradePolicySha256",
                "policy".equals(fault)
                    ? "0".repeat(64)
                    : DigestUtils.sha256Hex(policy))
            .put("payloadInventorySha256",
                "inventory".equals(fault)
                    ? "0".repeat(64)
                    : DigestUtils.sha256Hex(manifest))
            .put("applicationMigrationSha256",
                "migration".equals(fault) ? "0".repeat(64) : migration);
        if (!"missing".equals(fault)) {
            byte[] receipt = report(metadata, fault);
            files.put("schema-upgrade-acceptance.json", receipt);
            metadata.put("schemaUpgradeAcceptanceSha256",
                "receipt".equals(fault)
                    ? "0".repeat(64)
                    : DigestUtils.sha256Hex(receipt));
        }
        files.put("acceptance-build.json", json.writeValueAsBytes(metadata));
        if ("payload".equals(fault)) files.put("app/application",
            new byte[] { 1, 2, 4 });
        try (PreparedSpk prepared = packages.prepare(spk(PACKAGE, VERSION, files, fault),
                null)) {
            return packages
                .storePrepared(prepared, SpkOriginInput.build("job"))
                .getId();
        }
    }

    private byte[] report(ObjectNode metadata,
        String fault) throws IOException {
        String previous = "wrongBase".equals(fault)
            ? "f".repeat(64)
            : fingerprint(migrations(157, ""));
        ObjectNode report = metadata
            .deepCopy()
            .put("kind", "native-schema-upgrade-acceptance")
            .put("passed", true)
            .put("postgresMajor", "postgres".equals(fault) ? 17 : 18);
        if ("version".equals(fault)) report.put("packageVersion",
            "3.13.0-10107");
        ArrayNode allowed = report
            .putArray("allowedPreviousMigrationSha256")
            .add(previous);
        ObjectNode counts = report
            .putObject("previousMigrationCounts")
            .put(previous, "wrongCount".equals(fault) ? 156 : 157);
        if ("invalidCount".equals(fault)) counts.put(previous, "157");
        if ("missingCount".equals(fault)) report.remove("previousMigrationCounts");
        if ("extraCount".equals(fault) || "extraBase".equals(fault)) counts.put("d".repeat(64),
            150);
        if ("extraBase".equals(fault)) allowed.add("d".repeat(64));
        ObjectNode checks = report
            .putObject("checks")
            .put("appendOnlySql", true)
            .put("isolatedPg18Migration", true)
            .put("isolatedHttpImports", true)
            .put("previousSchemaReviewed", true)
            .put("interruptedRetry", true)
            .put("healthCheck", !"failed".equals(fault));
        if ("required".equals(fault)) checks.remove("interruptedRetry");
        ArrayNode runs = report
            .putObject("evidence")
            .put("pgImage", "sha256:" + "a".repeat(64))
            .put("runnerImage", "sha256:" + "b".repeat(64))
            .putArray("runs");
        if (!"noRuns".equals(fault)) {
            runs.addObject()
                .put("previousVersion",
                    "wrongPrevious".equals(fault)
                        ? "3.13.0-10101"
                        : "3.13.0-10103")
                .put("previousMigrationSha256", previous)
                .put("previousSourceCommit",
                    "wrongSource".equals(fault) ? "a".repeat(40) : COMMIT)
                .put("previousFilesSha256",
                    "wrongFiles".equals(fault)
                        ? "0".repeat(64)
                        : priorDigest(157))
                .put("previousCount", 157)
                .put("targetCount", "wrongTarget".equals(fault) ? 157 : 158)
                .put("interruptedRetry", !"noRetry".equals(fault));
        }
        if ("covered".equals(fault)) {
            String same = fingerprint(migrations(158, ""));
            allowed.add(same);
            counts.put(same, 158);
            runs.addObject()
                .put("previousVersion", "3.13.0-10107")
                .put("previousMigrationSha256", same)
                .put("previousSourceCommit", COMMIT)
                .put("previousFilesSha256", priorDigest(158))
                .put("previousCount", 158)
                .put("targetCount", 158)
                .put("interruptedRetry", false);
        }
        return json.writeValueAsBytes(report);
    }

    private String priorDigest(int rows) throws IOException {
        StringJoiner formatted = new StringJoiner(", ", "{", "}");
        migrations(rows, "").forEach((name, bytes) ->
            formatted.add("\"%s\": {\"bytes\": %d, \"executable\": false, \"sha256\": \"%s\"}".formatted(name,
                    bytes.length,
                    DigestUtils.sha256Hex(bytes))));
        return DigestUtils.sha256Hex(formatted.toString());
    }

    private Map<String, byte[]> migrations(int count,
        String fault) throws IOException {
        Map<String, byte[]> files = new TreeMap<>();
        ObjectNode journal = json.createObjectNode();
        ArrayNode entries = journal.putArray("entries");
        for (int i = 0; i < count; i++) {
            String tag = "migration_" + i;
            entries
                .addObject()
                .put("tag", tag)
                .put("idx", i == 1 && "reordered".equals(fault) ? 0 : i)
                .put("when", i == 0 && "oldTime".equals(fault) ? 1 : i * 10);
            String sql =
                i == 0 && "oldSql".equals(fault) ? "changed" : "SELECT " + i;
            files.put("app/migrations/" + tag + ".sql",
                sql.getBytes(StandardCharsets.UTF_8));
        }
        if ("extraSql".equals(fault)) files.put("app/migrations/unlisted.sql",
            new byte[] { 1 });
        files.put("app/migrations/meta/_journal.json",
            json.writeValueAsBytes(journal));
        return files;
    }

    private String fingerprint(Map<String, byte[]> files) {
        MessageDigest digest = DigestUtils.getSha256Digest();
        files.forEach((name, bytes) -> {
            digest.update(name.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(DigestUtils.sha256(bytes));
        });
        return HexFormat.of().formatHex(digest.digest());
    }

    private MockMultipartFile spk(String name,
        String version,
        Map<String, byte[]> files,
        String fault) throws IOException {
        String info = """
        package="%s"
        version="%s"
        arch="x86_64"
        os_min_ver="7.0-40000"
        """.formatted(name, version);
        if (PACKAGE.equals(name) && !"dependency".equals(fault)) info +=
            "install_dep_packages=\"postgresql18>=18.6-10020\"\n";
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(payload);
            TarArchiveOutputStream tar = new TarArchiveOutputStream(gzip)) {
            for (Map.Entry<String, byte[]> file : files.entrySet()) {
                entry(tar, file.getKey(), file.getValue());
            }
            if ("duplicate".equals(fault)) entry(tar,
                "./acceptance-build.json",
                files.get("acceptance-build.json"));
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(bytes)) {
            entry(tar, "INFO", info.getBytes(StandardCharsets.UTF_8));
            entry(tar, "package.tgz", payload.toByteArray());
        }
        return new MockMultipartFile("file", bytes.toByteArray());
    }

    private void entry(TarArchiveOutputStream tar,
        String name,
        byte[] data) throws IOException {
        TarArchiveEntry entry = new TarArchiveEntry(name);
        entry.setSize(data.length);
        tar.putArchiveEntry(entry);
        tar.write(data);
        tar.closeArchiveEntry();
    }
}
