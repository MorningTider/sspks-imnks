package com.morningtider.spk.platform.vo;

import com.morningtider.spk.platform.dto.ResourceFetchPolicyDto;
import com.morningtider.spk.platform.dto.ResourceFetchSettings;
import java.util.Map;

/**
 * 用于设置页面比较本级覆盖与上级策略。
 */
public record ResourceFetchPolicyVo(ResourceFetchSettings overrides,
    ResourceFetchSettings effective,
    ResourceFetchSettings inherited,
    Map<String, String> sources,
    Map<String, String> inheritedSources) {
    /**
     * 映射指定范围的策略。
     *
     * @param policy 已合并策略
     * @return 设置视图
     */
    public static ResourceFetchPolicyVo from(ResourceFetchPolicyDto policy) {
        return new ResourceFetchPolicyVo(policy.overrides(),
            policy.effective(),
            policy.inherited(),
            policy.sources(),
            policy.inheritedSources());
    }
}
