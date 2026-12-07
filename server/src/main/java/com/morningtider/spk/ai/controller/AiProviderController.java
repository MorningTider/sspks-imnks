package com.morningtider.spk.ai.controller;

import com.morningtider.spk.ai.dto.AiConnectivityDto;
import com.morningtider.spk.ai.dto.AiModelOption;
import com.morningtider.spk.ai.dto.AiProviderSettingsDto;
import com.morningtider.spk.ai.service.AiProviderService;
import com.morningtider.spk.ai.vo.AiConnectivityVo;
import com.morningtider.spk.ai.vo.AiModelCatalogRequest;
import com.morningtider.spk.ai.vo.AiProviderRequest;
import com.morningtider.spk.ai.vo.AiProviderVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 为管理员展示部署配置中的 AI 服务。
 */
@RestController
@RequestMapping("/api/admin/ai/providers")
public class AiProviderController {

    @Resource
    private AiProviderService aiProviderService;

    /**
     * 检查指定服务能否列出配置的模型。
     *
     * @param name 配置中的服务名称
     * @return 配置模型及其可用性
     */
    @PostMapping("/{name}/check")
    public Result<AiConnectivityVo> check(@PathVariable String name) {
        AiConnectivityDto result = aiProviderService.check(name);
        return ResultUtils.success(new AiConnectivityVo(result.model(), result.available()));
    }

    /**
     * 检查配置模型能否以 JSON 模式生成预期对象。
     *
     * @param name 服务名称
     * @return 配置模型及其 JSON 生成结果
     */
    @PostMapping("/{name}/check-json")
    public Result<AiConnectivityVo> checkJsonOutput(@PathVariable String name) {
        AiConnectivityDto result = aiProviderService.checkJsonOutput(name);
        return ResultUtils.success(new AiConnectivityVo(result.model(), result.available()));
    }

    /**
     * 根据模型返回的工具名和参数检查工具调用能力。
     *
     * @param name 服务名称
     * @return 模型与工具调用检查结果
     */
    @PostMapping("/{name}/check-tools")
    public Result<AiConnectivityVo> checkToolCalls(@PathVariable String name) {
        AiConnectivityDto result = aiProviderService.checkToolCalls(name);
        return ResultUtils.success(new AiConnectivityVo(result.model(), result.available()));
    }

    /**
     * 读取模型服务和凭证配置状态。
     *
     * @return 服务名称、模型和凭证状态
     */
    @GetMapping
    public Result<List<AiProviderVo>> list() {
        return ResultUtils.success(aiProviderService.list().stream().map(AiProviderVo::from).toList());
    }

    /** 从供应商刷新草稿服务的模型目录。 */
    @PostMapping("/models")
    public Result<List<AiModelOption>> models(@RequestBody AiModelCatalogRequest request) {
        return ResultUtils.success(aiProviderService.models(request.savedProvider(),
                request.baseUrl(),
                request.protocol(),
                request.timeoutSeconds(),
                request.apiKey()));
    }

    /** 删除 AI 服务与该服务的项目配置引用。 */
    @DeleteMapping("/{name}")
    public Result<Void> delete(@PathVariable String name) {
        aiProviderService.delete(name);
        return ResultUtils.success();
    }

    /**
     * 保存指定 AI 服务。
     *
     * @param name 服务名称
     * @param request 服务设置
     * @return 保存后的配置摘要
     */
    // prettier-ignore
    @PutMapping("/{name}")
    public Result<AiProviderVo> save(@PathVariable String name
            , @RequestBody AiProviderRequest request) {
        AiProviderSettingsDto settings = new AiProviderSettingsDto(request.baseUrl(),
            request.model(), request.timeoutSeconds(), request.enabled(), request.apiKey(), request.protocol(), request.models());
        return ResultUtils.success(AiProviderVo.from(aiProviderService.save(name, settings)));
    }
}
