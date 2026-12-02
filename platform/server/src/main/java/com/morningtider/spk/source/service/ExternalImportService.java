package com.morningtider.spk.source.service;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.source.dto.ExternalImportDto;
import java.io.InputStream;
import java.util.List;

/**
 * 按第三方目录声明验证并保存安装包。
 */
public interface ExternalImportService {
    /**
     * 将与目录条目一致的安装包导入草稿仓库。
     *
     * @param catalog DSM 目录响应
     * @param index 要导入的条目序号
     * @param spk 安装包输入流
     * @return 校验通过的安装包记录
     * @throws Exception 存储或校验失败
     */
    SpkArtifactDto importPackage(InputStream catalog,
        int index,
        InputStream spk) throws Exception;

    /**
     * 查询指定安装包的第三方来源记录。
     *
     * @param artifactId 安装包记录标识
     * @return 最近的来源记录
     */
    List<ExternalImportDto> listSources(String artifactId);
}
