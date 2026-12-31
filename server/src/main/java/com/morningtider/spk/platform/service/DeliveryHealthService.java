package com.morningtider.spk.platform.service;

import com.morningtider.spk.platform.dto.DeliveryHealth;

/** 交付运行态和异常候选复核。 */
public interface DeliveryHealthService {
    /** 查询最近七日的交付指标。 */
    DeliveryHealth read();

    /** 记录通过身份校验的受管主机版本。 */
    void observed(String pool, String revision, String manifest);

    /** 管理员复核当前候选，不自动启动任何任务。 */
    void resolve(String project, String token);
}
