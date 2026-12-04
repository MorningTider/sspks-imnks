package com.morningtider.spk.source.vo;

import java.util.List;

/**
 * 多目标预览中的套件及匹配目标。
 */
public record ExternalCatalogMatrixVo(ExternalPackageVo entry,
    String arch,
    List<Target> targets) {
    /**
     * DSM 目录查询目标。
     */
    public record Target(String unique, String arch, String firmware) {}
}
