package com.morningtider.spk.artifact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.artifact.component.SpkUpgradeRelease;
import com.morningtider.spk.artifact.controller.TrustedBindingController;
import com.morningtider.spk.artifact.dto.BindingDetail;
import com.morningtider.spk.artifact.dto.ManagedAcceptance;
import com.morningtider.spk.artifact.dto.PreparedSpk;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.dto.SpkOriginInput;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.TrustedBindingService;
import com.morningtider.spk.channel.component.ChannelAccess;
import com.morningtider.spk.verification.mapper.VerificationMapper;
import jakarta.annotation.Resource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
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
            assertEquals(8, summary.size());
            assertEquals(1, summary.path("activeRevision").asInt());
            assertEquals(1, summary.path("latestRevision").asInt());
        }
        assertEquals("MIGRATION",
            summaries
                .findValuesAsText("protocol")
                .stream()
                .filter("MIGRATION"::equals)
                .findFirst()
                .orElseThrow());
    }

    @Resource
    private TrustedBindingService rules;

    @Resource
    private SpkUpgradeRelease release;

    @Test
    void revisionsAreIsolatedApprovedAndRestoredAsAuditedCopies() {
        String key = "MoviePilot";
        BindingDetail initial = rules.read(key, null);
        assertEquals(1, initial.activeRevision());
        assertEquals(6, rules.snapshot().rules().size());
        assertTrue(rules
                .snapshot()
                .rules()
                .stream()
                .allMatch(item -> item.values().isEmpty()));
        for (ManagedAcceptance.Rule rule : rules.snapshot().rules()) {
            BindingDetail item = rules.read(rule.packageId(), null);
            assertTrue(!item.fields().isEmpty());
            assertEquals(item.fields().size(), item.values().size());
        }
        String field = "/profile/aliases/python";
        ObjectNode values = initial.values().deepCopy();
        assertTrue(values.has(field));
        assertThrows(ArtifactException.class, () ->
            rules.save(key,
                1,
                values.deepCopy().put("/profile/shell", true),
                "author"));
        assertThrows(ArtifactException.class, () ->
            rules.save(key,
                1,
                values.deepCopy().put(field, "../python"),
                "author"));
        values.put(field, "alt_runtime/target/bin/python3");
        BindingDetail draft = rules.save(key, 1, values, "author");
        assertEquals(2, draft.latestRevision());
        assertEquals(1, draft.activeRevision());
        assertTrue(rules
                .snapshot()
                .rules()
                .stream()
                .allMatch(item -> item.values().isEmpty()));
        assertThrows(ArtifactException.class, () ->
            rules.save(key, 1, values, "other"));
        assertThrows(ArtifactException.class, () ->
            rules.restore(key, 2, 2, "other"));
        assertEquals(2, rules.approve(key, 2, "reviewer").activeRevision());
        assertThrows(ArtifactException.class, () ->
            rules.approve(key, 2, "other"));
        ManagedAcceptance first = rules.snapshot();
        assertEquals(1,
            first
                .rules()
                .stream()
                .filter(row -> !row.values().isEmpty())
                .count());
        assertEquals("alt_runtime/target/bin/python3",
            first
                .rules()
                .stream()
                .filter(row -> row.packageId().equals(key))
                .findFirst()
                .orElseThrow()
                .values()
                .get(field)
                .asText());
        BindingDetail restored = rules.restore(key, 1, 2, "operator");
        assertEquals(2, restored.activeRevision());
        assertEquals(3, restored.latestRevision());
        assertEquals(initial.values(), restored.values());
        assertEquals(1L, restored.history().getFirst().restoredFrom());
        assertEquals("reviewer", restored.history().get(1).approvedBy());
        assertEquals(values, rules.read(key, 2L).values());
        assertEquals(3, rules.approve(key, 3, "reviewer").activeRevision());
        assertTrue(rules
                .snapshot()
                .rules()
                .stream()
                .allMatch(item -> item.values().isEmpty()));
        assertThrows(ArtifactException.class, () -> rules.read("absent", null));
    }

    @Test
    void olderDraftCannotBeApprovedAfterAnotherRevisionAndConfigurationCannotDisappear() {
        String key = "siyuan-native";
        ObjectNode values = rules.read(key, null).values().deepCopy();
        rules.save(key, 1, values.put("/profile/http/port", 19888), "one");
        rules.save(key, 2, values.put("/profile/http/port", 19889), "two");
        assertThrows(ArtifactException.class, () ->
            rules.approve(key, 2, "reviewer"));
        assertEquals(1, rules.read(key, null).activeRevision());
        assertEquals(3, rules.approve(key, 3, "reviewer").activeRevision());
        jdbc.update("DELETE FROM spk_trusted_binding_revisions WHERE package_id=?",
            key);
        session.clearCache();
        assertThrows(ArtifactException.class, () -> rules.snapshot());
    }

    @Test
    void approvedContractChangesInvalidateOldClaimsAndCachedReleaseEvidence() throws Exception {
        dependency();
        legacy("3.13.0-10107", 158);
        String id = build("missing");
        Path directory = storage.resolve("spks");
        SpkArtifactDto artifact = packages.find(id, false);
        SpkUpgradeRelease.Check check = release.require(artifact, directory);
        assertEquals(1, check.revision());
        rules.claim("job");
        rules.verifyClaim("job", PACKAGE);
        ObjectNode changed = rules.read(PACKAGE, null).values().deepCopy();
        changed.put("/contract/metadata", "different.json");
        rules.save(PACKAGE, 1, changed, "owner");
        release.recheck(artifact, directory, check);
        rules.approve(PACKAGE, 2, "reviewer");
        assertEquals(ArtifactErrorCode.BINDING_RECHECK.getCode(),
            assertThrows(ArtifactException.class, () ->
                rules.verifyClaim("job", PACKAGE)).getErrorCode());
        rules.verifyClaim("job", "MoviePilot");
        assertEquals(ArtifactErrorCode.SPK_UPGRADE_STALE.getCode(),
            assertThrows(ArtifactException.class, () ->
                release.recheck(artifact, directory, check)).getErrorCode());
        assertThrows(ArtifactException.class, () ->
            release.require(artifact, directory));
        rules.restore(PACKAGE, 1, 2, "owner");
        rules.approve(PACKAGE, 3, "reviewer");
        assertEquals(ArtifactErrorCode.BINDING_EVIDENCE.getCode(),
            assertThrows(ArtifactException.class, () ->
                release.require(artifact, directory)).getErrorCode());
        rules.claim("job");
        jdbc.update("UPDATE spk_build_tasks SET artifact_id=? WHERE id='job'",
            id);
        session.clearCache();
        assertEquals(3, release.require(artifact, directory).revision());
        rules.verifyClaim("job", PACKAGE);
    }

    @Test
    void workerConsumesJavaLeaseAndRestoresLocalDeclarationsAfterward() throws Exception {
        ObjectNode application = rules
            .read("MoviePilot", null)
            .values()
            .deepCopy();
        application.put("/profile/aliases/python",
            "alt_runtime/target/bin/python3");
        rules.save("MoviePilot", 1, application, "owner");
        rules.approve("MoviePilot", 2, "reviewer");
        ObjectNode migration = rules.read(PACKAGE, null).values().deepCopy();
        migration.put("/contract/metadata", "new-record.json");
        rules.save(PACKAGE, 1, migration, "owner");
        rules.approve(PACKAGE, 2, "reviewer");
        Path worker = Path.of("../worker").toRealPath();
        String exercise = """
        import sys, json
        from pathlib import Path
        sys.path.insert(0, sys.argv[1])
        from sspks.config import registry
        registry.BUNDLED = Path(sys.argv[1]) / 'tests/fixtures/legacy'
        original = registry.load_config()
        with registry.lease_file(json.load(sys.stdin)):
            contracts, groups = registry.load_config()
            alias = groups['bindings']['MoviePilot']
            assert groups['profiles'][alias]['aliases']['alt_runtime/target/bin/python3'] == 'python'
            assert contracts['bookorbit-native']['metadata'] == 'new-record.json'
        assert registry.load_config() == original
        """;
        ProcessBuilder command = new ProcessBuilder("python3",
            "-IB",
            "-c",
            exercise,
            worker.toString());
        command
            .environment()
            .keySet()
            .removeIf(name -> name.startsWith("SPK_"));
        Process process = command.redirectErrorStream(true).start();
        try (OutputStream input = process.getOutputStream()) {
            json.writeValue(input, rules.snapshot());
        }
        String output = new String(process.getInputStream().readAllBytes(),
            StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output);
    }

    @Resource
    private VerificationMapper reports;

    @Test
    void ordinaryBindingRequiresFreshEvidenceAndCannotUseAnotherPackageOrDigest() throws Exception {
        String id = build("missing");
        SpkArtifactDto artifact = packages.find(id, false);
        String key = "siyuan-native";
        artifact.setPackageId(key);
        Path directory = storage.resolve("spks");
        SpkUpgradeRelease.Check check = release.require(artifact, directory);
        rules.save(key,
            1,
            rules.read(key, null).values().put("/profile/http/port", 19888),
            "admin");
        release.recheck(artifact, directory, check);
        rules.approve(key, 2, "admin");
        assertThrows(ArtifactException.class, () ->
            release.recheck(artifact, directory, check));
        assertThrows(ArtifactException.class, () ->
            release.require(artifact, directory));
        jdbc.update("""
            INSERT INTO spk_verification_reports(id,project_id,artifact_id,sha256,revision,actor,created_at,status,message,ai_status,report_json)
            VALUES ('reaudit','project',?,?,0,'owner',100,'PASSED','ok','OFF','{}')
            """,
            id,
            artifact.getSha256());
        reports.pinBinding("reaudit", key, 2L);
        checkFreshReport(artifact, directory);
    }

    private void checkFreshReport(SpkArtifactDto artifact, Path directory) {
        SpkUpgradeRelease.Check verified = release.require(artifact, directory);
        assertEquals(2L, verified.revision());
        release.recheck(artifact, directory, verified);
        artifact.setSha256("d".repeat(64));
        assertThrows(ArtifactException.class, () ->
            release.require(artifact, directory));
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
