package com.morningtider.spk.mcp.dto;

/** MCP 凭据管理信息与校验后的访问范围。 */
public record McpAccessTokenDto(String id,
    String name,
    String projectId,
    boolean triggerAllowed,
    long issuedAt,
    long expiresAt,
    Long revokedAt) {
    /** 只在首次签发时携带明文。 */
    public record Issued(McpAccessTokenDto credential, String token) {}
}
