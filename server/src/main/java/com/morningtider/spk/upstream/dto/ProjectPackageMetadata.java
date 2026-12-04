package com.morningtider.spk.upstream.dto;

/**
 * 上游项目可选的套件署名和图标来源。
 */
public record ProjectPackageMetadata(String developer,
    String developerUrl,
    String publisher,
    String iconPath,
    String iconUpload) {}
