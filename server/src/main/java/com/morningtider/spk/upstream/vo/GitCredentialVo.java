package com.morningtider.spk.upstream.vo;

import com.morningtider.spk.upstream.dto.GitCredentialDto;

/**
 * 管理端可见的 Git 凭证信息。
 */
public record GitCredentialVo(String id,
    String name,
    String origin,
    String username,
    boolean enabled,
    boolean githubApiBound) {
    /**
     * 转换凭证元数据。
     *
     * @param dto 凭证元数据
     * @return 管理端响应
     */
    public static GitCredentialVo from(GitCredentialDto dto) {
        return new GitCredentialVo(dto.id(),
            dto.name(),
            dto.origin(),
            dto.username(),
            dto.enabled(),
            dto.githubApiBound());
    }
}
