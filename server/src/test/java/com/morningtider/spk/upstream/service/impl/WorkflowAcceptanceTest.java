package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.acceptance.dto.AcceptanceStatus;
import com.morningtider.spk.acceptance.exception.AcceptanceErrorCode;
import com.morningtider.spk.acceptance.exception.AcceptanceException;
import com.morningtider.spk.acceptance.service.AcceptanceService;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.channel.component.ChannelAccess;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalDecision;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.NodeRun;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import jakarta.annotation.Resource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 真实工作流、审批和发布事务，测试验收队列仅返回受控状态，不涉及设备连接。
 */
@SpringBootTest(properties = {
        "platform.admin-password=upstream-acceptance-test",
        "platform.repository-base-url=https://repo.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "SPK_DEFAULT_WORKFLOW_ONLY=false",
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
    })
@AutoConfigureMockMvc
@TestExecutionListeners({
    DependencyInjectionTestExecutionListener.class,
    TransactionalTestExecutionListener.class,
})
@Transactional
@Import(WorkflowAcceptanceTest.Configuration.class)
class WorkflowAcceptanceTest {

    private static final byte[] ICON = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAEAAAABACAYAAACqaXHeAAAAmUlEQVR4nO3QMREAIBDAsNeAOSTgXwHIyECH7L3OOvv+bHSA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AHaAwJx8aUlCh4YAAAAAElFTkSuQmCC");

    @TempDir
    static Path storage;

    @Resource
    private ChannelAccess channels;

    @Resource
    private SqlSession session;

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private MockMvc mvc;

    @Resource
    private ObjectMapper json;

    @Resource
    private PackageStore packages;

    @Resource
    private UpstreamWorkflowService workflow;

    @Resource
    private Queue queue;

