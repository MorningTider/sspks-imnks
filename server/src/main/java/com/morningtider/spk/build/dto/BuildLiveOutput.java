package com.morningtider.spk.build.dto;

/**
 * 当前有效 Worker 租约的构建进度及有界日志。
 */
public record BuildLiveOutput(String phase, String logTail) {}
