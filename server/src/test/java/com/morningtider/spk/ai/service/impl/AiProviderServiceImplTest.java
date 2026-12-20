package com.morningtider.spk.ai.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.ai.component.AiRecipePricing;
import com.morningtider.spk.ai.component.AnthropicMessages;
import com.morningtider.spk.ai.dto.AiConnectivityDto;
import com.morningtider.spk.ai.entity.AiProviderDo;
import com.morningtider.spk.ai.entity.AiRecipePolicyDo;
import com.morningtider.spk.ai.mapper.AiProviderMapper;
import com.morningtider.spk.ai.mapper.AiRecipeCallMapper;
import com.morningtider.spk.common.component.ServiceException;
import java.lang.reflect.Proxy;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.test.util.ReflectionTestUtils;

class AiProviderServiceImplTest {

    // prettier-ignore
    @ParameterizedTest
    @CsvSource({ "1024, true, 512", "256, true, 256", "256, false, 0" })
    void chargesChangelogsToTheProjectBeforeSending(int tokenLimit
            , boolean reserved
            , int expectedTokens) throws Exception {
        String project = "private-project-id";
        List<HttpRequest> requests = new ArrayList<>();
        AiProviderServiceImpl service = provider("https://models.example/v1",
            "fixture-key",
            null,
            requests,
            List.of("""
                {"choices":[{"finish_reason":"stop","message":{"content":"修复启动失败。"}}]}
                """));
        List<String> reservations = new ArrayList<>();
        AiRecipeCallMapper calls = AiRecipeCallMapper.class.cast(Proxy.newProxyInstance(AiRecipeCallMapper.class.getClassLoader(),
                new Class<?>[] { AiRecipeCallMapper.class },
                (proxy, method, arguments) ->
                    switch (method.getName()) {
                        case "policy" -> {
                            assertEquals(project, arguments[0]);
                            yield new AiRecipePolicyDo("[\"fixture\"]", 3, tokenLimit);
                        }
                        case "reserve" -> {
                            assertTrue(requests.isEmpty());
                            assertEquals(3, arguments[3]);
                            reservations.add((String) arguments[0]);
                            yield reserved ? 1 : 0;
                        }
                        case "finish" -> null;
                        default -> throw new AssertionError(method.getName());
                    }));
        ReflectionTestUtils.setField(service, "recipeCallMapper", calls);
        ReflectionTestUtils.setField(service,
            "recipePricing",
            new AiRecipePricing());
        ObjectMapper mapper = new ObjectMapper();
        AiChangelogServiceImpl summaries = new AiChangelogServiceImpl();
        ReflectionTestUtils.setField(summaries, "providers", service);
        ReflectionTestUtils.setField(summaries, "mapper", mapper);
        String summary = summaries.summarize(project, "Fix startup");
        assertEquals(List.of(project), reservations);
        if (!reserved) {
            assertNull(summary);
            assertTrue(requests.isEmpty());
            return;
        }
        assertEquals("修复启动失败。", summary);
        assertEquals(1, requests.size());
        HttpRequest request = requests.getFirst();
        assertEquals(Duration.ofSeconds(3), request.timeout().orElseThrow());
        JsonNode body = mapper.readTree(requestBody(request));
        assertFalse(body.toString().contains(project));
        assertEquals("example/model", body.path("model").asText());
        assertEquals(expectedTokens, body.path("max_tokens").asInt());
    }

    @Test
    void refreshesAnthropicDraftModelsAcrossPagesWithoutSavingAProvider() {
        List<HttpRequest> requests = new ArrayList<>();
        AiProviderServiceImpl service = provider("https://api.anthropic.com/v1",
            null,
            AnthropicMessages.PROTOCOL,
            requests,
            List.of("""
                {"data":[{"id":"model-a","display_name":"Model A"}],"has_more":true,"last_id":"model-a"}
                """,
                """
                {"data":[{"id":"model-b","display_name":"Model B"}],"has_more":false}
                """));
        assertEquals(List.of("model-a", "model-b"),
            service
                .models(null,
                    "https://api.anthropic.com/v1",
                    AnthropicMessages.PROTOCOL,
                    10,
                    "temporary-fixture-key")
                .stream()
                .map(model -> model.id())
                .toList());
        assertEquals("limit=100&after_id=model-a",
            requests.get(1).uri().getRawQuery());
        assertEquals("Bearer temporary-fixture-key",
            requests.get(0).headers().firstValue("Authorization").orElseThrow());
    }

