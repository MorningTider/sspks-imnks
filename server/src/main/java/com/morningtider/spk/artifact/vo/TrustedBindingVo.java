package com.morningtider.spk.artifact.vo;

import com.morningtider.spk.artifact.dto.TrustedBindingDto;

/**
 * 仅返回管理员核对绑定所需的来源、能力和阶段。
 */
public record TrustedBindingVo(String packageId,
    String rule,
    String phase,
    String platform,
    String source,
    String protocol,
    Long activeRevision,
    Long latestRevision) {
    /**
     * 转换启动时核验过的绑定摘要。
     *
     * @param binding 已加载的验收要求
     * @return 管理页面使用的只读信息
     */
    public static TrustedBindingVo from(TrustedBindingDto binding) {
        return new TrustedBindingVo(binding.packageId(),
            binding.rule(),
            binding.phase(),
            binding.platform(),
            binding.source(),
            binding.protocol(),
            binding.activeRevision(),
            binding.latestRevision());
    }
}
