package com.morningtider.spk.build.dto;

import java.util.List;

/**
 * 构建历史页及同项目范围内各状态的完整计数。
 */
public record BuildHistoryDto(List<BuildTaskDto> items,
    List<StateCount> stateCounts,
    List<Project> projects,
    long total,
    int page,
    int pageSize) {
    /**
     * 含已过期租约在内的有效构建状态及数量。
     */
    public record StateCount(String state, long count) {}

    /**
     * 可按历史任务查询的项目。
     */
    public record Project(String id, String name) {}
}
