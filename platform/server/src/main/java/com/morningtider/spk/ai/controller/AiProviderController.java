package com.morningtider.spk.ai.controller;

import com.morningtider.spk.ai.config.AiProviderProperties;
import com.morningtider.spk.ai.vo.AiProviderVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 为管理员展示部署配置中的 AI 服务。
 */
@RestController
@RequestMapping("/api/admin/ai/providers")
@EnableConfigurationProperties(AiProviderProperties.class)
public class AiProviderController {

    @Resource
    private AiProviderProperties properties;

    /**
     * 读取模型服务和凭证配置状态。
     *
     * @return 服务名称、模型和凭证状态
     */
    @GetMapping
    public Result<List<AiProviderVo>> list() {
        return ResultUtils.success(
            properties
                .providers()
                .stream()
                .map(provider ->
                    new AiProviderVo(
                        provider.name(),
                        provider.model(),
                        hasCredential(provider.apiKeyEnv())
                    )
                )
                .toList()
        );
    }

    private boolean hasCredential(String name) {
        if (name == null || !name.matches("[A-Z][A-Z0-9_]*")) {
            return false;
        }
        String key = System.getenv(name);
        return key != null && !key.isBlank();
    }
}
