package com.morningtider.spk.source.vo;

/**
 * 从多目标预览选择变体的导入请求。
 */
public record ExternalMatrixImportRequest(ExternalCatalogMatrixVo.Target target,
    String packageId,
    String version,
    String md5,
    Long size,
    boolean useDownloadToken,
    boolean redistributionConfirmed) {}
