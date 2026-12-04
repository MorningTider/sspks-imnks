package com.morningtider.spk.artifact.service;

/**
 * 记录并查询安装包下载次数。
 */
public interface SpkDownloadService {
    /**
     * 记录一次下载。
     *
     * @param artifactId 安装包标识
     */
    void recordDownload(String artifactId);

    /**
     * 查询指定安装包的累计下载次数。
     *
     * @param artifactId 安装包标识
     * @return 累计次数
     */
    long countDownloads(String artifactId);
}
