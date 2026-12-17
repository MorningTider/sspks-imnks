package com.morningtider.spk.upstream.dto;

/** GitHub 官方 API 的身份匹配及主额度信息。时间为 Unix 毫秒。 */
public record GithubApiProbeDto(boolean usernameMatches,
    Long limit,
    Long remaining,
    Long resetAt) {}
