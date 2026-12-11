package com.morningtider.spk.mcp.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.morningtider.spk.mcp.dto.McpAccessTokenDto;

/** 向已授权的项目客户端提供 MCP 工具。 */
public interface McpToolService {
    /** 返回当前令牌可以调用的工具及输入定义。 */
    ArrayNode list(McpAccessTokenDto token);

    /** 执行一个允许的工具，所有查询限定在令牌对应的项目。 */
    JsonNode call(McpAccessTokenDto token, String name, JsonNode arguments);
}
