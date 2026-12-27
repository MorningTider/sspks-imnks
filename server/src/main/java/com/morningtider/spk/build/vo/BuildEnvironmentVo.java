package com.morningtider.spk.build.vo;

import com.morningtider.spk.build.dto.BuildEnvironmentDto;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.State;

/**
 * 管理员可查看的构建节点预检摘要。
 */
public record BuildEnvironmentVo(String executor,
    State state,
    Long checkedAt,
    boolean stale,
    Long freeBytes,
    Long minimumFreeBytes,
    Long availableMemoryBytes,
    Long minimumAvailableMemoryBytes,
    BuildEnvironmentDto.Resources resources) {
    /**
     * 映射预检结果或尚无报告的情况。
     *
     * @param environment 构建环境摘要
     * @return 管理台可展示的预检字段
     */
    public static BuildEnvironmentVo from(BuildEnvironmentDto environment) {
        BuildEnvironmentDto.Check check = environment.check();
        return new BuildEnvironmentVo(environment.executor(),
            check == null ? null : check.state(),
            environment.checkedAt(),
            environment.stale(),
            check == null ? null : check.freeBytes(),
            check == null ? null : check.minimumFreeBytes(),
            check == null ? null : check.availableMemoryBytes(),
            check == null ? null : check.minimumAvailableMemoryBytes(),
            check == null ? null : check.resources());
    }
}
