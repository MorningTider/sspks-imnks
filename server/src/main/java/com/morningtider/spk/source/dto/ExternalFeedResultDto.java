package com.morningtider.spk.source.dto;

import com.morningtider.spk.repository.vo.DsmExternalPackageVo;
import java.util.List;

/**
 * 本次实时合并的公开结果和仅供管理员查看的源状态。
 */
public record ExternalFeedResultDto(List<Selection> selections,
    List<Status> sources) {
    /** 去重后的目录条目和实际来源。 */
    public record Selection(String sourceId,
        String sourceName,
        DsmExternalPackageVo item) {}

    /** 本次请求各来源的统计，失败时提供可公开的原因。 */
    public record Status(String id,
        String name,
        int priority,
        String outcome,
        String message,
        Long fetchedAt,
        int total,
        int valid,
        int offered) {}
}
