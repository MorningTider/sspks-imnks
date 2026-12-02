package com.morningtider.spk.source.dto;

/**
 * 第三方 DSM 目录中的一条安装包声明。
 */
public record ExternalPackageDto(
    String packageId,
    String version,
    String displayName,
    String downloadUrl,
    Long size,
    String md5
) {}
