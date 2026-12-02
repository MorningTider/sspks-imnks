package com.morningtider.spk.ai.service;

import com.morningtider.spk.ai.dto.AiConnectivityDto;
import com.morningtider.spk.ai.dto.AiProviderDto;
import java.util.List;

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

    /**
     * 查询部署配置中的 AI 服务。
     *
     * @return 按配置顺序排列的服务摘要
     */
    List<AiProviderDto> list();
}
