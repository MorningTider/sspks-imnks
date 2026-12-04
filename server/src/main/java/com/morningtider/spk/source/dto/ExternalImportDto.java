package com.morningtider.spk.source.dto;

/**
 * 已导入套件的第三方来源及校验信息。
 *
 * @param sourceUrl 目录声明的文件地址，省略查询参数
 * @param md5 目录声明且已核验的文件摘要
 * @param sha256 导入包的 SHA-256 摘要
 * @param importedAt 首次导入时间的 Unix 毫秒值
 */
public record ExternalImportDto(String sourceUrl,
    String md5,
    String sha256,
    long importedAt) {}
