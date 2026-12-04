package com.morningtider.spk.build.dto;

/**
 * 一次构建尝试对应的输出文本。
 */
public record BuildAttemptLogDto(String attemptId,
    String output,
    boolean archiveAvailable) {}
