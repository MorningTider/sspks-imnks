package com.morningtider.spk.build.dto;

import com.morningtider.spk.artifact.dto.PublicationTargetDto;

/**
 * 项目自动构建策略与版本分配参数。
 */
public record BuildAutomationDto(boolean enabled,
    String pipelineRevisionId,
    String versionBase,
    long nextRevision,
    String publishFirmware,
    Boolean buildFirstCandidate,
    Boolean keepLatestQueued,
    PublicationTargetDto publishTarget) {
    /** 保留只提供固件的旧策略调用约定。 */
    public BuildAutomationDto(boolean enabled,
        String pipelineRevisionId,
        String versionBase,
        long nextRevision,
        String publishFirmware,
        Boolean buildFirstCandidate,
        Boolean keepLatestQueued) {
        this(enabled,
            pipelineRevisionId,
            versionBase,
            nextRevision,
            publishFirmware,
            buildFirstCandidate,
            keepLatestQueued,
            null);
    }
}
