package com.morningtider.spk.device.service;

import com.morningtider.spk.device.dto.DeviceSupplyDto;

/** 按登记设备最近的快照预测正式源与历史版本切换结果。 */
public interface DeviceSupplyService {
    /**
     * 只读查询本地供源，不刷新设备、不请求第三方源、不执行回退。
     *
     * @param deviceId 已采集设备
     * @param artifactId 选择的历史制品
     * @return 本地供源及全局影响
     */
    DeviceSupplyDto preview(String deviceId, String artifactId);
}
