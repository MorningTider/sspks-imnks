package com.morningtider.spk.artifact.vo;

import com.morningtider.spk.artifact.dto.SpkSourcePolicy;
import java.util.List;

/**
 * 管理员维护的来源策略及并发编辑版本号。
 */
public record SpkSourcePolicyVo(Long version,
    Boolean allowManualUpload,
    Boolean requireWorkflowBuild,
    List<SpkSourcePolicy.Rule> rules,
    Boolean allowManualDraftUpload,
    Boolean allowTrustedImports,
    List<SpkSourcePolicy.ReleaseRule> releaseRules) {
    /**
     * 组装管理端可编辑策略。
     *
     * @param policy 生效策略
     * @return 工作台策略
     */
    public static SpkSourcePolicyVo from(SpkSourcePolicy policy) {
        return new SpkSourcePolicyVo(policy.version(),
            policy.allowManualUpload(),
            policy.requireWorkflowBuild(),
            policy.rules(),
            policy.allowManualDraftUpload(),
            policy.allowTrustedImports(),
            policy.releaseRules());
    }
}
