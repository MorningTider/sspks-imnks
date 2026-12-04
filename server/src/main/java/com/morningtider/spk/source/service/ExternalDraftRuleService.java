package com.morningtider.spk.source.service;

import com.morningtider.spk.source.dto.ExternalCatalogMatchDto;
import com.morningtider.spk.source.dto.ExternalDraftRuleDto;
import java.util.List;

/**
 * 限定可自动下载待审的套件与架构。
 */
public interface ExternalDraftRuleService {
    /**
     * 列出套件源的规则。
     *
     * @param sourceId 套件源标识
     * @return 已配置规则
     */
    List<ExternalDraftRuleDto> list(String sourceId);

    /**
     * 保存管理员已确认的规则。
     *
     * @param sourceId 套件源标识
     * @param rule 规则内容
     * @param redistributionConfirmed 再分发确认
     * @return 保存后的规则
     */
    ExternalDraftRuleDto save(String sourceId,
        ExternalDraftRuleDto rule,
        boolean redistributionConfirmed);

    /**
     * 删除源下的一条规则。
     *
     * @param sourceId 套件源标识
     * @param id 规则标识
     */
    void remove(String sourceId, String id);

    /**
     * 以本次发现的套件变体执行已启用规则。
     *
     * @param sourceId 套件源标识
     * @param matches 已校验的目录变体
     */
    void stage(String sourceId, List<ExternalCatalogMatchDto> matches);
}
