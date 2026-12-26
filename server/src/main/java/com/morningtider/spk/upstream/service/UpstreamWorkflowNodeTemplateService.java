package com.morningtider.spk.upstream.service;

import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto.OnboardingMatch;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowNodeTemplateDto;
import java.util.List;
import java.util.Set;

/**
 * 管理所有项目可选用的自定义脚本节点。
 */
public interface UpstreamWorkflowNodeTemplateService {
    /**
     * 查询节点库。
     *
     * @return 已保存的自定义节点
     */
    List<UpstreamWorkflowNodeTemplateDto> list();

    /**
     * 查询匹配固定提交的所有自动接入规则，供管理员选择。
     *
     * @param regularPaths 提交中普通文件的完整相对路径
     * @return 匹配的独立构建节点
     */
    List<OnboardingMatch> onboardingMatches(Set<String> regularPaths);

    /**
     * 创建或更新可复用节点。
     *
     * @param draft 待保存的节点，标识为空时创建
     * @return 已保存的节点
     */
    UpstreamWorkflowNodeTemplateDto save(UpstreamWorkflowNodeTemplateDto draft);

    /**
     * 从节点库删除可复用节点。已保存的流程使用自身的脚本快照。
     *
     * @param id 节点库记录标识
     */
    void delete(String id);
}
