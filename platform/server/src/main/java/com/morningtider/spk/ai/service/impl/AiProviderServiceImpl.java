package com.morningtider.spk.ai.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.ai.config.AiProviderProperties;
import com.morningtider.spk.ai.config.AiProviderProperties.Provider;
import com.morningtider.spk.ai.dto.AiConnectivityDto;
import com.morningtider.spk.ai.dto.AiProviderDto;
import com.morningtider.spk.ai.service.AiProviderService;
import com.morningtider.spk.common.component.PlatformErrorCode;
import com.morningtider.spk.common.component.ServiceException;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.stream.StreamSupport;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;

/**
 * 通过 OpenAI 兼容的模型列表接口验证服务。
 */
@Service
@EnableConfigurationProperties(AiProviderProperties.class)
public class AiProviderServiceImpl implements AiProviderService {

    private final HttpClient client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();

    @Resource
    private AiProviderProperties properties;

    @Resource
    private ObjectMapper objectMapper;

    @Override
    public AiConnectivityDto check(String name) {
        Provider provider = properties
            .providers()
            .stream()
            .filter(item -> name.equals(item.name()))
            .findFirst()
            .orElseThrow(() ->
                new ServiceException(PlatformErrorCode.AI_PROVIDER_NOT_FOUND)
            );
        URI base = provider.baseUrl();
        String model = provider.model();
        Duration timeout =
            provider.timeout() == null
                ? Duration.ofSeconds(10)
                : provider.timeout();
        if (
            base == null ||
            !"https".equalsIgnoreCase(base.getScheme()) ||
            base.getHost() == null ||
            base.getUserInfo() != null ||
            base.getQuery() != null ||
            base.getFragment() != null ||
            model == null ||
            model.isBlank() ||
            timeout.isZero() ||
            timeout.isNegative() ||
            timeout.compareTo(Duration.ofSeconds(30)) > 0
        ) {
            throw new ServiceException(PlatformErrorCode.AI_PROVIDER_CONFIG);
        }
        String key = resolveCredential(provider.apiKeyEnv());
        if (key == null || key.isBlank()) {
            throw new ServiceException(PlatformErrorCode.AI_CREDENTIAL_MISSING);
        }
        HttpRequest request = HttpRequest.newBuilder(
            URI.create(base.toASCIIString().replaceAll("/+$", "") + "/models")
        )
            .timeout(timeout)
            .header("Authorization", "Bearer " + key)
            .header("Accept", "application/json")
            .GET()
            .build();
        try {
            HttpResponse<byte[]> response = client.send(
                request,
                HttpResponse.BodyHandlers.ofByteArray()
            );
            return parseModelList(
                response.statusCode(),
                response.body(),
                model
            );
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ServiceException(
                PlatformErrorCode.AI_PROVIDER_UNAVAILABLE
            );
        } catch (IOException exception) {
            throw new ServiceException(
                PlatformErrorCode.AI_PROVIDER_UNAVAILABLE
            );
        }
    }

    AiConnectivityDto parseModelList(
        int status,
        byte[] payload,
        String model
    ) throws IOException {
        if (status != 200 || payload.length > 1024 * 1024) {
            throw new ServiceException(
                PlatformErrorCode.AI_PROVIDER_UNAVAILABLE
            );
        }
        JsonNode body = objectMapper.readTree(payload);
        JsonNode models = body == null ? null : body.path("data");
        if (models == null || !models.isArray()) {
            throw new ServiceException(
                PlatformErrorCode.AI_PROVIDER_UNAVAILABLE
            );
        }
        boolean available = StreamSupport.stream(
            models.spliterator(),
            false
        ).anyMatch(item -> model.equals(item.path("id").asText()));
        return new AiConnectivityDto(model, available);
    }

    @Override
    public List<AiProviderDto> list() {
        return properties
            .providers()
            .stream()
            .map(provider -> {
                String credential = resolveCredential(provider.apiKeyEnv());
                return new AiProviderDto(
                    provider.name(),
                    provider.model(),
                    credential != null && !credential.isBlank()
                );
            })
            .toList();
    }

    private String resolveCredential(String name) {
        return name != null && name.matches("[A-Z][A-Z0-9_]*")
            ? System.getenv(name)
            : null;
    }
}
