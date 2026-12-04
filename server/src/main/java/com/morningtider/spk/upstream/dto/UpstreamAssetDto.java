package com.morningtider.spk.upstream.dto;

/**
 * GitHub 正式发行版提供的成品附件。
 */
public record UpstreamAssetDto(String name,
    long size,
    String digest,
    String downloadUrl,
    String revision) {
    public UpstreamAssetDto(String name,
        long size,
        String digest,
        String downloadUrl) {
        this(name, size, digest, downloadUrl, "");
    }
}
