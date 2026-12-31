package com.morningtider.spk.platform.entity;

/**
 * 依赖源策略的持久化修订与绑定目录。
 */
public record DependencySourcesDo(long revision,
    String catalog,
    String groupsJson,
    long catalogRevision,
    String catalogDigest,
    String catalogContent) {}
