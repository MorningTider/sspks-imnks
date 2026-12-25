package com.morningtider.spk.preflight.service;

import com.morningtider.spk.preflight.dto.TestPlanDto;

/**
 * 生成独立测试机可执行的依赖安装与恢复计划，不触发设备写入。
 */
public interface TestPlanService {
    /**
     * 按目标设备快照和当前可见目录固定升级、回退制品。
     *
     * @param deviceId 测试机
     * @param artifactId 已审批候选
     * @return 需由测试机管理员确认的计划
     */
    TestPlanDto prepare(String deviceId, String artifactId);
}