    @ParameterizedTest
    @CsvSource({
        "200, '{\"data\":[{\"id\":\"fixture-model\"}]}', true",
        "200, '{\"data\":[{\"id\":\"another-model\"}]}', false",
        "200, '{}', error",
        "302, '{}', error",
    })
    void checksModelListWithoutMakingExternalRequests(int status,
        String responseBody,
        String expected) throws Exception {
        AiProviderServiceImpl service = new AiProviderServiceImpl();
        ReflectionTestUtils.setField(service,
            "objectMapper",
            new ObjectMapper());
        byte[] payload = responseBody.getBytes(StandardCharsets.UTF_8);
        if ("error".equals(expected)) {
            assertThrows(ServiceException.class, () ->
                service.parseModelList(status, payload, "fixture-model"));
        } else {
            assertEquals(new AiConnectivityDto("fixture-model",
                    Boolean.parseBoolean(expected)),
                service.parseModelList(status, payload, "fixture-model"));
        }
    }

    @Test
    void cancelsAnExchangeThatDoesNotFinishBeforeTheDeadline() {
        CompletableFuture<HttpResponse<byte[]>> exchange =
            new CompletableFuture<>();
        ServiceException error = assertThrows(ServiceException.class, () ->
            AiProviderServiceImpl.awaitResponse(exchange, Duration.ofMillis(1)));
        assertEquals("0050009", error.getErrorCode());
        assertTrue(exchange.isCancelled());
    }

    @Test
    void checksOpenRouterPublicCatalogForTheExactModelAcrossPages() {
        List<HttpRequest> requests = new ArrayList<>();
        AiProviderServiceImpl service = provider("https://openrouter.ai/api/v1/",
            null,
            null,
            requests,
            List.of("""
                {"data":[{"id":"example/model:free"}],"total_count":2}
                """,
                """
                {"data":[{"id":"example/model"}],"total_count":2}
                """));
        assertEquals(new AiConnectivityDto("example/model", true),
            service.check("fixture"));
        assertEquals(List.of("https://openrouter.ai/api/v1/models?q=example%2Fmodel&limit=32&offset=0",
                "https://openrouter.ai/api/v1/models?q=example%2Fmodel&limit=32&offset=1"),
            requests
                .stream()
                .map(request -> request.uri().toString())
                .toList());
        assertTrue(requests
                .stream()
                .allMatch(request ->
                    request.headers().firstValue("Authorization").isEmpty()));
        assertThrows(ServiceException.class, () ->
            service.checkJsonOutput("fixture"));
        assertThrows(ServiceException.class, () ->
            service.checkToolCalls("fixture"));
        assertEquals(2, requests.size());
    }

    @ParameterizedTest
    @CsvSource({
        "https://openrouter.ai/api/v1, true",
        "https://openrouter.ai.example.org/api/v1, false",
    })
    void scopesStrictParameterRoutingToTheOfficialOpenRouterEndpoint(String baseUrl,
        boolean openRouter) {
        List<HttpRequest> requests = new ArrayList<>();
        String probeObject = "\"{\\\"ok\\\":true}\"";
        AiProviderServiceImpl service = provider(baseUrl,
            "fixture-key",
            null,
            requests,
            List.of("""
                {"choices":[{"finish_reason":"stop","message":{"content":%s}}]}
                """.formatted(probeObject),
                """
                {"choices":[{"finish_reason":"tool_calls","message":{"tool_calls":[
                  {"type":"function","function":{"name":"platform_probe","arguments":%s}}
                ]}}]}
                """.formatted(probeObject)));
        assertTrue(service.checkJsonOutput("fixture").available());
        assertTrue(service.checkToolCalls("fixture").available());
        for (HttpRequest request : requests) {
            assertEquals("Bearer fixture-key",
                request.headers().firstValue("Authorization").orElseThrow());
            String body = requestBody(request);
            if (openRouter) {
                assertTrue(body.contains("\"provider\":{\"require_parameters\":true}"));
            } else {
                assertFalse(body.contains("\"provider\""));
            }
        }
    }

    @Test
    void submitsNativeMessagesAndRecognizesOnlyCompleteNativeResponses() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        AiProviderServiceImpl service = provider("https://api.anthropic.com/v1",
            "fixture-key",
            AnthropicMessages.PROTOCOL,
            requests,
            List.of("""
                {"id":"example-model-20261201", "type":"model"}
                """,
                """
                {"stop_reason":"end_turn","content":[{"type":"text","text":"{\\\"ok\\\":true}"}]}
                """,
                """
                {"stop_reason":"tool_use","content":[{"type":"tool_use","name":"platform_probe","input":{"ok":true}}]}
                """,
                """
                {"stop_reason":"max_tokens","content":[{"type":"text","text":"{\\\"ok\\\":true}"}]}
                """));

