package com.morningtider.spk.upstream.dto;

/**
 * Git 凭证的管理元数据。
 */
public record GitCredentialDto(String id,
    String name,
    String origin,
    String username,
    boolean enabled,
    boolean githubApiBound) {
    /** 保存草稿不接受绑定状态，实际绑定由平台策略决定。 */
    public GitCredentialDto(String id,
        String name,
        String origin,
        String username,
        boolean enabled) {
        this(id, name, origin, username, enabled, false);
    }
}
