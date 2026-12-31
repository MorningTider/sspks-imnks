package com.morningtider.spk.artifact.dto;

import java.util.List;

/**
 * 公开发布时复核的证据摘要，不下发验收参数或业务回执内容。
 */
public record StableEvidence(String mode,
    String baseline,
    String scope,
    String previousVersion,
    String status,
    List<String> passed,
    List<String> missing,
    boolean devicePassed) {}
