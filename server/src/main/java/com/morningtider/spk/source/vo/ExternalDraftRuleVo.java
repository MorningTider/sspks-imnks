package com.morningtider.spk.source.vo;

/**
 * 管理台展示的自动草稿规则。
 */
public record ExternalDraftRuleVo(String id,
    String packageId,
    String arch,
    boolean useDownloadToken,
    String lastVersion,
    boolean active,
    String publishFirmware) {}
