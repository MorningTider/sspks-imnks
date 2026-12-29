package com.morningtider.spk.build.toolchain;

import java.io.Serializable;
import java.util.List;

/**
 * 固定提交的单个构建工具要求。证据仅含文件位置和字段名，不包含脚本或环境变量。
 *
 * @param tool 工具标识
 * @param constraint 版本约束，星号表示没有限制
 * @param evidence 约束来源
 */
public record ToolRequirement(String tool,
    String constraint,
    String evidence) implements Serializable {
    /**
     * 仅选择本模板要使用的工具，保留同一工具的所有约束。
     *
     * @param template 所选模板
     * @param requirements 目录中的工具声明
     * @return 本模板的要求
     */
    public static List<ToolRequirement> forTemplate(String template,
        List<ToolRequirement> requirements) {
        ToolchainDefinitions.Definition definition = ToolchainDefinitions.find(template);
        if (definition == null) return List.of();
        List<String> tools = definition.tools();
        return requirements
            .stream()
            .filter(item -> tools.contains(item.tool()))
            .toList();
    }
}
