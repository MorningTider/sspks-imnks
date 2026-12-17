package com.morningtider.spk.upstream.vo;

import com.morningtider.spk.upstream.dto.GithubApiProbeDto;

/** 仅展示用户名是否匹配及可用额度，不返回账户资料或凭证。 */
public record GithubApiProbeVo(boolean usernameMatches,
    Long limit,
    Long remaining,
    Long resetAt) {
    /** 将测试结果转换为管理端响应。 */
    public static GithubApiProbeVo from(GithubApiProbeDto probe) {
        return new GithubApiProbeVo(probe.usernameMatches(),
            probe.limit(),
            probe.remaining(),
            probe.resetAt());
    }
}
