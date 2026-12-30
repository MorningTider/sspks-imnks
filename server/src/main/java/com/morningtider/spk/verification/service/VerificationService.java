package com.morningtider.spk.verification.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.verification.dto.VerificationDto.Findings;
import com.morningtider.spk.verification.dto.VerificationDto.Overview;
import com.morningtider.spk.verification.dto.VerificationDto.Report;
import com.morningtider.spk.verification.dto.VerificationDto.Target;
import com.morningtider.spk.verification.dto.VerificationTemplateDto.Reference;
import java.util.List;

/**
 * 项目通用验收配置、预览、正式运行及独立的报告重跑。
 */
public interface VerificationService {
    /**
     * 查询项目当前验收设置及历史结果。
     *
     * @param project 项目标识
     * @return 最新策略、关联安装包和最近二十份报告
     */
    Overview read(String project);

    /**
     * 保存通过工具校验的策略，版本冲突时不覆盖其他管理员的改动。
     *
     * @param project 项目标识
     * @param revision 读取时的策略修订
     * @param policy 声明式验收策略
     * @param actor 登录管理员
     * @return 更新后的项目设置
     */
    default Overview save(String project,
        long revision,
        JsonNode policy,
        String actor) {
        return save(project, revision, policy, actor, null);
    }

    /**
     * 保存项目生效策略并核对可选的来源模板。
     *
     * @param project 项目标识
     * @param revision 当前项目修订
     * @param policy 项目生效策略
     * @param actor 当前管理员
     * @param source 已审批的模板版本，独立策略留空
     * @return 生效策略及报告
     */
    Overview save(String project,
        long revision,
        JsonNode policy,
        String actor,
        Reference source);

    /**
     * 静态分析制品，预览计划时不启动套件、不请求模型、不保存配置。
     *
     * @param project 项目标识
     * @param revision 读取时的策略修订
     * @param policy 待预览计划
     * @param artifact 项目关联的安装包
     * @return 预览结果
     */
    Report preview(String project,
        long revision,
        JsonNode policy,
        String artifact);

    /**
     * 使用已保存策略对项目已有安装包执行独立检查。
     *
     * @param project 项目标识
     * @param revision 读取时的策略修订
     * @param artifact 项目关联的安装包
     * @param actor 登录管理员
     * @return 手工验收任务
     */
    Report run(String project, long revision, String artifact, String actor);

    /**
     * 对已校验的手动导入包执行隔离验收。导入流程单独保存证据，不能用来替代流水线报告。
     *
     * @param target 平台从制品库取得的文件和已核对的摘要
     * @return 含失败和未覆盖项的真实验收结论，供导入流程判断是否允许审核
     */
    Findings verifyImport(Target target);

    /**
     * 固定导入策略和已批准验收参数的摘要。导入流程在验收前后和放行时复核。
     *
     * @return 当前策略的 SHA-256
     */
    String importPolicyFingerprint();

    /**
     * 校验节点在兼容性检查后执行，只有未覆盖且策略允许时才可继续。
     *
     * @param project 项目标识
     * @param runId 流水线运行标识
     * @param target 通过摘要校验的文件
     * @return 实际运行的验收报告
     */
    Report verify(String project, String runId, Target target);

    /**
     * 在审批或发布事务中复核每个制品的验收证据。
     *
     * @param runId 流水线运行标识
     * @param artifacts 此次审批或发布的制品标识
     */
    void requireEvidence(String runId, List<String> artifacts);
}
