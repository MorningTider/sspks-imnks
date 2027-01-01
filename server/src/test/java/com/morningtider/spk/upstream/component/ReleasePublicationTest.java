package com.morningtider.spk.upstream.component;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.acceptance.service.AcceptanceService;
import com.morningtider.spk.artifact.component.SpkReleaseDependencies;
import com.morningtider.spk.artifact.component.SpkReleaseEvidence;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.platform.mapper.DeliveryHealthMapper;
import com.morningtider.spk.upstream.component.WorkflowPublication.DeviceGate;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Approval;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalDecision;
import com.morningtider.spk.upstream.mapper.ReleaseTrackingMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper.PublicationReceipt;
import com.morningtider.spk.verification.entity.VerificationReportDo;
import com.morningtider.spk.verification.exception.VerificationErrorCode;
import com.morningtider.spk.verification.exception.VerificationException;
import com.morningtider.spk.verification.mapper.VerificationMapper;
import com.morningtider.spk.verification.service.VerificationService;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 隔离制品库与验收服务，验证撤版、同名重发和重复提交时的发布条件。
 */
@ExtendWith(MockitoExtension.class)
class ReleasePublicationTest {

    private static final String RUN = "check-17";
    private static final String NODE = "publish";
    private static final Approval RULE = new Approval(Approval.Mode.AUTO,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        true);

    @Mock
    private DeliveryHealthMapper delivery;

    @Mock
    private ReleaseTrackingMapper releases;

    @Mock
    private VerificationMapper reports;

    @Spy
    private SpkReleaseEvidence evidence = new SpkReleaseEvidence();

    private final ObjectMapper json = new ObjectMapper();

    @Mock
    private VerificationService verification;

    @Mock
    private WorkflowMatrix matrix;

    @Mock
    private AcceptanceService acceptance;

    @Mock
    private SpkReleaseDependencies dependencies;

    @Mock
    private SpkSourceService sources;

    @Mock
    private PackageStore packages;

    @Mock
    private UpstreamWorkflowApproval rules;

    @Mock
    private TransactionTemplate transactions;

    @Mock
    private UpstreamWorkflowRunMapper runs;

    @InjectMocks
    private WorkflowPublication publication;

    @BeforeEach
    void wireEvidence() {
        ReflectionTestUtils.setField(evidence, "reports", reports);
        ReflectionTestUtils.setField(evidence, "json", json);
    }

    @Test
    void staleRunCannotPublishAfterItsFilesHaveBeenVerified() {
        prepare("alpha");
        when(releases.stale(RUN)).thenReturn(true);
        String problem = publish("alpha");
        assertTrue(problem.contains("撤版"));
        InOrder order = inOrder(packages, transactions, releases);
        order.verify(packages).verifyForRelease("alpha");
        order.verify(transactions).execute(any());
        order.verify(releases).stale(RUN);
        verifyNoInteractions(verification, reports);
        verifyNoPublication();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = { "UNCOVERED", "FAILED", "RUNNING", "PASSED" })
    void reissueRequiresRealEvidenceForEveryArtifact(String status) {
        prepare("alpha", "beta");
        when(releases.reissued(RUN)).thenReturn(true);
        report("alpha", "PASSED", findings("alpha", "REPLAY", "PASSED"));
        if (status != null) report("beta", status, null);
        String problem = publish("alpha", "beta");
        assertTrue(problem.contains("同名重发"));
        verify(verification).requireEvidence(RUN, List.of("alpha", "beta"));
        verify(reports).releaseReport(RUN, "alpha");
        verify(reports).releaseReport(RUN, "beta");
        verifyNoPublication();
    }

    @ParameterizedTest
    @ValueSource(strings = { "archive", "process", "upgrade", "restart" })
    void reissueCannotSkipAnyRequiredRuntimeCheck(String missing) {
        prepare("alpha");
        when(releases.reissued(RUN)).thenReturn(true);
        ObjectNode body = findings("alpha", "REPLAY", "UNCOVERED");
        body.withArray("checks").forEach(check -> {
            if (missing.equals(check.path("id").asText())) {
                ((ObjectNode) check).put("status", "UNCOVERED");
            }
        });
        report("alpha", "UNCOVERED", body);
        assertTrue(publish("alpha").contains("同名重发"));
        verifyNoPublication();
    }

    @ParameterizedTest
    @CsvSource({
        "scope,STATIC",
        "status,FAILED",
        "sha256,changed",
        "packageId,other",
        "version,2.1",
    })
    void reissueRejectsStaticFailedOrMismatchedEvidence(String field,
        String value) {
        prepare("beta");
        when(releases.reissued(RUN)).thenReturn(true);
        ObjectNode body = findings("beta", "CROSS", "PASSED").put(field, value);
        report("beta", body.path("status").asText(), body);
        assertTrue(publish("beta").contains("同名重发"));
        verifyNoPublication();
    }

    @Test
    void invalidatedEvidenceBlocksReissueEvenIfAllChecksPassed() {
        prepare("beta");
        when(releases.reissued(RUN)).thenReturn(true);
        report("beta", "PASSED", findings("beta", "CROSS", "PASSED"));
        when(reports.blocked(RUN, List.of("beta"), false)).thenReturn(true);
        assertTrue(publish("beta").contains("同名重发"));
        verifyNoPublication();
    }

