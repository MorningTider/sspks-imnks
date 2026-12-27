package com.morningtider.spk.build.entity;

/** 领取时绑定的宿主及任务资源预算。 */
public record BuildReservationDo(String hostId,
    long memoryBytes,
    int cpuMillis,
    long diskBytes) {
    /** 仅汇总实际有效的租约。 */
    public record Usage(int running,
        int sameHost,
        long memoryBytes,
        int cpuMillis,
        long diskBytes,
        int unknown,
        int owned,
        long measured) {}

    /** 近期同项目、同修订和同架构的采样峰值。 */
    public record Peak(Long memoryBytes, Integer cpuMillis) {}
}
