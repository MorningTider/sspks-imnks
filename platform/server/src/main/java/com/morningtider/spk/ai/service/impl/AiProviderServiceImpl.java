package com.morningtider.spk.ai.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.ai.component.ModelListBodySubscriber;
import com.morningtider.spk.ai.dto.AiConnectivityDto;
import com.morningtider.spk.ai.dto.AiProviderDto;
import com.morningtider.spk.ai.dto.AiProviderSettingsDto;
import com.morningtider.spk.ai.entity.AiProviderDo;
import com.morningtider.spk.ai.mapper.AiProviderMapper;
import com.morningtider.spk.ai.service.AiProviderService;
import com.morningtider.spk.common.component.PlatformErrorCode;
import com.morningtider.spk.common.component.ServiceException;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.StreamSupport;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.stereotype.Service;

/**
 * 通过 OpenAI 兼容的模型列表接口验证服务。
 */
@Service
public class AiProviderServiceImpl implements AiProviderService {

    private final HttpClient client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();

    @Resource
    private AiProviderMapper aiProviderMapper;

    @Value("${SPK_AI_MASTER_KEY:}")
    private String masterKey;

    @Resource
    private ObjectMapper objectMapper;

    @Override
    public AiConnectivityDto check(String name) {
        AiProviderDo provider = aiProviderMapper.selectById(name);
        if (provider == null) {
            throw new ServiceException(PlatformErrorCode.AI_PROVIDER_NOT_FOUND);
        }
        if (!provider.getEnabled()) {
            throw new ServiceException(PlatformErrorCode.AI_PROVIDER_DISABLED);
        }
        URI base = parseBaseUrl(provider.getBaseUrl());
        String model = provider.getModel();
        Duration timeout = Duration.ofSeconds(provider.getTimeoutSeconds());
        if (provider.getEncryptedKey() == null) {
            throw new ServiceException(PlatformErrorCode.AI_CREDENTIAL_MISSING);
        }
        String key = decrypt(provider.getEncryptedKey());
        HttpRequest request = HttpRequest.newBuilder(
            URI.create(base.toASCIIString().replaceAll("/+$", "") + "/models")
        )
            .timeout(timeout)
            .header("Authorization", "Bearer " + key)
            .header("Accept", "application/json")
            .GET()
            .build();
        CompletableFuture<HttpResponse<byte[]>> exchange = client.sendAsync(
            request,
            responseInfo -> new ModelListBodySubscriber()
        );
        try {
            HttpResponse<byte[]> response = awaitResponse(exchange, timeout);
            return parseModelList(
                response.statusCode(),
                response.body(),
                model
            );
        } catch (IOException exception) {
            throw new ServiceException(
                PlatformErrorCode.AI_PROVIDER_UNAVAILABLE
            );
        }
    }

