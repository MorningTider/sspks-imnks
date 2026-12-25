package com.morningtider.spk.gittransfer.dto;

import java.util.List;

/**
 * 从项目仓库读取的流水线文档、无内容差异清单与关联记录。
 */
public final class GitWorkflowDto {

    private GitWorkflowDto() {}

    /**
     * 指定已保存项目中的普通文件，不接受仓库地址或凭证。
     */
    public record Source(String sourceProjectId, String commit, String path) {}

    /**
     * 关联时需要重新核对来源文档及草稿或已保存修订。
     */
    public record Bind(Source source,
        String digest,
        String draftId,
        String expectedRevision) {}

    /**
     * 路径是规范化文档中的 JSON Pointer，不返回改动前后的字段值。
     */
    public record Change(String path, String kind) {}

    /**
     * 来源文档由工作流导入器重新编码，移除原文件中的注释。
     */
    public record Comparison(String projectId,
        String sourceProjectId,
        String commit,
        String path,
        String format,
        String content,
        String digest,
        String previousDigest,
        String projectRevision,
        int changeCount,
        boolean truncated,
        List<Change> changes) {}

    /**
     * 相同修订和来源重复关联时保留首次操作人和时间。
     */
    public record Link(String projectId,
        String sourceProjectId,
        String commit,
        String path,
        String digest,
        String draftId,
        String projectRevision,
        String actor,
        long linkedAt) {}

    /**
     * 只允许本项目已有的 HTTPS 仓库和分支。
     */
    public record Destination(String branch, String path) {}

    /**
     * 推送必须重新确认预览所选项目、目标、修订和提交。一次确认只允许一次尝试。
     */
    public record Confirmation(Destination target,
        String parent,
        String expectedRevision,
        String digest,
        String ticket,
        boolean confirmWrite) {}

    /**
     * 分支头与已保存修订的差异，只有可写入时才返回临时确认码。
     */
    public record Sync(String projectId,
        String repository,
        String branch,
        String path,
        String parent,
        String revision,
        String remoteDigest,
        String digest,
        String content,
        String state,
        int changeCount,
        List<Change> changes,
        String ticket) {}
}
