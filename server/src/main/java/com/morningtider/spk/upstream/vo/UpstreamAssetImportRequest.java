package com.morningtider.spk.upstream.vo;

/**
 * 管理员刚确认的发行附件及候选身份。
 */
public record UpstreamAssetImportRequest(String commitSha,
    String name,
    String digest,
    String releaseTag) {}
