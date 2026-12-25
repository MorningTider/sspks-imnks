package com.morningtider.spk.artifact.dto;

/**
 * 缺少首次入库记录时供管理员追溯的历史关联，不参与来源判定和发布授权。
 */
public record SpkLegacyEvidence(boolean manualUpload,
    String taskId,
    String commitSha) {}