        assertTrue(service.check("fixture").available());
        assertTrue(service.checkJsonOutput("fixture").available());
        assertTrue(service.checkToolCalls("fixture").available());
        assertFalse(service.checkJsonOutput("fixture").available());
        assertEquals("https://api.anthropic.com/v1/models/example%2Fmodel",
            requests.getFirst().uri().toString());
        for (HttpRequest request : requests) {
            assertEquals("Bearer fixture-key",
                request.headers().firstValue("Authorization").orElseThrow());
            assertEquals(AnthropicMessages.API_VERSION,
                request.headers().firstValue("anthropic-version").orElseThrow());
        }
        ObjectMapper mapper = new ObjectMapper();
        assertEquals("https://api.anthropic.com/v1/messages",
            requests.get(1).uri().toString());
        JsonNode json = mapper.readTree(requestBody(requests.get(1)));
        assertEquals("json_schema",
            json.at("/output_config/format/type").asText());
        assertEquals("boolean",
            json.at("/output_config/format/schema/properties/ok/type").asText());
        assertFalse(json.has("response_format"));
        JsonNode tools = mapper.readTree(requestBody(requests.get(2)));
        assertEquals("platform_probe", tools.at("/tool_choice/name").asText());
        assertEquals("boolean",
            tools.at("/tools/0/input_schema/properties/ok/type").asText());
    }

    @Test
    void keepsAnthropicUsageForRecipeAccounting() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        JsonNode normalized = AnthropicMessages.response(mapper,
            mapper.readTree("""
                {"stop_reason":"end_turn","content":[{"type":"text","text":"{\\\"summary\\\":\\\"fixture\\\"}"}],
                 "usage":{"input_tokens":72,"output_tokens":13}}
                """));
        assertEquals(72, normalized.at("/usage/prompt_tokens").asInt());
        assertEquals(13, normalized.at("/usage/completion_tokens").asInt());
        assertEquals("{\"summary\":\"fixture\"}",
            normalized.at("/choices/0/message/content").asText());
    }

    private AiProviderServiceImpl provider(String baseUrl,
        String key,
        String protocol,
        List<HttpRequest> requests,
        List<String> responses) {
        AiProviderDo provider = new AiProviderDo();
        provider.setName("fixture");
        provider.setBaseUrl(baseUrl);
        provider.setProtocol(protocol);
        provider.setEnabled(true);
        provider.setModel("example/model");
        provider.setTimeoutSeconds(3);
        String masterKey = "a".repeat(64);
        if (key != null) {
            provider.setEncryptedKey(Encryptors.delux(masterKey, "bf02b1cb7a39dc35").encrypt(key));
        }
        AiProviderMapper mapper = AiProviderMapper.class.cast(Proxy.newProxyInstance(AiProviderMapper.class.getClassLoader(),
                new Class<?>[] { AiProviderMapper.class },
                (proxy, method, arguments) -> {
                    if ("findProviders".equals(method.getName())) return List.of(provider);
                    assertEquals("findProvider", method.getName());
                    assertEquals("fixture", arguments[0]);
                    return provider;
                }));
        AiProviderServiceImpl service = new AiProviderServiceImpl() {
            @Override
            CompletableFuture<HttpResponse<byte[]>> exchange(HttpRequest request) {
                String response = responses.get(requests.size());
                requests.add(request);
                @SuppressWarnings("unchecked")
                HttpResponse<byte[]> reply =
                    (HttpResponse<byte[]>) Proxy.newProxyInstance(HttpResponse.class.getClassLoader(),
                        new Class<?>[] { HttpResponse.class },
                        (proxy, method, arguments) ->
                            switch (method.getName()) {
                                case "statusCode" -> 200;
                                case "body" -> response.getBytes(StandardCharsets.UTF_8);
                                default -> throw new AssertionError(method.getName());
                            });
                return CompletableFuture.completedFuture(reply);
            }
        };
        ReflectionTestUtils.setField(service, "aiProviderMapper", mapper);
        ReflectionTestUtils.setField(service, "masterKey", masterKey);
        ReflectionTestUtils.setField(service,
            "objectMapper",
            new ObjectMapper());
        return service;
    }

    private String requestBody(HttpRequest request) {
        CompletableFuture<String> result = new CompletableFuture<>();
        request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
                private final StringBuilder text = new StringBuilder();

                @Override
                public void onSubscribe(Flow.Subscription subscription) {
                    subscription.request(Long.MAX_VALUE);
                }

                @Override
                public void onNext(ByteBuffer item) {
                    text.append(StandardCharsets.UTF_8.decode(item));
                }

                @Override
                public void onError(Throwable failure) {
                    result.completeExceptionally(failure);
                }

                @Override
                public void onComplete() {
                    result.complete(text.toString());
                }
            });
        return result.join();
    }
}
