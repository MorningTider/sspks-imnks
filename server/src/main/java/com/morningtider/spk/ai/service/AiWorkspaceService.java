package com.morningtider.spk.ai.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.ai.component.AiMcpClient.Tool;
import java.util.List;

/** 管理生成助手能使用的 MCP 工具和 Skill。 */
public interface AiWorkspaceService {
    record McpSettings(String endpoint,
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String token,
        List<String> allowedTools) {
        @Override
        public String toString() {
            return "McpSettings";
        }
    }

    record McpServer(String name,
        String endpoint,
        boolean credentialConfigured,
        List<String> allowedTools) {}

    record Skill(String name, String instructions, boolean builtIn) {}

    record ToolChoice(String server, String tool) {}

    /** 读取配置摘要。 */
    List<McpServer> servers();

    /** 保存服务和管理员选中的工具。 */
    McpServer saveServer(String name, McpSettings settings);

    /** 删除服务配置。 */
    void deleteServer(String name);

    /** 从草稿或已保存的服务读取只读工具。 */
    List<Tool> discover(String name, McpSettings settings);

    /** 列出已经授权且仍由服务声明的只读工具。 */
    List<Tool> enabledTools(String name);

    /** 执行获准的生成辅助工具。 */
    String invoke(ToolChoice choice, JsonNode arguments);

    /** 读取内置和用户维护的 Skill。 */
    List<Skill> skills();

    /** 保存补充说明。 */
    Skill saveSkill(String name, String instructions);

    /** 删除补充说明。 */
    void deleteSkill(String name);
}
