package com.morningtider.spk.upstream.dto;

/**
 * 已解析到固定提交的上游版本候选。
 */
public record UpstreamCandidateDto(
    String source,
    String ref,
    String commitSha
) {}
