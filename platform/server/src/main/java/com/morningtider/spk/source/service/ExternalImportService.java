package com.morningtider.spk.source.service;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import java.io.InputStream;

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
}
