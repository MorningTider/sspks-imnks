package com.morningtider.spk.source.service;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkOriginInput;
import com.morningtider.spk.source.dto.ExternalImportDto;
import com.morningtider.spk.source.dto.ExternalMatrixSelectionDto;
import com.morningtider.spk.source.dto.ExternalPackageDto;
import com.morningtider.spk.source.dto.ExternalPackageSelectionDto;
import java.io.InputStream;
import java.net.URI;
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
     * 从目录声明的文件地址下载并校验 SPK。
     *
     * @param catalog DSM 目录快照
     * @param index 待导入条目的序号
     * @param redistributionConfirmed 是否确认具备再分发权限
     * @return 校验通过的安装包记录
     * @throws Exception 下载、校验或存储失败时抛出
     */
    // prettier-ignore
    SpkArtifactDto importRemote(InputStream catalog
            , int index
            , boolean redistributionConfirmed) throws Exception;

    /**
     * 从服务器读取的目录中核对已选版本，并使用同源令牌导入。
     *
     * @param catalog 服务端获取的目录
     * @param selection 已预览条目
     * @param source 套件源地址
     * @param token 目录令牌
     * @return 导入的草稿
     * @throws Exception 下载、校验或存储失败
     */
    SpkArtifactDto importAuthenticated(InputStream catalog,
        ExternalPackageSelectionDto selection,
        URI source,
        String token) throws Exception;

    /**
     * 核对并导入重新获取的目标目录中的选中变体。
     *
     * @param entries 服务端读取的目标目录
     * @param selection 预览中选中的变体
     * @param source 套件源地址
     * @param origin 服务端确认的目录来源
     * @param token 同源下载令牌，可为空
     * @return 已校验并入库的草稿
     * @throws Exception 下载或校验失败
     */
    SpkArtifactDto importMatrixSelection(List<ExternalPackageDto> entries,
        ExternalMatrixSelectionDto selection,
        URI source,
        String token,
        SpkOriginInput origin) throws Exception;

    /**
     * 查询指定安装包的第三方来源记录。
     *
     * @param artifactId 安装包记录标识
     * @return 最近的来源记录
     */
    List<ExternalImportDto> listSources(String artifactId);
}
