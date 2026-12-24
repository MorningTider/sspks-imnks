package com.morningtider.spk.diff.service;

import com.morningtider.spk.diff.dto.ArtifactDiffDto;

/**
 * 已入库安装包的只读比较。
 */
public interface ArtifactDiffService {
    /**
     * 对比同一套件的两个安装包。
     *
     * @param baseId 基准安装包记录标识
     * @param currentId 当前安装包记录标识
     * @return 从基准包到当前包的文件和声明差异
     */
    ArtifactDiffDto compare(String baseId, String currentId);
}
