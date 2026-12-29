package com.morningtider.spk.source.dto;

import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.source.exception.ExternalSourceErrorCode;
import com.morningtider.spk.source.exception.ExternalSourceException;

/**
 * 查询 DSM 目录所需的机型标识、架构和系统版本。
 */
public record ExternalCatalogTargetDto(String unique,
    String arch,
    String firmware) {
    /** 从完整机型派生查询芯片。仅旧版未指定机型的配置沿用原默认目标。 */
    public static ExternalCatalogTargetDto configured(String model,
        String firmware) {
        DsmTarget target =
            model == null ? DsmTarget.DEFAULT : DsmTarget.fromUnique(model);
        if (target == null) throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CONFIG_INVALID);
        return new ExternalCatalogTargetDto(target.unique(),
            target.arch(),
            firmware);
    }
}
