package com.morningtider.spk.build.dto;

import java.time.Instant;
import java.util.List;

/**
 * 离线构建依赖归档的存储信息。
 */
public record BuildDependencyArchiveDto(String sha256,
    long size,
    Instant importedAt) {
    /**
     * 可用状态、上传限制及近期归档。
     */
    public record Settings(boolean enabled,
        long maxUploadBytes,
        List<BuildDependencyArchiveDto> archives,
        List<Mirror> mirrors,
        boolean proxyEnabled) {}

    /**
     * 可用镜像的公开来源与认证状态。
     */
    public record Mirror(String origin, boolean authenticated) {}

    /**
     * 要匹配的普通归档文件条目及其内容摘要。
     */
    public record EntryDigest(String name,
        Long size,
        String algorithm,
        String hash) {
        /**
         * 声明大小已知的 SHA-256 条目。
         *
         * @param name 归档内相对路径
         * @param size 内容字节数
         * @param sha256 SHA-256 十六进制摘要
         */
        public EntryDigest(String name, long size, String sha256) {
            this(name, size, "SHA-256", sha256);
        }
    }
}
