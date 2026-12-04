package com.morningtider.spk.artifact.dto;

import com.morningtider.spk.artifact.entity.SpkArtifactDo;
import java.util.Map;

/**
 * 安装包 INFO 中声明的兼容范围和说明。
 *
 * @param minimumDsm 最低 DSM 版本
 * @param maximumDsm 最高 DSM 版本
 * @param models 允许安装的机型列表
 * @param excludedModels 排除的机型列表
 * @param excludedArchitectures 排除的架构列表
 * @param maintainer 发布者
 * @param description 套件说明
 */
public record SpkCompatibilityDto(String minimumDsm,
    String maximumDsm,
    String models,
    String excludedModels,
    String excludedArchitectures,
    String maintainer,
    String description) {
    /** 从已校验的 INFO 读取展示和兼容信息。 */
    public static SpkCompatibilityDto fromInfo(Map<String, String> info) {
        String localized = info.getOrDefault("description_chs", "");
        return new SpkCompatibilityDto(info.get("os_min_ver"),
            info.get("os_max_ver"),
            info.get("model"),
            info.get("exclude_model"),
            info.get("exclude_arch"),
            info.get("maintainer"),
            localized.isBlank() ? info.get("description") : localized);
    }

    /** 读取入库时保存的展示和兼容信息。 */
    public static SpkCompatibilityDto from(SpkArtifactDo artifact) {
        return new SpkCompatibilityDto(artifact.getMinimumDsm(),
            artifact.getMaximumDsm(),
            artifact.getModels(),
            artifact.getExcludedModels(),
            artifact.getExcludedArchitectures(),
            artifact.getMaintainer(),
            artifact.getDescription());
    }
}
