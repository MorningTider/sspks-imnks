package com.morningtider.spk.gittransfer.vo;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import java.util.List;

/**
 * 传输 Git 流水线差异及提交关联，不接受请求临时提供的来源 URL 或凭证。
 */
public final class GitWorkflowVo {

    private GitWorkflowVo() {}

    /**
     * 比较请求。
     */
    public record CompareRequest(String sourceProjectId,
        String commit,
        String path) {
        /**
         * 拒绝文档外字段，防止调用方误以为可以覆盖仓库或认证配置。
         *
         * @param field 未声明的字段
         * @param value 未声明的内容
         */
        @JsonAnySetter
        public void reject(String field, JsonNode value) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_GIT_INPUT);
        }
    }

    /**
     * 关联请求。草稿和当前已保存修订二选一。
     */
    public record LinkRequest(String sourceProjectId,
        String commit,
        String path,
        String digest,
        String draftId,
        String expectedRevision) {
        /**
         * 限定为服务端可复核的引用字段。
         *
         * @param field 未声明的字段
         * @param value 未声明的内容
         */
        @JsonAnySetter
        public void reject(String field, JsonNode value) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_GIT_INPUT);
        }
    }

    /**
     * 仅展示字段位置和类型。
     */
    public record Change(String path, String kind) {}

    /**
     * 仅返回已经过迁移格式校验的文档。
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
        List<Change> changes) {
        /**
         * 转换比较结果。
         *
         * @param item 规范化文档和比较结果
         * @return 页面所用的字段差异
         */
        public static Comparison from(GitWorkflowDto.Comparison item) {
            return new Comparison(item.projectId(),
                item.sourceProjectId(),
                item.commit(),
                item.path(),
                item.format(),
                item.content(),
                item.digest(),
                item.previousDigest(),
                item.projectRevision(),
                item.changeCount(),
                item.truncated(),
                item
                    .changes()
                    .stream()
                    .map(change -> new Change(change.path(), change.kind()))
                    .toList());
        }
    }

    /**
     * 仅记录提交、文档摘要和目标引用。
     */
    public record Link(String projectId,
        String sourceProjectId,
        String commit,
        String path,
        String digest,
        String draftId,
        String projectRevision,
        String actor,
        long linkedAt) {
        /**
         * 转换已关联的提交。
         *
         * @param item 当前关联记录
         * @return 供工作台审计查看的字段
         */
        public static Link from(GitWorkflowDto.Link item) {
            return new Link(item.projectId(),
                item.sourceProjectId(),
                item.commit(),
                item.path(),
                item.digest(),
                item.draftId(),
                item.projectRevision(),
                item.actor(),
                item.linkedAt());
        }
    }

    /**
     * 获取指定分支当前状态。
     */
    public record PreviewRequest(String branch, String path) {
        /**
         * 限制为已声明参数。
         *
         * @param field 未声明的字段
         * @param value 未声明的内容
         */
        @JsonAnySetter
        public void reject(String field, JsonNode value) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_GIT_SCOPE);
        }
    }

    /**
     * 不接受任意文件正文、凭证、仓库地址或强制更新选项。
     */
    public record PushRequest(String branch,
        String path,
        String parent,
        String expectedRevision,
        String digest,
        String ticket,
        boolean confirmWrite) {
        /**
         * 限制为已声明参数。
         *
         * @param field 未声明的字段
         * @param value 未声明的内容
         */
        @JsonAnySetter
        public void reject(String field, JsonNode value) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_GIT_SCOPE);
        }
    }

    /**
     * 仅返回规范导出和差异位置，远程拉取仍须按固定 SHA 进入导入流程。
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
        String ticket) {
        /**
         * 转换同步预览。
         *
         * @param item 核对后的同步状态
         * @return 管理页面所需元数据
         */
        public static Sync from(GitWorkflowDto.Sync item) {
            return new Sync(item.projectId(),
                item.repository(),
                item.branch(),
                item.path(),
                item.parent(),
                item.revision(),
                item.remoteDigest(),
                item.digest(),
                item.content(),
                item.state(),
                item.changeCount(),
                item
                    .changes()
                    .stream()
                    .map(change -> new Change(change.path(), change.kind()))
                    .toList(),
                item.ticket());
        }
    }
}
