package com.morningtider.spk.build.vo;

/**
 * 管理端可读取的构建尝试输出。
 */
public record BuildAttemptLogVo(String attemptId, String output) {}