    static HttpResponse<byte[]> awaitResponse(
        CompletableFuture<HttpResponse<byte[]>> exchange,
        Duration timeout
    ) {
        try {
            return exchange.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException exception) {
            exchange.cancel(true);
            throw new ServiceException(PlatformErrorCode.AI_PROVIDER_TIMEOUT);
        } catch (InterruptedException exception) {
            exchange.cancel(true);
            Thread.currentThread().interrupt();
            throw new ServiceException(
                PlatformErrorCode.AI_PROVIDER_UNAVAILABLE
            );
        } catch (ExecutionException exception) {
            if (exception.getCause() instanceof HttpTimeoutException) {
                throw new ServiceException(
                    PlatformErrorCode.AI_PROVIDER_TIMEOUT
                );
            }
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
        if (
            status != 200 || payload.length > ModelListBodySubscriber.MAX_BYTES
        ) {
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
        return aiProviderMapper
            .selectList(
                Wrappers.lambdaQuery(AiProviderDo.class).orderByAsc(
                    AiProviderDo::getName
                )
            )
            .stream()
            .map(this::toDto)
            .toList();
    }

    @Override
    public AiProviderDto save(String name, AiProviderSettingsDto settings) {
        URI base = parseBaseUrl(settings.baseUrl());
        String model = settings.model();
        Integer timeout = settings.timeoutSeconds();
        String key = settings.apiKey();
        if (
            name.isBlank() ||
            name.length() > 80 ||
            model == null ||
            model.isBlank() ||
            model.length() > 160 ||
            timeout == null ||
            timeout < 1 ||
            timeout > 30 ||
            settings.enabled() == null ||
            (key != null && !key.matches("[!-~]{1,1024}"))
        ) {
            throw new ServiceException(PlatformErrorCode.AI_PROVIDER_CONFIG);
        }
        String url = base.toASCIIString().replaceAll("/+$", "");
        AiProviderDo previous = aiProviderMapper.selectById(name);
        if (
            previous != null &&
            previous.getEncryptedKey() != null &&
            key == null &&
            !url.equals(previous.getBaseUrl())
        ) {
            throw new ServiceException(PlatformErrorCode.AI_ENDPOINT_CHANGED);
        }
        AiProviderDo provider = new AiProviderDo();
        provider.setName(name);
        provider.setBaseUrl(url);
        provider.setModel(model);
        provider.setTimeoutSeconds(timeout);
        provider.setEnabled(settings.enabled());
        provider.setEncryptedKey(
            key == null
                ? previous == null
                    ? null
                    : previous.getEncryptedKey()
                : encryptor().encrypt(key)
        );
        if (previous == null) {
            insertProvider(provider);
        } else {
            updateProvider(previous, provider);
        }
        return toDto(provider);
    }

    private void insertProvider(AiProviderDo provider) {
        try {
            aiProviderMapper.insert(provider);
        } catch (DataAccessException exception) {
            if (aiProviderMapper.selectById(provider.getName()) == null) {
                throw exception;
            }
            throw new ServiceException(PlatformErrorCode.AI_CONFIG_CONFLICT);
        }
    }

    private void updateProvider(AiProviderDo previous, AiProviderDo provider) {
        LambdaUpdateWrapper<AiProviderDo> update = Wrappers.lambdaUpdate(
            AiProviderDo.class
        )
            .eq(AiProviderDo::getName, previous.getName())
            .eq(AiProviderDo::getBaseUrl, previous.getBaseUrl())
            .eq(AiProviderDo::getModel, previous.getModel())
            .eq(AiProviderDo::getTimeoutSeconds, previous.getTimeoutSeconds())
            .eq(AiProviderDo::getEnabled, previous.getEnabled())
            .set(AiProviderDo::getBaseUrl, provider.getBaseUrl())
            .set(AiProviderDo::getModel, provider.getModel())
            .set(AiProviderDo::getTimeoutSeconds, provider.getTimeoutSeconds())
            .set(AiProviderDo::getEnabled, provider.getEnabled())
            .set(AiProviderDo::getEncryptedKey, provider.getEncryptedKey());
        if (previous.getEncryptedKey() == null) {
            update.isNull(AiProviderDo::getEncryptedKey);
        } else {
            update.eq(
                AiProviderDo::getEncryptedKey,
                previous.getEncryptedKey()
            );
        }
        if (aiProviderMapper.update(update) == 0) {
            throw new ServiceException(PlatformErrorCode.AI_CONFIG_CONFLICT);
        }
    }

    private URI parseBaseUrl(String value) {
        try {
            URI uri = URI.create(value == null ? "" : value);
            if (
                value != null &&
                value.length() <= 512 &&
                "https".equalsIgnoreCase(uri.getScheme()) &&
                uri.getHost() != null &&
                uri.getUserInfo() == null &&
                uri.getQuery() == null &&
                uri.getFragment() == null
            ) {
                return uri;
            }
        } catch (IllegalArgumentException exception) {
            throw new ServiceException(PlatformErrorCode.AI_PROVIDER_CONFIG);
        }
        throw new ServiceException(PlatformErrorCode.AI_PROVIDER_CONFIG);
    }

    private AiProviderDto toDto(AiProviderDo provider) {
        return new AiProviderDto(
            provider.getName(),
            provider.getModel(),
            provider.getBaseUrl(),
            provider.getTimeoutSeconds(),
            provider.getEnabled(),
            provider.getEncryptedKey() != null
        );
    }

    private String decrypt(String encryptedKey) {
        try {
            return encryptor().decrypt(encryptedKey);
        } catch (IllegalStateException exception) {
            throw new ServiceException(PlatformErrorCode.AI_SECRET_UNAVAILABLE);
        }
    }

    private TextEncryptor encryptor() {
        if (!masterKey.matches("[0-9a-f]{64}")) {
            throw new ServiceException(PlatformErrorCode.AI_SECRET_UNAVAILABLE);
        }
        return Encryptors.delux(masterKey, "bf02b1cb7a39dc35");
    }
}
