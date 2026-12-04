package com.morningtider.spk.build.vo;

import java.util.Map;

/**
 * 管理端可读取的构建尝试输出。
 */
public record BuildAttemptLogVo(String attemptId,
    String output,
    Map<String, String> phaseOutputs,
    boolean archiveAvailable) {}
