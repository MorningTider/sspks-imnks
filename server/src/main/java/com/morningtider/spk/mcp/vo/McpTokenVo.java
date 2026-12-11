package com.morningtider.spk.mcp.vo;

import com.morningtider.spk.mcp.dto.McpAccessTokenDto;

/** 管理界面使用的令牌元数据。 */
public record McpTokenVo(String id,
    String name,
    String projectId,
    boolean triggerAllowed,
    long issuedAt,
    long expiresAt,
    Long revokedAt) {
    /** 生成管理界面可见的字段。 */
    public static McpTokenVo from(McpAccessTokenDto token) {
        return new McpTokenVo(token.id(),
            token.name(),
            token.projectId(),
            token.triggerAllowed(),
            token.issuedAt(),
            token.expiresAt(),
            token.revokedAt());
    }

    /** 管理员签发令牌时选择的项目和有效期。 */
    public record Create(String name,
        String projectId,
        boolean triggerAllowed,
        int expiresInDays) {}

    /** 签发完成后一次性返回的令牌。 */
    public record Issued(McpTokenVo credential, String token) {}
}