    @Test
    void existingEvidencePolicyStillBlocksPublication() {
        prepare("alpha");
        doThrow(new VerificationException(VerificationErrorCode.EVIDENCE))
            .when(verification)
            .requireEvidence(RUN, List.of("alpha"));
        assertThrows(VerificationException.class, () -> publish("alpha"));
        verifyNoInteractions(reports);
        verifyNoPublication();
    }

    @ParameterizedTest
    @CsvSource({ "CROSS,PASSED", "REPLAY,UNCOVERED" })
    void verifiedReissueStillChecksDeviceAndApprovalBeforePublishing(String scope,
        String status) {
        prepare("beta");
        when(releases.reissued(RUN)).thenReturn(true);
        report("beta", status, findings("beta", scope, status));
        SpkArtifactDto item = approve("beta");
        assertNull(publish("beta"));
        InOrder order = inOrder(verification,
            reports,
            matrix,
            acceptance,
            sources,
            rules,
            packages,
            runs);
        order.verify(verification).requireEvidence(RUN, List.of("beta"));
        order.verify(reports).releaseReport(RUN, "beta");
        order.verify(matrix).authorize(RUN, List.of("beta"), true);
        order.verify(acceptance).requirePassed(RUN, "device", "beta", "policy");
        order.verify(sources).requireAllowed(item, RUN);
        order.verify(rules).verifyRules(RULE, item);
        order
            .verify(packages)
            .publishReviewed(file("beta"), "upstream-workflow", RUN);
        order.verify(runs).receipt(RUN, NODE, "beta", file("beta").sha256());
    }

    @Test
    void regularReleaseKeepsExistingVerificationPolicy() {
        prepare("alpha");
        approve("alpha");
        assertNull(publish("alpha"));
        verify(verification).requireEvidence(RUN, List.of("alpha"));
        verifyNoInteractions(reports);
        verify(runs).receipt(RUN, NODE, "alpha", file("alpha").sha256());
    }

    @Test
    void committedReceiptOnlyChecksThePublishedFileOnReplay() {
        SpkFileVerification file = file("alpha");
        when(runs.receipts(RUN, NODE)).thenReturn(List.of(new PublicationReceipt("alpha", file.sha256(), true)));
        when(packages.verifyFile("alpha")).thenReturn(file);
        assertNull(publish("alpha"));
        verify(packages).verifyFile("alpha");
        verifyNoInteractions(transactions,
            releases,
            dependencies,
            verification,
            reports);
        verifyNoPublication();
    }

    private void prepare(String... ids) {
        when(runs.cancellation(RUN)).thenReturn(null);
        when(transactions.<String>execute(any())).thenAnswer(call -> {
            TransactionCallback<String> action = call.getArgument(0);
            return action.doInTransaction(new SimpleTransactionStatus());
        });
        for (String id : ids) {
            SpkArtifactDto item = new SpkArtifactDto();
            item.setId(id);
            item.setPackageId("pkg-" + id);
            item.setSha256(file(id).sha256());
            item.setVersion("2.0-2");
            item.setState("APPROVED");
            when(packages.find(id, false)).thenReturn(item);
            when(packages.verifyForRelease(id)).thenReturn(file(id));
        }
    }

    private SpkFileVerification file(String id) {
        return new SpkFileVerification(id,
            Path.of(id + ".spk"),
            id.substring(0, 1).repeat(64),
            null);
    }

    private ObjectNode findings(String id, String scope, String status) {
        ObjectNode body = json
            .createObjectNode()
            .put("schemaVersion", 1)
            .put("version", "2.0-2")
            .put("packageId", "pkg-" + id)
            .put("sha256", file(id).sha256())
            .put("scope", scope)
            .put("status", status);
        if ("CROSS".equals(scope)) body.put("previousVersion", "2.0-1");
        ArrayNode checks = body.putArray("checks");
        for (String check : List.of("archive",
            "process",
            "upgrade",
            "restart")) {
            checks.addObject().put("id", check).put("status", "PASSED");
        }
        checks.addObject().put("id", "backup").put("status", status);
        return body;
    }

    private void report(String id, String status, ObjectNode body) {
        VerificationReportDo report = new VerificationReportDo();
        report.setStatus(status);
        report.setReportJson(body == null ? null : body.toString());
        when(reports.releaseReport(RUN, id)).thenReturn(report);
    }

    private SpkArtifactDto approve(String id) {
        SpkArtifactDto item = packages.find(id, false);
        when(rules.verifyRules(RULE, item)).thenReturn(new ApprovalDecision(true, null));
        when(packages.publishReviewed(file(id), "upstream-workflow", RUN)).thenReturn(true);
        return item;
    }

    private String publish(String... ids) {
        return publication.publish(RUN,
            NODE,
            List.of(ids),
            List.of(RULE),
            List.of(new DeviceGate("device", ids[0], "policy")));
    }

    private void verifyNoPublication() {
        verifyNoInteractions(matrix, acceptance, sources, rules);
        verify(packages, never()).publishReviewed(any(), any(), any());
        verify(runs, never()).receipt(any(), any(), any(), any());
    }
}
