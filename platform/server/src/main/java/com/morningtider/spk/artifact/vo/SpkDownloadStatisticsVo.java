package com.morningtider.spk.artifact.vo;

/**
 * 管理员可见的安装包下载统计。
 *
 * @param count 完整下载与初始分段下载的合计请求次数
 */
public record SpkDownloadStatisticsVo(long count) {}
