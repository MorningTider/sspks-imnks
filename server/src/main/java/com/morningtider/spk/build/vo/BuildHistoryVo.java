package com.morningtider.spk.build.vo;

import com.morningtider.spk.build.dto.BuildHistoryDto;
import java.util.List;

/**
 * 管理台构建历史和状态矩阵响应。
 */
public record BuildHistoryVo(List<BuildTaskVo> items,
    List<StateCount> stateCounts,
    List<Project> projects,
    long total,
    int page,
    int pageSize) {
    /**
     * 将服务层历史分页转换为工作台响应。
     *
     * @param history 构建历史及状态计数
     * @return 当前页及筛选信息
     */
    public static BuildHistoryVo from(BuildHistoryDto history) {
        return new BuildHistoryVo(history.items().stream().map(BuildTaskVo::from).toList(),
            history
                .stateCounts()
                .stream()
                .map(entry -> new StateCount(entry.state(), entry.count()))
                .toList(),
            history
                .projects()
                .stream()
                .map(project -> new Project(project.id(), project.name()))
                .toList(),
            history.total(),
            history.page(),
            history.pageSize());
    }

    /**
     * 工作台中一个构建状态的计数。
     */
    public record StateCount(String state, long count) {}

    /**
     * 可用于筛选构建历史的项目。
     */
    public record Project(String id, String name) {}
}
