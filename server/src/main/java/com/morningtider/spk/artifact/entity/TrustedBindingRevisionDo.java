package com.morningtider.spk.artifact.entity;

/**
 * 包含参数快照的数据库行。
 */
public record TrustedBindingRevisionDo(String packageId,
    long revision,
    String sourceHash,
    String parameters,
    String author,
    long createdAt,
    String approvedBy,
    Long approvedAt,
    Long restoredFrom) {}
