package com.morningtider.spk.source.vo;

import com.morningtider.spk.artifact.vo.PublicationTargetVo;

/**
 * 创建或更新套件自动草稿规则的参数。
 */
public record ExternalDraftRuleRequest(String packageId,
    String arch,
    boolean useDownloadToken,
    boolean redistributionConfirmed,
    String publishFirmware,
    PublicationTargetVo publishTarget) {}
