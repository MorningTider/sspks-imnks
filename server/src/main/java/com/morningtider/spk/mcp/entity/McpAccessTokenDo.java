package com.morningtider.spk.mcp.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 平台签发给外部 MCP 客户端的项目访问凭据。 */
@Data
@TableName("spk_mcp_access_tokens")
public class McpAccessTokenDo {

    @TableId
    private String id;

    private String name;
    private String projectId;
    private String tokenDigest;
    private boolean triggerAllowed;
    private long issuedAt;
    private long expiresAt;
    private Long revokedAt;
}
