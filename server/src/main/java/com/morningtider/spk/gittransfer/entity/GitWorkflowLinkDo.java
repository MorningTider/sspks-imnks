package com.morningtider.spk.gittransfer.entity;

/**
 * 关联目标使用项目修订或迁移草稿标识，保存核验时的项目仓库地址，便于仓库迁移后追溯。
 */
public record GitWorkflowLinkDo(String projectId,
    String sourceProjectId,
    String repository,
    String commitSha,
    String filePath,
    String digest,
    String targetKind,
    String targetId,
    String actor,
    long linkedAt) {}
