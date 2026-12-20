package com.morningtider.spk.repository.entity;

/**
 * 含最近发布时间及引用状态的已发布安装包。
 */
public record RetentionArtifactDo(String id,
    String packageId,
    String displayName,
    String version,
    String arch,
    long sizeBytes,
    String publishedAt,
    boolean referenced) {}
