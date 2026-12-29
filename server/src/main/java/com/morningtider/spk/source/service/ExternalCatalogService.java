package com.morningtider.spk.source.service;

import com.morningtider.spk.source.dto.ExternalCatalogMatchDto;
import com.morningtider.spk.source.dto.ExternalCatalogTargetDto;
import com.morningtider.spk.source.dto.ExternalPackageDto;
import java.io.InputStream;
import java.util.List;

/**
 * 读取第三方 DSM 套件源目录。
 */
public interface ExternalCatalogService {
    /**
     * 解析 DSM 目录并校验套件声明。
     *
     * @param input 目录响应输入流
     * @return 套件声明列表
     */
    List<ExternalPackageDto> preview(InputStream input);

    /**
     * 请求历史默认目标的远程目录。
     *
     * @param sourceUrl 套件源 HTTPS 地址
     * @param firmware DSM 版本及构建号
     * @return 已校验的目录快照
     */
    default byte[] fetchSnapshot(String sourceUrl, String firmware) {
        return fetchSnapshot(sourceUrl, firmware, null);
    }

    /**
     * 读取套件目录，可附带绑定到来源地址的 Bearer 令牌。
     *
     * @param sourceUrl 已保存的 HTTPS 地址
     * @param firmware DSM 版本及构建号
     * @param token 目录令牌，可为空
     * @return 已校验的目录快照
     */
    default byte[] fetchSnapshot(String sourceUrl,
        String firmware,
        String token) {
        return fetchSnapshot(sourceUrl, firmware, token, null);
    }

    /** 根据完整机型标识和实际 DSM 版本读取经校验的目录。 */
    byte[] fetchSnapshot(String sourceUrl,
        String firmware,
        String token,
        String model);

    /** 按请求设备读取公开目录，单条异常由实时适配器隔离。 */
    byte[] fetchPublicDirectory(String sourceUrl,
        ExternalCatalogTargetDto device,
        String language);

    /**
     * 查询多个 DSM 目标，合并同架构且内容一致的套件条目。
     *
     * @param sourceUrl 套件源地址
     * @param targets DSM 目标
     * @param token 目录令牌，可为空
     * @return 匹配的套件变体
     */
    List<ExternalCatalogMatchDto> queryMatrix(String sourceUrl,
        List<ExternalCatalogTargetDto> targets,
        String token);

    /**
     * 重新读取指定 DSM 目标对应的套件列表。
     *
     * @param sourceUrl 套件源地址
     * @param target 选择的查询目标
     * @param token 目录令牌，可为空
     * @return 本次读取的套件列表
     */
    List<ExternalPackageDto> fetchTarget(String sourceUrl,
        ExternalCatalogTargetDto target,
        String token);

    /**
     * 校验并去重目标矩阵，无需发起远程请求。
     *
     * @param sourceUrl 套件源地址
     * @param targets DSM 查询目标
     * @return 保留输入顺序的目标
     */
    List<ExternalCatalogTargetDto> validateMatrix(String sourceUrl,
        List<ExternalCatalogTargetDto> targets);

    /**
     * 校验套件源地址和目标 DSM 版本，无需访问远端。
     *
     * @param sourceUrl 套件源 HTTPS 地址
     * @param firmware DSM 版本及构建号
     */
    default void validateSource(String sourceUrl, String firmware) {
        validateSource(sourceUrl, firmware, null);
    }

    /** 校验保存或更新时的默认查询目标与地址。 */
    void validateSource(String sourceUrl, String firmware, String model);
}
