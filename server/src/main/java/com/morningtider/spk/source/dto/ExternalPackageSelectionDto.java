package com.morningtider.spk.source.dto;

/**
 * 标识管理员从已预览目录中选择的安装包。
 */
public record ExternalPackageSelectionDto(int index,
    String packageId,
    String version,
    String md5) {}
