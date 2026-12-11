package com.morningtider.spk.upstream.dto;

/** 用户可复用的资源及其不可变修订。 */
public record UpstreamResourceDto(String id,
    String revisionId,
    int revision,
    String name,
    Type type,
    Location location,
    boolean archived,
    long updatedAt) {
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
        String artifactId) {}
}
