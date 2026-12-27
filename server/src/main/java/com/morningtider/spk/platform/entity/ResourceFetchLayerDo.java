package com.morningtider.spk.platform.entity;

/**
 * 单个项目或流程节点的拉取策略覆盖记录。
 */
public record ResourceFetchLayerDo(String projectId,
    String nodeId,
    String settingsJson) {}
