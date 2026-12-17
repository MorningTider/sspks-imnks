package com.morningtider.spk.repository.dto;

/** 管理员为单个安装包补充的公开目录署名。 */
public record CatalogCreditDto(String developer,
    String developerUrl,
    String publisher) {}
