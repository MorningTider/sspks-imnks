package com.morningtider.spk.upstream.component;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Approval;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalDecision;
import org.junit.jupiter.api.Test;

class UpstreamWorkflowApprovalTest {

    @Test
    void automaticApprovalRejectsAPackageBlockedFromPublication() {
        SpkArtifactDto artifact = new SpkArtifactDto();
        artifact.setPackageId("protected-package");
        artifact.setPublicReleaseBlocked(true);
        Approval approval = new Approval(Approval.Mode.AUTO,
            artifact.getPackageId(),
            null,
            null,
            null,
            null,
            null,
            null,
            null);

        ApprovalDecision decision = new UpstreamWorkflowApproval().decide("fixture",
            approval,
            artifact);

        assertNotNull(decision);
        assertFalse(decision.approved());
    }
}
