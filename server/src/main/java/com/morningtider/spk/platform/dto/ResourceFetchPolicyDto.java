package com.morningtider.spk.platform.dto;

import java.util.Map;

/**
 * 当前范围的显式覆盖、实际生效值和恢复继承后的值，逐字段标注来源。
 */
public record ResourceFetchPolicyDto(ResourceFetchSettings overrides,
    ResourceFetchSettings effective,
    ResourceFetchSettings inherited,
    Map<String, String> sources,
    Map<String, String> inheritedSources) {}
