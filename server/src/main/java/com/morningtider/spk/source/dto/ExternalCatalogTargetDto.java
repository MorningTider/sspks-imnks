package com.morningtider.spk.source.dto;

/**
 * 查询 DSM 目录所需的机型标识、架构和系统版本。
 */
public record ExternalCatalogTargetDto(String unique,
    String arch,
    String firmware) {}
