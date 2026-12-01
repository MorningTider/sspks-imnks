package com.morningtider.spk.upstream.dto;

/**
 * 已保存项目的检测结果与相对上次成功查询的变化。
 */
public record UpstreamCheckDto(
    UpstreamCandidateDto candidate,
    String change,
    String checkedAt
) {}
