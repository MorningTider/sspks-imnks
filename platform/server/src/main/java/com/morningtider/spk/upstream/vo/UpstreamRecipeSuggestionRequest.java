package com.morningtider.spk.upstream.vo;

/**
 * 生成已检测提交的候选配方所需的选择与补充说明。
 */
public record UpstreamRecipeSuggestionRequest(String commitSha,
    String provider,
    String notes) {}
