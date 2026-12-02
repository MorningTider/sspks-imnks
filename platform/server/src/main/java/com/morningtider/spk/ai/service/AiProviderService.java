package com.morningtider.spk.ai.service;

import com.morningtider.spk.ai.dto.AiConnectivityDto;
import com.morningtider.spk.ai.dto.AiProviderDto;
import com.morningtider.spk.ai.dto.AiProviderSettingsDto;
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
     * 向配置的模型发起一次小型 JSON 生成检查。
     *
     * @param name 服务名称
     * @return 所配置模型与检查结果
     */
    AiConnectivityDto checkJsonOutput(String name);

    /**
     * 检查模型能否返回固定测试工具的调用请求。
     *
     * @param name 服务名称
     * @return 模型与工具调用检查结果
     */
    AiConnectivityDto checkToolCalls(String name);

    /**
     * 查询部署配置中的 AI 服务。
     *
     * @return 按名称排列的服务摘要
     */
    List<AiProviderDto> list();

    /**
     * 保存服务设置，可替换现有凭证。
     *
     * @param name 服务名称
     * @param settings 提交的服务设置
     * @return 保存后的配置摘要
     */
    AiProviderDto save(String name, AiProviderSettingsDto settings);
}
