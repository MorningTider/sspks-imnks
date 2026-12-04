package com.morningtider.spk.source.dto;

/**
 * 多目标预览中选择的查询目标和安装包校验信息。
 */
public record ExternalMatrixSelectionDto(ExternalCatalogTargetDto target,
    String packageId,
    String version,
    String md5,
    Long size,
    boolean useDownloadToken) {}
