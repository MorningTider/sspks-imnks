package com.morningtider.spk.source.dto;

import java.util.List;

/**
 * 同一架构和内容的套件条目及其匹配的查询目标。
 */
public record ExternalCatalogMatchDto(ExternalPackageDto entry,
    String arch,
    List<ExternalCatalogTargetDto> targets) {}
