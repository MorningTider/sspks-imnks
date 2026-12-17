package com.morningtider.spk.repository.vo;

/** 单个安装包在目录中的署名设置，空值表示沿用包内声明。 */
public record CatalogCreditVo(String developer,
    String developerUrl,
    String publisher) {}
