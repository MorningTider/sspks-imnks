package com.morningtider.spk.build.vo;

import com.morningtider.spk.artifact.vo.PublicationTargetVo;

/**
 * 保存项目处理策略，开启自动发布须单独确认授权。
 */
public record BuildAutomationRequest(boolean enabled,
    String pipelineRevisionId,
    String versionBase,
    long nextRevision,
    String publishFirmware,
    boolean redistributionConfirmed,
    Boolean buildFirstCandidate,
    Boolean keepLatestQueued,
    PublicationTargetVo publishTarget) {}
