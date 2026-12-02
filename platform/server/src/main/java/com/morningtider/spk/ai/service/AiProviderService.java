package com.morningtider.spk.ai.service;

import com.morningtider.spk.ai.dto.AiConnectivityDto;

/**
 * 检查已配置模型服务及模型是否可用。
 */
public interface AiProviderService {
    /**
     * 读取服务的模型列表并检查配置的模型。
     *
     * @param name 部署配置中的服务名
     * @return 配置的模型及其可用性
     */
    AiConnectivityDto check(String name);
}
