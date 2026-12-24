package com.morningtider.spk.source.service;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.source.dto.ExternalCatalogMatchDto;
import com.morningtider.spk.source.dto.ExternalCatalogTargetDto;
import com.morningtider.spk.source.dto.ExternalMatrixSelectionDto;
import com.morningtider.spk.source.dto.ExternalPackageSelectionDto;
import com.morningtider.spk.source.dto.ExternalSourceConfigDto;
import com.morningtider.spk.source.mapper.ExternalSourceConfigMapper.SourceRow;
import java.util.List;

/**
 * 管理可反复查询的第三方套件源。
 */
public interface ExternalSourceConfigService {
    /**
     * 列出已保存的套件源。
     *
     * @return 套件源配置
     */
    List<ExternalSourceConfigDto> list();

    /** 按名称、地址、DSM 或启用状态分页查询套件源。 */
    ListPage<SourceRow> page(int page,
        int pageSize,
        String keyword,
        String status);

    /**
     * 校验并保存套件源配置。
     *
     * @param id 已保存的套件源标识，新建时为空
     * @param config 待保存的配置
     * @param token 新的目录令牌，空字符串表示清除，null 表示保留
     * @return 保存后的套件源配置
     */
    ExternalSourceConfigDto save(String id,
        ExternalSourceConfigDto config,
        String token);

    /**
     * 使用已保存的地址和凭证读取目录。
     *
     * @param id 套件源标识
     * @return 经校验的目录快照
     */
    byte[] fetchSnapshot(String id);

    /**
     * 按目标矩阵查询已保存的套件源。
     *
     * @param id 套件源标识
     * @param targets DSM 目标
     * @return 合并后的套件变体
     */
    List<ExternalCatalogMatchDto> queryMatrix(String id,
        List<ExternalCatalogTargetDto> targets);

    /**
     * 读取已保存的目标矩阵，旧记录沿用原 DS920+ 版本。
     *
     * @param id 套件源标识
     * @return DSM 查询目标
     */
    List<ExternalCatalogTargetDto> loadMatrix(String id);

    /**
     * 校验并保存已配置套件源的目标矩阵。
     *
     * @param id 套件源标识
     * @param targets 待保存的 DSM 查询目标
     * @return 保存后的目标
     */
    List<ExternalCatalogTargetDto> saveMatrix(String id,
        List<ExternalCatalogTargetDto> targets);

    /**
     * 重新读取目标目录并导入选中的变体。
     *
     * @param id 套件源标识
     * @param selection 已预览的变体
     * @param redistributionConfirmed 是否确认再分发权限
     * @return 已入库的草稿
     * @throws Exception 下载或校验失败
     */
    SpkArtifactDto importMatrixSelection(String id,
        ExternalMatrixSelectionDto selection,
        boolean redistributionConfirmed) throws Exception;

    /**
     * 按已确认的来源地址重新查询，并导入定时发现的套件草稿。
     *
     * @param id 套件源标识
     * @param sourceUrl 规则确认的地址
     * @param selection 要导入的变体
     * @return 已入库的草稿
     * @throws Exception 下载或校验失败
     */
    SpkArtifactDto importScheduledDraft(String id,
        String sourceUrl,
        ExternalMatrixSelectionDto selection) throws Exception;

    /**
     * 保留真实流水线运行标识的目录导入。
     *
     * @param id 已登记目录
     * @param sourceUrl 固定地址
     * @param selection 已选变体
     * @param runId 运行标识
     * @return 安装包草稿
     * @throws Exception 查询或导入失败
     */
    SpkArtifactDto importWorkflowDraft(String id,
        String sourceUrl,
        ExternalMatrixSelectionDto selection,
        String runId) throws Exception;

    /**
     * 重新读取已保存目录，并下载已确认可再分发的同源套件。
     *
     * @param id 套件源标识
     * @param selection 已预览条目
     * @param redistributionConfirmed 是否确认再分发权限
     * @return 导入的草稿
     * @throws Exception 下载、校验或存储失败
     */
    SpkArtifactDto importAuthenticated(String id,
        ExternalPackageSelectionDto selection,
        boolean redistributionConfirmed) throws Exception;
}
