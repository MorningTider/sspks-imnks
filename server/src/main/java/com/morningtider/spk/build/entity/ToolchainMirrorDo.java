package com.morningtider.spk.build.entity;

/**
 * 管理员登记的工具版本站点。修订与行的具体内容绑定，删除重建后不能复用。
 */
public record ToolchainMirrorDo(String id,
    String host,
    String cdn,
    long revision) {}
