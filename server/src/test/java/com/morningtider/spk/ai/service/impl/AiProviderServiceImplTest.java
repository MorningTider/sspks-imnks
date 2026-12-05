package com.morningtider.spk.ai.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.ai.dto.AiConnectivityDto;
import com.morningtider.spk.ai.entity.AiProviderDo;
import com.morningtider.spk.ai.mapper.AiProviderMapper;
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

    private AiProviderServiceImpl provider(String baseUrl,
        String key,
        List<HttpRequest> requests,
        List<String> responses) {
        AiProviderDo provider = new AiProviderDo();
        provider.setBaseUrl(baseUrl);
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
                    assertEquals("selectById", method.getName());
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
