package com.morningtider.spk.platform.service;

import com.morningtider.spk.platform.dto.PlatformMonitorDto;

/**
 * 查询当前平台实例的资源监控数据。
 */
public interface PlatformMonitorService {
    /**
     * 仅返回已采集的样本，页面访问不会触发资源探测。
     *
     * @return 当前采样快照
     */
    PlatformMonitorDto recent();
}
