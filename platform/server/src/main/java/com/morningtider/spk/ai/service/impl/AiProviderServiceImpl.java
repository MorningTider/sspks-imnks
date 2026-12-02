package com.morningtider.spk.ai.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.ai.component.ModelListBodySubscriber;
import com.morningtider.spk.ai.dto.AiConnectivityDto;
import com.morningtider.spk.ai.dto.AiProviderDto;
import com.morningtider.spk.ai.dto.AiProviderSettingsDto;
import com.morningtider.spk.ai.entity.AiProviderDo;
import com.morningtider.spk.ai.exception.AiErrorCode;
import com.morningtider.spk.ai.exception.AiException;
import com.morningtider.spk.ai.mapper.AiProviderMapper;
import com.morningtider.spk.ai.service.AiProviderService;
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
        AiProviderDo provider = requireEnabledProvider(name);
        URI base = parseBaseUrl(provider.getBaseUrl());
        String model = provider.getModel();
        Duration timeout = Duration.ofSeconds(provider.getTimeoutSeconds());
        String key = decrypt(provider.getEncryptedKey());
        HttpRequest request = HttpRequest.newBuilder(URI.create(base.toASCIIString().replaceAll("/+$", "") + "/models"))
            .timeout(timeout)
            .header("Authorization", "Bearer " + key)
            .header("Accept", "application/json")
            .GET()
            .build();
        CompletableFuture<HttpResponse<byte[]>> exchange = client.sendAsync(request,
            responseInfo -> new ModelListBodySubscriber());
        try {
            HttpResponse<byte[]> response = awaitResponse(exchange, timeout);
            return parseModelList(response.statusCode(),
                response.body(),
                model);
        } catch (IOException exception) {
            throw new AiException(AiErrorCode.AI_PROVIDER_UNAVAILABLE);
        }
    }

    @Override
    public AiConnectivityDto checkJsonOutput(String name) {
        AiProviderDo provider = requireEnabledProvider(name);
        ObjectNode payload = probePayload(provider.getModel(),
            "Return only this JSON object: {\"ok\":true}");
        payload.putObject("response_format").put("type", "json_object");
        JsonNode choice = probeChoice(provider,
            payload,
            AiErrorCode.AI_JSON_PROBE_FAILED);
        JsonNode content = choice.path("message").path("content");
        boolean matches =
            "stop".equals(choice.path("finish_reason").asText()) &&
            matchesProbeObject(content, AiErrorCode.AI_JSON_PROBE_FAILED);
        return new AiConnectivityDto(provider.getModel(), matches);
    }

    @Override
    public AiConnectivityDto checkToolCalls(String name) {
        AiProviderDo provider = requireEnabledProvider(name);
        ObjectNode payload = probePayload(provider.getModel(),
            "Call platform_probe with the JSON argument {\"ok\":true}.");
        ObjectNode function = payload
            .putArray("tools")
            .addObject()
            .put("type", "function")
            .putObject("function");
        function
            .put("name", "platform_probe")
            .put("description",
                "A capability test that confirms an input boolean.");
        ObjectNode parameters = function
            .putObject("parameters")
            .put("type", "object")
            .put("additionalProperties", false);
        parameters
            .putObject("properties")
            .putObject("ok")
            .put("type", "boolean");
        parameters.putArray("required").add("ok");
        JsonNode choice = probeChoice(provider,
            payload,
            AiErrorCode.AI_TOOL_PROBE_FAILED);
        JsonNode calls = choice.path("message").path("tool_calls");
        JsonNode call = calls.path(0);
        boolean matches =
            "tool_calls".equals(choice.path("finish_reason").asText()) &&
            calls.isArray() &&
            calls.size() == 1 &&
            "function".equals(call.path("type").asText()) &&
            "platform_probe".equals(call.path("function").path("name").asText()) &&
            matchesProbeObject(call.path("function").path("arguments"),
                AiErrorCode.AI_TOOL_PROBE_FAILED);
        return new AiConnectivityDto(provider.getModel(), matches);
    }

    private ObjectNode probePayload(String model, String instruction) {
        ObjectNode payload = objectMapper
            .createObjectNode()
            .put("model", model)
            .put("max_tokens", 128)
            .put("stream", false);
        payload
            .putArray("messages")
            .addObject()
            .put("role", "user")
            .put("content", instruction);
        return payload;
    }

    private JsonNode probeChoice(AiProviderDo provider,
        ObjectNode payload,
        AiErrorCode errorCode) {
        URI base = parseBaseUrl(provider.getBaseUrl());
        Duration timeout = Duration.ofSeconds(provider.getTimeoutSeconds());
        HttpRequest request = HttpRequest.newBuilder(URI.create(base.toASCIIString().replaceAll("/+$", "") + "/chat/completions"))
            .timeout(timeout)
            .header("Authorization",
                "Bearer " + decrypt(provider.getEncryptedKey()))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
            .build();
        try {
            HttpResponse<byte[]> response = awaitResponse(client.sendAsync(request, info ->
                    new ModelListBodySubscriber()),
                timeout);
            if (response.statusCode() != 200 ||
                response.body().length > ModelListBodySubscriber.MAX_BYTES) {
                throw new AiException(errorCode);
            }
            JsonNode body = objectMapper.readTree(response.body());
            return body == null
                ? objectMapper.missingNode()
                : body.path("choices").path(0);
        } catch (IOException exception) {
            throw new AiException(errorCode);
        }
    }

    private boolean matchesProbeObject(JsonNode content,
        AiErrorCode errorCode) {
        if (!content.isTextual() || content.asText().isBlank()) {
            return false;
        }
        try {
            JsonNode object = objectMapper
                .reader()
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .readTree(content.asText());
            return (object != null &&
                object.isObject() &&
                object.size() == 1 &&
                object.path("ok").isBoolean() &&
                object.path("ok").booleanValue());
        } catch (IOException exception) {
            throw new AiException(errorCode);
        }
    }

    private AiProviderDo requireEnabledProvider(String name) {
        AiProviderDo provider = aiProviderMapper.selectById(name);
        if (provider == null) {
            throw new AiException(AiErrorCode.AI_PROVIDER_NOT_FOUND);
        }
        if (!provider.getEnabled()) {
            throw new AiException(AiErrorCode.AI_PROVIDER_DISABLED);
        }
        if (provider.getEncryptedKey() == null) {
            throw new AiException(AiErrorCode.AI_CREDENTIAL_MISSING);
        }
        return provider;
    }

    static HttpResponse<byte[]> awaitResponse(CompletableFuture<HttpResponse<byte[]>> exchange,
        Duration timeout) {
        try {
            return exchange.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException exception) {
            exchange.cancel(true);
            throw new AiException(AiErrorCode.AI_PROVIDER_TIMEOUT);
        } catch (InterruptedException exception) {
            exchange.cancel(true);
            Thread.currentThread().interrupt();
            throw new AiException(AiErrorCode.AI_PROVIDER_UNAVAILABLE);
        } catch (ExecutionException exception) {
            if (exception.getCause() instanceof HttpTimeoutException) {
                throw new AiException(AiErrorCode.AI_PROVIDER_TIMEOUT);
            }
            throw new AiException(AiErrorCode.AI_PROVIDER_UNAVAILABLE);
        }
    }

    AiConnectivityDto parseModelList(int status,
        byte[] payload,
        String model) throws IOException {
        if (status != 200 || payload.length > ModelListBodySubscriber.MAX_BYTES) {
            throw new AiException(AiErrorCode.AI_PROVIDER_UNAVAILABLE);
        }
        JsonNode body = objectMapper.readTree(payload);
        JsonNode models = body == null ? null : body.path("data");
        if (models == null || !models.isArray()) {
            throw new AiException(AiErrorCode.AI_PROVIDER_UNAVAILABLE);
        }
        boolean available = StreamSupport.stream(models.spliterator(),
            false).anyMatch(item -> model.equals(item.path("id").asText()));
        return new AiConnectivityDto(model, available);
    }

    @Override
    public List<AiProviderDto> list() {
        return aiProviderMapper
            .selectList(Wrappers.lambdaQuery(AiProviderDo.class).orderByAsc(AiProviderDo::getName))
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
        if (name.isBlank() ||
            name.length() > 80 ||
            model == null ||
            model.isBlank() ||
            model.length() > 160 ||
            timeout == null ||
            timeout < 1 ||
            timeout > 30 ||
            settings.enabled() == null ||
            (key != null && !key.matches("[!-~]{1,1024}"))) {
            throw new AiException(AiErrorCode.AI_PROVIDER_CONFIG);
        }
        String url = base.toASCIIString().replaceAll("/+$", "");
        AiProviderDo previous = aiProviderMapper.selectById(name);
        if (previous != null &&
            previous.getEncryptedKey() != null &&
            key == null &&
            !url.equals(previous.getBaseUrl())) {
            throw new AiException(AiErrorCode.AI_ENDPOINT_CHANGED);
        }
        AiProviderDo provider = new AiProviderDo();
        provider.setName(name);
        provider.setBaseUrl(url);
        provider.setModel(model);
        provider.setTimeoutSeconds(timeout);
        provider.setEnabled(settings.enabled());
        provider.setEncryptedKey(key == null
                ? previous == null
                    ? null
                    : previous.getEncryptedKey()
                : encryptor().encrypt(key));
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
            throw new AiException(AiErrorCode.AI_CONFIG_CONFLICT);
        }
    }

    private void updateProvider(AiProviderDo previous, AiProviderDo provider) {
        LambdaUpdateWrapper<AiProviderDo> update = Wrappers.lambdaUpdate(AiProviderDo.class)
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
            update.eq(AiProviderDo::getEncryptedKey,
                previous.getEncryptedKey());
        }
        if (aiProviderMapper.update(update) == 0) {
            throw new AiException(AiErrorCode.AI_CONFIG_CONFLICT);
        }
    }

    private URI parseBaseUrl(String value) {
        try {
            URI uri = URI.create(value == null ? "" : value);
            if (value != null &&
                value.length() <= 512 &&
                "https".equalsIgnoreCase(uri.getScheme()) &&
                uri.getHost() != null &&
                uri.getUserInfo() == null &&
                uri.getQuery() == null &&
                uri.getFragment() == null) {
                return uri;
            }
        } catch (IllegalArgumentException exception) {
            throw new AiException(AiErrorCode.AI_PROVIDER_CONFIG);
        }
        throw new AiException(AiErrorCode.AI_PROVIDER_CONFIG);
    }

    private AiProviderDto toDto(AiProviderDo provider) {
        return new AiProviderDto(provider.getName(),
            provider.getModel(),
            provider.getBaseUrl(),
            provider.getTimeoutSeconds(),
            provider.getEnabled(),
            provider.getEncryptedKey() != null);
    }

    private String decrypt(String encryptedKey) {
        try {
            return encryptor().decrypt(encryptedKey);
        } catch (IllegalStateException exception) {
            throw new AiException(AiErrorCode.AI_SECRET_UNAVAILABLE);
        }
    }

    private TextEncryptor encryptor() {
        if (!masterKey.matches("[0-9a-f]{64}")) {
            throw new AiException(AiErrorCode.AI_SECRET_UNAVAILABLE);
        }
        return Encryptors.delux(masterKey, "bf02b1cb7a39dc35");
    }
}