    private SpkArtifactDto artifact;
    private String project;
    private String run;
    private static final String POLICY = """
    {"deviceId":"test-nas","mode":"INSTALL","dataPaths":[],"timeoutSeconds":120}
    """.strip();

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("platform.storage", () ->
            storage.resolve("spks").toString());
        properties.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            storage.resolve("dependencies").toString());
        properties.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            storage.resolve("images").toString());
    }

    @BeforeEach
    void project() throws Exception {
        queue.state = "WAITING";
        queue.fresh = true;
        queue.jobs.clear();
        queue.cancelled.clear();
        queue.checks.clear();
        queue.validated = null;
        byte[] body = mvc
            .perform(post("/api/admin/upstream/projects")
                    .with(user("admin").roles("ADMIN"))
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"name":"Acceptance test","source":"WORKSPACE","repository":""}
                        """))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
        project = json.readTree(body).path("data").path("id").asText();
        artifact = packages.upload(file("1.0-1", "x86_64"), "admin");
    }

    private ArrayNode steps() throws Exception {
        ArrayNode steps = (ArrayNode) json.readTree("""
            [{"id":"draft","kind":"RESOURCE","value":"UPLOAD","after":[],
              "values":{"inputs":[{"name":"artifactId","type":"STRING","literal":"%s"}],"outputs":[]}},
             {"id":"verify","kind":"VERIFY_SPK","value":"7.4-90080","after":["draft"]},
             {"id":"nas","kind":"DEVICE_ACCEPTANCE","name":"实机验证","after":["verify"],"input":"verify"},
             {"id":"approval","kind":"APPROVAL","after":["nas"]},
             {"id":"publish","kind":"PUBLISH","after":["approval"]}]
             """.formatted(artifact.getId()));
        ((ObjectNode) steps.get(2)).put("value", POLICY);
        return steps;
    }

    private UpstreamWorkflowDto draft(ArrayNode steps) throws Exception {
        ObjectNode body = json.createObjectNode().put("scheduled", false);
        body.set("steps", steps);
        return json.treeToValue(body, UpstreamWorkflowDto.class);
    }

    private void start(ArrayNode steps) throws Exception {
        workflow.save(project, draft(steps), "admin");
        assertEquals(POLICY, queue.validated);
        run = workflow
            .startForEvent(project, UUID.randomUUID().toString())
            .id();
        for (int i = 0; i < 3; i++) workflow.executeNext();
    }

    private NodeRun node(String id) {
        return workflow
            .readRun(project, run)
            .nodes()
            .stream()
            .filter(step -> step.id().equals(id))
            .findFirst()
            .orElseThrow();
    }

    private void wake(String id) {
        jdbc.update("UPDATE upstream_workflow_runtime SET nodes_json=json_set(nodes_json, ?, 0) WHERE run_id=?",
            "$." + id + ".readyAt",
            run);
        jdbc.update("UPDATE upstream_workflow_runs SET available_at=0 WHERE id=?",
            run);
        session.clearCache();
        workflow.executeNext();
    }

    private void approve() {
        workflow.decide(project,
            run,
            "approval",
            "admin",
            new ApprovalDecision(true, "验证通过"));
    }

    @Test
    void schedulerWaitsForPassThenRechecksAssignedEvidenceAtApprovalAndPublication() throws Exception {
        start(steps());
        assertEquals("WAITING", node("nas").state());
        assertEquals("PENDING", node("approval").state());
        assertEquals(artifact.getId(), node("nas").artifactId());
        wake("nas");
        assertEquals(1, node("nas").attempts());
        assertEquals("WAITING", node("nas").state());
        queue.state = "PASSED";
        wake("nas");
        assertEquals("SUCCEEDED", node("nas").state());
        assertEquals(Set.of(new Evidence(run, "nas", artifact.getId(), POLICY)),
            queue.jobs);
        workflow.executeNext();
        assertEquals("WAITING", node("approval").state());
        assertEquals("SUCCEEDED",
            workflow
                .approvalTask(project, run, "approval", "admin")
                .artifacts()
                .getFirst()
                .deviceChecks()
                .getFirst()
                .state());
        int before = queue.checks.size();
        approve();
        assertEquals("APPROVED",
            packages.find(artifact.getId(), false).getState());
        assertEquals(before + 1, queue.checks.size());
        workflow.executeNext();
        assertEquals(before + 2, queue.checks.size());
        assertEquals("SUCCEEDED", node("publish").state());
        assertEquals("PUBLISHED",
            packages.find(artifact.getId(), false).getState());
    }

    @Test
    void staleEvidenceStopsManualApprovalAndDoesNotBecomeAWorkflowDecision() throws Exception {
        queue.state = "PASSED";
        start(steps());
        workflow.executeNext();
        queue.fresh = false;
        assertThrows(AcceptanceException.class, this::approve);
        assertEquals("WAITING", node("approval").state());
        assertEquals("DRAFT",
            packages.find(artifact.getId(), false).getState());
    }

    @Test
    void expiredEvidenceAfterAutomaticApprovalBlocksRelease() throws Exception {
        ArrayNode graph = steps();
        ((ObjectNode) graph.get(3))
            .putObject("settings")
            .putObject("approval")
            .put("mode", "AUTO")
            .put("packageId", "fixture");
        queue.state = "PASSED";
        start(graph);
        workflow.executeNext();
        assertEquals("APPROVED",
            packages.find(artifact.getId(), false).getState());
        queue.fresh = false;
        workflow.executeNext();
        assertEquals("FAILED", node("publish").state());
        assertEquals("APPROVED",
            packages.find(artifact.getId(), false).getState());
    }

    @Test
    void failedDeviceActionCannotBeReplayedAndCancellationStopsTheQueue() throws Exception {
        start(steps());
        queue.state = "FAILED";
        wake("nas");
        assertEquals("FAILED", workflow.readRun(project, run).state());
        assertEquals(UpstreamErrorCode.WORKFLOW_ACCEPTANCE_RESTART.getCode(),
            assertThrows(UpstreamException.class, () ->
                workflow.retry(project, run, "nas")).getErrorCode());
        queue.state = "WAITING";
        run = workflow
            .startForEvent(project, UUID.randomUUID().toString())
            .id();
        for (int i = 0; i < 3; i++) workflow.executeNext();
        assertEquals("WAITING", node("nas").state());
        workflow.cancel(project, run, "admin");
        assertTrue(queue.cancelled.contains(run));
        workflow.executeNext();
        assertEquals("SKIPPED", node("nas").state());
        assertEquals("DRAFT",
            packages.find(artifact.getId(), false).getState());
    }

    @Test
    void compilerRefusesUnverifiedInputAndBypassesAndCallsPolicyValidation() throws Exception {
        ArrayNode missing = steps();
        ((ObjectNode) missing.get(2)).remove("input");
        assertThrows(UpstreamException.class, () ->
            workflow.previewDraft(project, draft(missing)));
        ArrayNode wrong = steps();
        ((ObjectNode) wrong.get(2)).putArray("after").add("draft");
        ((ObjectNode) wrong.get(2)).put("input", "draft");
        assertThrows(UpstreamException.class, () ->
            workflow.previewDraft(project, draft(wrong)));
        ArrayNode bypass = steps();
        ((ObjectNode) bypass.get(3)).putArray("after").add("verify");
        assertEquals(UpstreamErrorCode.WORKFLOW_ACCEPTANCE_GRAPH.getCode(),
            assertThrows(UpstreamException.class, () ->
                workflow.previewDraft(project, draft(bypass))).getErrorCode());
        ArrayNode bad = steps();
        ((ObjectNode) bad.get(2)).put("value", "bad");
        assertThrows(AcceptanceException.class, () ->
            workflow.previewDraft(project, draft(bad)));
    }

    @Test
    void duplicateUploadCannotReleaseViaAnotherDraftWhileValidationIsUnfinished() throws Exception {
        ArrayNode graph = steps();
        ObjectNode duplicate = ((ObjectNode) graph.get(0))
            .deepCopy()
            .put("id", "second");
        graph.insert(0, duplicate);
        graph.insert(1,
            json.readTree("""
                {"id":"verifyOther","kind":"VERIFY_SPK","value":"7.4-90080","after":["second"]}
                """));
        graph.insert(2,
            json.readTree("""
                {"id":"otherApproval","kind":"APPROVAL","after":["verifyOther"]}
                """));
        start(graph);
        for (int i = 0; i < 6; i++) workflow.executeNext();
        assertEquals("WAITING", node("nas").state());
        assertEquals("PENDING", node("otherApproval").state());
        queue.state = "FAILED";
        wake("nas");
        workflow.executeNext();
        assertEquals("FAILED", node("otherApproval").state());
        assertEquals("DRAFT",
            packages.find(artifact.getId(), false).getState());
    }

    @Test
    void allDeviceGatesOnTheSameDraftMustPass() throws Exception {
        ArrayNode graph = steps();
        ObjectNode second = ((ObjectNode) graph.get(2))
            .deepCopy()
            .put("id", "nas2");
        ((ObjectNode) graph.get(3)).putArray("after").add("nas").add("nas2");
        graph.insert(3, second);
        queue.state = "PASSED";
        start(graph);
        workflow.executeNext();
        workflow.executeNext();
        assertEquals("WAITING", node("approval").state());
        approve();
        workflow.executeNext();
        assertEquals("PUBLISHED",
            packages.find(artifact.getId(), false).getState());
        assertEquals(2, queue.jobs.size());
        assertTrue(queue.checks.containsAll(queue.jobs));
    }

    @Test
    void unrelatedDraftIsNotBlockedByAnotherDeviceGate() throws Exception {
        SpkArtifactDto other = packages.upload(file("1.0-2", "x86_64"),
            "admin");
        ArrayNode graph = steps();
        ObjectNode duplicate = ((ObjectNode) graph.get(0))
            .deepCopy()
            .put("id", "second");
        ((ObjectNode) duplicate.path("values").path("inputs").get(0)).put("literal",
            other.getId());
        graph.add(duplicate);
        graph.add(json.readTree("""
                {"id":"verifyOther","kind":"VERIFY_SPK","value":"7.4-90080","after":["second"]}
                """));
        graph.add(json.readTree("""
                {"id":"otherApproval","kind":"APPROVAL","after":["verifyOther"]}
                """));
        start(graph);
        for (int i = 0; i < 3; i++) workflow.executeNext();
        assertEquals("WAITING", node("nas").state());
        assertEquals("WAITING", node("otherApproval").state());
        workflow.decide(project,
            run,
            "otherApproval",
            "admin",
            new ApprovalDecision(true, "同意"));
        assertEquals("APPROVED",
            packages.find(other.getId(), false).getState());
        assertEquals("DRAFT",
            packages.find(artifact.getId(), false).getState());
    }

    @Test
    void cancelledRunBlocksDirectApprovalAndFreshRunCanReleaseTheSameArtifact() throws Exception {
        start(steps());
        jdbc.update("INSERT INTO spk_acceptance_requirements(artifact_id,run_id) VALUES (?,?)",
            artifact.getId(),
            run);
        workflow.cancel(project, run, "admin");
        workflow.executeNext();
        mvc.perform(post("/api/admin/packages/{id}/approve", artifact.getId())
                .with(user("admin").roles("ADMIN"))
                .with(csrf())).andExpect(status().isConflict());
        assertThrows(ArtifactException.class, () ->
            packages.approveFromWorkflow(artifact.getId(), "admin", run));
        queue.state = "PASSED";
        start(steps());
        workflow.executeNext();
        approve();
        assertEquals("APPROVED",
            packages.find(artifact.getId(), false).getState());
        mvc.perform(post("/api/admin/packages/{id}/publish", artifact.getId())
                .with(user("admin").roles("ADMIN"))
                .with(csrf())).andExpect(status().isConflict());
        assertThrows(ArtifactException.class, () ->
            packages.publish(packages.verifyFile(artifact.getId()), "admin"));
        assertThrows(ArtifactException.class, () ->
            packages.publishReviewed(packages.verifyFile(artifact.getId()),
                "admin"));
        assertThrows(ArtifactException.class, () ->
            channels.verify(artifact.getId()));
        workflow.executeNext();
        assertEquals("PUBLISHED",
            packages.find(artifact.getId(), false).getState());
        queue.fresh = false;
        channels.verify(artifact.getId());
        packages.state(artifact.getId(), "UNLISTED", "admin");
        packages.state(artifact.getId(), "PUBLISHED", "admin");
    }

    @Test
    void privateChannelUsesOnlyTheLatestCompletedEvidenceForAnUnpublishedArtifact() throws Exception {
        ArrayNode graph = steps();
        graph.remove(4);
        queue.state = "PASSED";
        start(graph);
        workflow.executeNext();
        approve();
        assertEquals("SUCCEEDED", workflow.readRun(project, run).state());
        assertEquals("APPROVED",
            packages.find(artifact.getId(), false).getState());
        seedTask(run, 1);
        assertThrows(ArtifactException.class, () ->
            packages.state(artifact.getId(), "PUBLISHED", "admin"));
        channels.verify(artifact.getId());
        queue.fresh = false;
        assertThrows(ArtifactException.class, () ->
            channels.verify(artifact.getId()));
        queue.fresh = true;
        seedTask("new-attempt", 2);
        assertThrows(ArtifactException.class, () ->
            channels.verify(artifact.getId()));
    }

    private void seedTask(String id, long time) {
        jdbc.update("""
            INSERT INTO spk_acceptance_tasks(id,project_id,run_id,node_id,artifact_id,package_id,version,sha256,
              device_id,device_name,host,state,message,created_at,deadline,revision,policy_json,checks_json,
              device_key,identity_hash,target_count,cancel_requested)
            VALUES (?,?,?,'nas',?,'fixture','1.0-1',?,'lab','lab','localhost','PASSED','OK',?,100,1,?,'[]','key','hash',1,0)
            """,
            UUID.randomUUID().toString(),
            project,
            id,
            artifact.getId(),
            artifact.getSha256(),
            time,
            POLICY);
        session.clearCache();
    }

    @TestConfiguration
    static class Configuration {

        @Bean
        @Primary
        Queue workflowTestAcceptanceQueue() {
            return new Queue();
        }
    }

    private record Evidence(String run,
        String step,
        String artifact,
        String policy) {}

    static class Queue implements AcceptanceService {

        String validated;
        String state;
        boolean fresh;
        Set<Evidence> jobs = new HashSet<>();
        Set<String> cancelled = new HashSet<>();
        List<Evidence> checks = new ArrayList<>();

        @Override
        public void validate(String policy) {
            if (!POLICY.equals(policy)) throw new AcceptanceException(AcceptanceErrorCode.POLICY);
            validated = policy;
        }

        @Override
        public AcceptanceStatus tick(String projectId,
            String runId,
            String nodeId,
            String artifactId,
            String policyJson) {
            jobs.add(new Evidence(runId, nodeId, artifactId, policyJson));
            return new AcceptanceStatus(state, "模拟验收结果");
        }

        @Override
        public void cancel(String runId) {
            cancelled.add(runId);
        }

        @Override
        public void requirePassed(String runId,
            String nodeId,
            String artifactId,
            String policyJson) {
            Evidence evidence = new Evidence(runId,
                nodeId,
                artifactId,
                policyJson);
            checks.add(evidence);
            if (!fresh || !jobs.contains(evidence) || !"PASSED".equals(state)) {
                throw new AcceptanceException(AcceptanceErrorCode.EVIDENCE);
            }
        }
    }

    private MockMultipartFile file(String version,
        String arch) throws IOException {
        String info = """
        package="fixture"
        version="%s"
        arch="%s"
        os_min_ver="7.0-40000"
        """.formatted(version, arch);
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(payload)) {
            gzip.write(new byte[1024]);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(bytes)) {
            entry(tar, "INFO", info.getBytes(StandardCharsets.UTF_8));
            entry(tar, "package.tgz", payload.toByteArray());
            entry(tar, "PACKAGE_ICON.PNG", ICON);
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
