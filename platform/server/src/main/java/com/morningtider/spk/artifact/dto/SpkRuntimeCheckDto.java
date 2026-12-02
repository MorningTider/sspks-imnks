package com.morningtider.spk.artifact.dto;

/**
 * DS920+ 实机验证的结果与产物摘要。
 */
public record SpkRuntimeCheckDto(String sha256,
    String firmware,
    String result,
    String notes,
    String actor,
    String checkedAt) {}
