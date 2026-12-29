package com.morningtider.spk.source.dto;

import com.morningtider.spk.artifact.dto.PublicationTargetDto;

/**
 * 自动草稿规则和最近成功导入的版本。
 */
public record ExternalDraftRuleDto(String id,
    String packageId,
    String arch,
    boolean useDownloadToken,
    String lastVersion,
    boolean active,
    String publishFirmware,
    PublicationTargetDto publishTarget) {}
