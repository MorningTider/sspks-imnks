package com.morningtider.spk.build.entity;

/**
 * 最近验证的公共目录结果。查询条件不含项目路径、凭证和来源文件内容。
 */
public record ToolchainCacheDo(String scope,
    String requirements,
    String image,
    String toolchainLock,
    String tag,
    long verifiedAt) {}
