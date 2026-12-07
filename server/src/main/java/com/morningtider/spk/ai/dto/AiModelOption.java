package com.morningtider.spk.ai.dto;

/** 模型服务公开的目录条目。 */
public record AiModelOption(String id,
    String label,
    String owner,
    Integer contextLength) {}
