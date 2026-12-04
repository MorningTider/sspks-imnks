package com.morningtider.spk.platform.dto;

/**
 * 当前进程实际使用的部署设置。
 *
 * @param publicBaseUrl 套件源与下载地址的公开前缀
 * @param storageDirectory 安装包存储目录
 * @param maxFileBytes 单文件上传字节上限
 * @param maxRequestBytes 完整上传请求的字节上限
 * @param archiveRecoveryDays 归档恢复天数
 */
public record PlatformSettingsDto(String publicBaseUrl,
    String storageDirectory,
    long maxFileBytes,
    long maxRequestBytes,
    int archiveRecoveryDays) {}
