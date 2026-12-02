package com.morningtider.spk.artifact.dto;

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
    String description) {}
