package com.morningtider.spk.ai.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.ToString;

/** 管理员登记的 MCP 地址、凭证及工具授权。 */
@Data
@TableName("spk_ai_mcp_servers")
public class AiMcpServerDo {

    @TableId
    private String name;

    private String endpoint;

    @ToString.Exclude
    private String encryptedToken;

    private String allowedTools;
}
