package com.morningtider.spk.ai.component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.ai.exception.AiErrorCode;
import com.morningtider.spk.ai.exception.AiException;
import com.morningtider.spk.platform.dto.ServicePolicy;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.stereotype.Component;

/** 连接管理员选定的 Streamable HTTP MCP 服务。 */
@Component
public class AiMcpClient {

    @Resource
    private PlatformSettingsService platformPolicy;

    private ServicePolicy options() {
        return platformPolicy == null
            ? ServicePolicy.defaults()
            : platformPolicy.automation().services();
    }

    private static final String VERSION = "2025-11-25";
    private static final Set<String> VERSIONS = Set.of(VERSION,
        "2025-06-18",
        "2025-03-26");
    private static final Duration TIMEOUT = Duration.ofSeconds(8);
    private final HttpClient http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(4))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();

    @Resource
    private ObjectMapper mapper;

    /** 可用于生成助手的只读工具定义。 */
    public record Tool(String name, String description, JsonNode inputSchema) {}

    /** 初始化会话并列出服务声明的只读工具。 */
    public List<Tool> tools(URI endpoint, String token) {
        Session session = initialize(endpoint, token);
        try {
            List<Tool> tools = new ArrayList<>();
            String cursor = "";
            for (int page = 0; page < 4; page++) {
                ObjectNode params = mapper.createObjectNode();
                if (!cursor.isEmpty()) params.put("cursor", cursor);
                JsonNode result = rpc(session, "tools/list", params, page + 2);
                JsonNode items = result.path("tools");
                if (!items.isArray()) throw unavailable();
                for (JsonNode item : items) {
                    String name = item.path("name").asText();
                    JsonNode schema = item.path("inputSchema");
                    if (item
                            .path("annotations")
                            .path("readOnlyHint")
                            .asBoolean(false) &&
                        name.matches("[a-zA-Z0-9_.-]{1,100}") &&
                        schema.isObject() &&
                        "object".equals(schema.path("type").asText()) &&
                        schema.toString().length() <= 12000) {
                        String description = item
                            .path("description")
                            .asText("");
                        tools.add(new Tool(name,
                                description.substring(0,
                                    Math.min(1000, description.length())),
                                schema));
                    }
                    if (tools.size() >= 100) return List.copyOf(tools);
                }
                String next = result.path("nextCursor").asText("");
                if (next.isEmpty()) break;
                if (next.equals(cursor) || next.length() > 512) throw unavailable();
                cursor = next;
            }
            return List.copyOf(tools);
        } finally {
            end(session);
        }
    }

    /** 在独立会话中调用已授权的只读工具，返回模型可使用的有限文本结果。 */
    public String call(URI endpoint,
        String token,
        String tool,
        JsonNode arguments) {
        if (arguments == null ||
            !arguments.isObject() ||
            arguments.toString().length() > 12000) {
            throw new AiException(AiErrorCode.AI_MCP_INVALID);
        }
        Session session = initialize(endpoint, token);
        try {
            ObjectNode params = mapper.createObjectNode().put("name", tool);
            params.set("arguments", arguments);
            JsonNode result = rpc(session, "tools/call", params, 2);
            JsonNode content = result.has("structuredContent")
                ? result.path("structuredContent")
                : result.path("content");
            String text = content.toString();
            if (text.length() > 16000) throw unavailable();
            return text;
        } finally {
            end(session);
        }
    }

    private Session initialize(URI endpoint, String token) {
        Session initial = new Session(endpoint, token, null, null);
        ObjectNode params = mapper
            .createObjectNode()
            .put("protocolVersion", VERSION);
        params
            .putObject("clientInfo")
            .put("name", "sspks-workbench")
            .put("version", "1");
        params.putObject("capabilities");
        HttpResponse<byte[]> response = post(initial, "initialize", params, 1);
        JsonNode result = result(response, 1);
        String version = result.path("protocolVersion").asText();
        if (!VERSIONS.contains(version)) throw unavailable();
        String id = response
            .headers()
            .firstValue("Mcp-Session-Id")
            .orElse(null);
        if (id != null && !id.matches("[!-~]{1,512}")) throw unavailable();
        Session session = new Session(endpoint, token, id, version);
        HttpResponse<byte[]> initialized = post(session,
            "notifications/initialized",
            null,
            null);
        if (initialized.statusCode() != 202 &&
            initialized.statusCode() != 200 &&
            initialized.statusCode() != 204) throw unavailable();
        return session;
    }

    private JsonNode rpc(Session session,
        String method,
        ObjectNode params,
        int id) {
        return result(post(session, method, params, id), id);
    }

    private HttpResponse<byte[]> post(Session session,
        String method,
        ObjectNode params,
        Integer id) {
        ObjectNode message = mapper
            .createObjectNode()
            .put("jsonrpc", "2.0")
            .put("method", method);
        if (id != null) message.put("id", id);
        if (params != null) message.set("params", params);
        return send(request(session)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(message.toString()))
                .build());
    }

    private HttpRequest.Builder request(Session session) {
        HttpRequest.Builder request = HttpRequest.newBuilder(session.endpoint())
            .timeout(Duration.ofSeconds(options().mcpSeconds()))
            .header("Accept", "application/json, text/event-stream");
        if (session.token() != null) request.header("Authorization",
            "Bearer " + session.token());
        if (session.id() != null) request.header("Mcp-Session-Id",
            session.id());
        if (session.version() != null) request.header("MCP-Protocol-Version",
            session.version());
        return request;
    }

    private void end(Session session) {
        if (session.id() == null) return;
        try {
            send(request(session).timeout(Duration.ofSeconds(2)).DELETE().build());
        } catch (AiException ignored) {
            // 部分 MCP 服务不接受客户端结束会话。
        }
    }

    HttpResponse<byte[]> send(HttpRequest request) {
        CompletableFuture<HttpResponse<byte[]>> pending = http.sendAsync(request,
            ignored -> new ModelListBodySubscriber());
        try {
            return pending.get(request.timeout().orElse(TIMEOUT).toNanos(),
                TimeUnit.NANOSECONDS);
        } catch (InterruptedException exception) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (ExecutionException | TimeoutException exception) {
            pending.cancel(true);
            throw unavailable();
        }
    }

    private JsonNode result(HttpResponse<byte[]> response, int id) {
        if (response.statusCode() != 200) throw unavailable();
        try {
            String type = response
                .headers()
                .firstValue("Content-Type")
                .orElse("");
            if (type.startsWith("text/event-stream")) {
                String events = new String(response.body(),
                    StandardCharsets.UTF_8);
                for (String event : events.split("\\R\\s*\\R")) {
                    StringBuilder data = new StringBuilder();
                    for (String line : event.split("\\R")) {
                        if (line.startsWith("data:")) data.append(line.substring(5).stripLeading()).append('\n');
                    }
                    if (data.isEmpty()) continue;
                    JsonNode message = mapper.readTree(data.toString());
                    if (message != null && message.path("id").asInt(-1) == id) return checked(message, id);
                }
                throw unavailable();
            }
            return checked(mapper.readTree(response.body()), id);
        } catch (IOException exception) {
            throw unavailable();
        }
    }

    private JsonNode checked(JsonNode message, int id) {
        if (message == null ||
            !"2.0".equals(message.path("jsonrpc").asText()) ||
            message.path("id").asInt(-1) != id ||
            !message.path("result").isObject()) throw unavailable();
        return message.path("result");
    }

    private AiException unavailable() {
        return new AiException(AiErrorCode.AI_MCP_UNAVAILABLE);
    }

    private record Session(URI endpoint,
        String token,
        String id,
        String version) {}
}
