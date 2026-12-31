package com.morningtider.spk.upstream.dto;

import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.build.dto.BuildPipelineDto;

/**
 * 管理员确认的接入配置。已有检测流程必须附带所确认的修订号。
 */
public record UpstreamWorkflowSetupDto(String commitSha,
    BuildPipelineDto recipe,
    BuildPipelineDto fallback,
    boolean startNow,
    String expectedRevision,
    Release release,
    Integer minute,
    DsmTarget.Profile target,
    ApprovalMode approvalMode,
    Reuse reuse) {
    /** 兼容旧的接入请求。 */
    public UpstreamWorkflowSetupDto(String commitSha,
        BuildPipelineDto recipe,
        BuildPipelineDto fallback,
        boolean startNow,
        String expectedRevision,
        Release release,
        Integer minute,
        DsmTarget.Profile target,
        ApprovalMode approvalMode) {
        this(commitSha,
            recipe,
            fallback,
            startNow,
            expectedRevision,
            release,
            minute,
            target,
            approvalMode,
            null);
    }

    /** 完整配方使用授权标识，目标重新指定套件信息。 */
    public record Reuse(String grantId, String packageInfo) {}

    /** 旧客户端省略此字段时沿用原自动审批方式。 */
    public enum ApprovalMode {
        AUTO,
        MANUAL,
    }

    /** 当前选中的发行附件及后续版本使用的文件名规则。 */
    public record Release(String packageId,
        String ref,
        String assetName,
        String digest,
        String pattern) {}
}
