package com.morningtider.spk.artifact.dto;

import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

/**
 * 安装包完成摘要验证时的文件快照。
 */
public record SpkFileVerification(String id,
    Path file,
    String sha256,
    BasicFileAttributes attributes) {}
