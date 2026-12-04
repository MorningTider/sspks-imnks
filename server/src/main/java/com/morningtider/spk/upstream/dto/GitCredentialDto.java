package com.morningtider.spk.upstream.dto;

/**
 * Git 凭证的管理元数据。
 */
public record GitCredentialDto(String id,
    String name,
    String origin,
    String username,
    boolean enabled) {}
