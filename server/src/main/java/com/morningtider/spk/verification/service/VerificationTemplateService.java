package com.morningtider.spk.verification.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.verification.dto.VerificationTemplateDto;
import com.morningtider.spk.verification.dto.VerificationTemplateDto.Reference;
import java.util.List;

/**
 * 管理可跨项目复用的声明式验收模板。模板审批与应用到具体项目分开操作。
 */
public interface VerificationTemplateService {
    /**
     * 列出不含正文的模板历史。
     *
     * @return 最新修订优先的摘要
     */
    List<VerificationTemplateDto> list();

    /**
     * 查看指定版本的完整策略。
     *
     * @param id 模板标识
     * @param revision 模板修订
     * @return 模板快照
     */
    VerificationTemplateDto read(String id, long revision);

    /**
     * 按指定顺序组合已审批的独立模块，不保存草稿。
     *
     * @param sources 已审批模块的固定版本
     * @return 组合策略和来源
     */
    JsonNode compose(List<Reference> sources);

    /**
     * 校验并追加待审批版本。
     *
     * @param id 编辑时指定模板，创建时留空
     * @param revision 读到的最新修订，新建为零
     * @param name 显示名称
     * @param policy 不带项目模型设置的策略
     * @param actor 当前管理员
     * @return 待审批修订
     */
    VerificationTemplateDto save(String id,
        long revision,
        String name,
        JsonNode policy,
        String actor);

    /**
     * 校验指定版本后确认可供项目引用。
     *
     * @param id 模板标识
     * @param revision 模板修订
     * @param actor 当前管理员
     * @return 已审批的模板修订
     */
    VerificationTemplateDto approve(String id, long revision, String actor);

    /**
     * 在一个事务里更新当前策略及来源快照。调用方先完成项目权限、模型和执行器校验。
     *
     * @param project 项目标识
     * @param revision 当前项目策略修订
     * @param settings 通过校验的有效配置
     * @param source 可选的模板来源
     * @param actor 当前管理员
     */
    void capture(String project,
        long revision,
        JsonNode settings,
        Reference source,
        String actor);

    /**
     * 读取指定项目版本的生效策略。
     *
     * @param project 项目标识
     * @param revision 历史项目修订
     * @return 包含项目覆盖值的策略
     */
    JsonNode snapshot(String project, long revision);
}
