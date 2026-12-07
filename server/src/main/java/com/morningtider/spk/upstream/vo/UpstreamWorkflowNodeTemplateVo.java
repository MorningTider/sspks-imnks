package com.morningtider.spk.upstream.vo;

import com.morningtider.spk.build.dto.BuildScriptDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowNodeTemplateDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowNodeTemplateDto.Contract;

/**
 * 工作台编辑器读取和提交的自定义节点。
 */
public record UpstreamWorkflowNodeTemplateVo(String id,
    String name,
    BuildScriptDto script,
    Contract contract) {
    /**
     * 转换已保存的节点。
     *
     * @param node 节点库记录
     * @return 管理台节点
     */
    public static UpstreamWorkflowNodeTemplateVo from(UpstreamWorkflowNodeTemplateDto node) {
        return new UpstreamWorkflowNodeTemplateVo(node.id(),
            node.name(),
            node.script(),
            node.contract());
    }

    /**
     * 转换待保存的节点参数。
     *
     * @param nodeId 路由中指定的记录标识
     * @return 待校验的节点
     */
    public UpstreamWorkflowNodeTemplateDto toDraft(String nodeId) {
        return new UpstreamWorkflowNodeTemplateDto(nodeId,
            name,
            script,
            contract);
    }
}
