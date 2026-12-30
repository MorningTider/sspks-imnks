package com.morningtider.spk.upstream.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 用户可复用的资源及其不可变修订。 */
public record UpstreamResourceDto(String id,
    String revisionId,
    int revision,
    String name,
    Type type,
    Location location,
    boolean archived,
    long updatedAt,
    Tracking tracking) {
    /** 最近一次自动或手动检查的结果。失败时保留已核验的资源内容。 */
    public record Tracking(long checkedAt, String error) {}

    /** 类型使用资源来源节点已有的执行方式。 */
    public enum Type {
        SOURCE_ARCHIVE,
        RELEASE,
        ARCHIVE,
        DIRECT,
        STORED_ARCHIVE,
        UPLOAD,
    }

    /** 取件所需字段，按资源类型校验。 */
    public record Location(String repository,
        String commit,
        String tag,
        String suffix,
        String url,
        String sha256,
        String artifactId,
        @JsonInclude(JsonInclude.Include.NON_NULL) Boolean trackLatest,
        @JsonInclude(JsonInclude.Include.NON_NULL) String tagPrefix,
        @JsonInclude(JsonInclude.Include.NON_NULL) String packageId,
        @JsonInclude(JsonInclude.Include.NON_NULL) String packageVersion) {
        /** 固定资源继续使用原取件参数。 */
        public Location(String repository,
            String commit,
            String tag,
            String suffix,
            String url,
            String sha256,
            String artifactId) {
            this(repository,
                commit,
                tag,
                suffix,
                url,
                sha256,
                artifactId,
                null,
                null,
                null,
                null);
        }

        /** 未探测实际套件信息的跟踪请求。 */
        public Location(String repository,
            String commit,
            String tag,
            String suffix,
            String url,
            String sha256,
            String artifactId,
            Boolean trackLatest,
            String tagPrefix) {
            this(repository,
                commit,
                tag,
                suffix,
                url,
                sha256,
                artifactId,
                trackLatest,
                tagPrefix,
                null,
                null);
        }
    }
}
