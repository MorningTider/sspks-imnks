package com.morningtider.spk.build.dto;

import com.morningtider.spk.build.dto.BuildEnvironmentDto.Check;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Resources;
import com.morningtider.spk.build.entity.WorkerPoolDo.Event;
import java.util.List;

/** 主机调度视图，不携带认证信息。 */
public record WorkerPoolDto(String pool,
    String hostId,
    long lastSeen,
    int capacity,
    Resources resources,
    String targetPlatform,
    List<String> enabled,
    List<Member> members,
    String reason,
    Policy policy,
    List<Event> events) {
    /** 进程为空时处于创建或退出确认阶段。 */
    public record Member(String name, Integer pid, boolean busy) {}

    /** 常驻下限、扩容上限及稳定窗口。 */
    public record Policy(long revision,
        String mode,
        int fixed,
        int minimum,
        int maximum,
        int scaleUpSeconds,
        int idleSeconds,
        int cooldownSeconds) {}

    /** 由管理进程独立上报，允许没有任何运行实例。 */
    public record Report(String hostId,
        String processes,
        Check check,
        BuildCapacity capacity,
        int schema,
        boolean offlineImages) {}
}
