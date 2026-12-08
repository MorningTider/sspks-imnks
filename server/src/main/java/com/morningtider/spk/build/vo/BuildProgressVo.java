package com.morningtider.spk.build.vo;

/**
 * 管理端构建状态和当前步骤。
 */
public record BuildProgressVo(BuildTaskVo task,
    String phase,
    String phaseName,
    String logTail) {}
