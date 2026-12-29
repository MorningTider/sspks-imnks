package com.morningtider.spk.artifact.dto;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.artifact.component.BindingParameters.Field;
import java.util.List;

/**
 * 受信模板可公开的参数和修订信息，历史条目不返回执行配置。
 */
public record BindingDetail(String packageId,
    long activeRevision,
    long latestRevision,
    List<History> history,
    List<Field> fields,
    ObjectNode values) {
    /**
     * 追加记录及生效时间。
     */
    public record History(long revision,
        String author,
        long createdAt,
        String approvedBy,
        Long approvedAt,
        Long restoredFrom) {}
}
