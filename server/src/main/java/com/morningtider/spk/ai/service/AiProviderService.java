package com.morningtider.spk.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.ai.dto.AiConnectivityDto;
import com.morningtider.spk.ai.dto.AiModelOption;
import com.morningtider.spk.ai.dto.AiProviderDto;
import com.morningtider.spk.ai.dto.AiProviderSettingsDto;
import com.morningtider.spk.ai.dto.AiRecipePolicyDto;
import com.morningtider.spk.ai.dto.AiRecipeSuggestionDto;
import com.morningtider.spk.ai.dto.AiRecipeUsageDto;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto;
import java.util.List;

/**
 * 检查已配置模型服务及模型是否可用。
 */
public interface AiProviderService {
    /**
     * 读取项目的候选配方策略。
     *
     * @param project 项目标识
     * @return 已保存的策略，未配置时为空
     */
    AiRecipePolicyDto recipePolicy(String project);

    /**
     * 保存项目策略，空服务顺序用于清除配置。
     *
     * @param project 项目标识
     * @param policy 有序服务和预算
     * @return 更新后的策略
     */
    AiRecipePolicyDto saveRecipePolicy(String project,
        AiRecipePolicyDto policy);

    /**
     * 为已分析的固定提交生成单次候选配方建议。
     *
     * @param project 项目标识
     * @param provider 已配置的服务名称
     * @param analysis 当前提交的静态分析
     * @param notes 管理员补充的项目说明，可为空
     * @return 待管理员核对的建议
     */
    AiRecipeSuggestionDto suggestRecipe(String project,
        String provider,
        UpstreamAnalysisDto analysis,
        String notes);

    /**
     * 查看项目最近的配方模型调用。
     *
     * @param project 项目标识
     * @return 调用状态、模型、令牌用量及可估算的费用
     */
    List<AiRecipeUsageDto> recipeCalls(String project);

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

    /** 使用草稿配置读取模型列表，保存的密钥仅用于原服务地址和协议。 */
    List<AiModelOption> models(String savedProvider,
        String baseUrl,
        String protocol,
        Integer timeoutSeconds,
        String apiKey);

    /** 删除服务及项目对服务的引用，保留历史调用记录。 */
    void delete(String name);

    /**
     * 按已选模型调用生成接口，并记入项目调用记录及预算。
     *
     * @param project 项目标识或平台调用范围
     * @param provider 服务名称
     * @param model 所选模型，留空使用服务的默认模型
     * @param payload 生成请求，可通过正数 max_tokens 进一步降低单次输出上限
     * @return 首个候选结果
     */
    JsonNode chatDraft(String project,
        String provider,
        String model,
        ObjectNode payload);

    /**
     * 保存服务设置，可替换现有凭证。
     *
     * @param name 服务名称
     * @param settings 提交的服务设置
     * @return 保存后的配置摘要
     */
    AiProviderDto save(String name, AiProviderSettingsDto settings);
}
