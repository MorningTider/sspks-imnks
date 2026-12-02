package com.morningtider.spk.ai.config;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 由运维部署配置绑定的 AI 服务列表。密钥仅以环境变量名引用。
 */
@ConfigurationProperties(prefix = "platform.ai")
public record AiProviderProperties(List<Provider> providers) {
    /**
     * 初始化服务列表。
     *
     * @param providers 已配置的服务，未配置时为空
     */
    public AiProviderProperties {
        providers = providers == null ? List.of() : List.copyOf(providers);
    }

    /**
     * 单个 OpenAI 兼容服务的连接配置。
     */
    public record Provider(
        String name,
        URI baseUrl,
        String model,
        String apiKeyEnv,
        Duration timeout
    ) {}
}
