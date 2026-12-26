package com.morningtider.spk.artifact.dto;

import com.morningtider.spk.artifact.component.SpkUpgradeRelease;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

/**
 * 安装包完成摘要验证时的文件快照。
 */
public record SpkFileVerification(String id,
    Path file,
    String sha256,
    BasicFileAttributes attributes,
    SpkUpgradeRelease.Check upgrade) {
    /** 普通文件校验不包含升级放行凭据。 */
    public SpkFileVerification(String id,
        Path file,
        String sha256,
        BasicFileAttributes attributes) {
        this(id, file, sha256, attributes, null);
    }
}
