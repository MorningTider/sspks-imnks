package com.morningtider.spk.ai.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.ai.dto.AiConnectivityDto;
import com.morningtider.spk.common.component.ServiceException;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

class AiProviderServiceImplTest {

    @ParameterizedTest
    @CsvSource({
        "200, '{\"data\":[{\"id\":\"fixture-model\"}]}', true",
        "200, '{\"data\":[{\"id\":\"another-model\"}]}', false",
        "200, '{}', error",
        "302, '{}', error",
    })
    void checksModelListWithoutMakingExternalRequests(
        int status,
        String responseBody,
        String expected
    ) throws Exception {
        AiProviderServiceImpl service = new AiProviderServiceImpl();
        ReflectionTestUtils.setField(
            service,
            "objectMapper",
            new ObjectMapper()
        );
        byte[] payload = responseBody.getBytes(StandardCharsets.UTF_8);
        if ("error".equals(expected)) {
            assertThrows(ServiceException.class, () ->
                service.parseModelList(status, payload, "fixture-model")
            );
        } else {
            assertEquals(
                new AiConnectivityDto(
                    "fixture-model",
                    Boolean.parseBoolean(expected)
                ),
                service.parseModelList(status, payload, "fixture-model")
            );
        }
    }

    @Test
    void cancelsAnExchangeThatDoesNotFinishBeforeTheDeadline() {
        CompletableFuture<HttpResponse<byte[]>> exchange =
            new CompletableFuture<>();
        ServiceException error = assertThrows(ServiceException.class, () ->
            AiProviderServiceImpl.awaitResponse(exchange, Duration.ofMillis(1))
        );
        assertEquals("0050009", error.getErrorCode());
        assertTrue(exchange.isCancelled());
    }
}
