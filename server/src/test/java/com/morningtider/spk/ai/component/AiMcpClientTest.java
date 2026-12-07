package com.morningtider.spk.ai.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class AiMcpClientTest {

    @Test
    void filtersWritableToolsAndCarriesTheMcpSession() {
        List<HttpRequest> requests = new ArrayList<>();
        AiMcpClient client = new AiMcpClient() {
            @Override
            HttpResponse<byte[]> send(HttpRequest request) {
                requests.add(request);
                return switch (requests.size()) {
                    case 1 -> reply(200,
                        Map.of("Mcp-Session-Id", List.of("fixture-session")),
                        """
                        {"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-11-25"}}
                        """);
                    case 2 -> reply(202, Map.of(), "");
                    case 3 -> reply(200,
                        Map.of("Content-Type", List.of("text/event-stream")),
                        """
                        event: message
                        data: {"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"lookup","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":true}},{"name":"write","inputSchema":{"type":"object"}}]}}

                        """);
                    default -> reply(204, Map.of(), "");
                };
            }
        };
        ReflectionTestUtils.setField(client, "mapper", new ObjectMapper());
        assertEquals(List.of("lookup"),
            client
                .tools(URI.create("https://mcp.example/stream"), "fixture-key")
                .stream()
                .map(AiMcpClient.Tool::name)
                .toList());
        assertEquals("fixture-session",
            requests.get(2).headers().firstValue("Mcp-Session-Id").orElseThrow());
        assertEquals("2025-11-25",
            requests
                .get(2)
                .headers()
                .firstValue("MCP-Protocol-Version")
                .orElseThrow());
        assertEquals("DELETE", requests.getLast().method());
        assertTrue(requests
                .stream()
                .allMatch(request ->
                    request
                        .headers()
                        .firstValue("Authorization")
                        .orElseThrow()
                        .equals("Bearer fixture-key")));
    }

    @SuppressWarnings("unchecked")
    private HttpResponse<byte[]> reply(int status,
        Map<String, List<String>> headers,
        String body) {
        return (HttpResponse<byte[]>) Proxy.newProxyInstance(HttpResponse.class.getClassLoader(),
            new Class<?>[] { HttpResponse.class },
            (proxy, method, arguments) ->
                switch (method.getName()) {
                    case "statusCode" -> status;
                    case "headers" -> HttpHeaders.of(headers,
                        (name, value) -> true);
                    case "body" -> body.getBytes(StandardCharsets.UTF_8);
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}
