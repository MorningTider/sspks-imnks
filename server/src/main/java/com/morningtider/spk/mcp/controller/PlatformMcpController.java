package com.morningtider.spk.mcp.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.mcp.dto.McpAccessTokenDto;
import com.morningtider.spk.mcp.service.McpAccessTokenService;
import com.morningtider.spk.mcp.service.McpToolService;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** 供服务端 AI 客户端使用的无状态 Streamable HTTP MCP 入口。 */
@RestController
public class PlatformMcpController {

    public static final String PATH = "/api/public/mcp";
    private static final int MAX_REQUEST_BYTES = 64 * 1024;
    private static final String MODERN = "2026-07-28";
    private static final String LEGACY = "2025-11-25";
    private static final List<String> LEGACY_VERSIONS = List.of(LEGACY,
        "2025-06-18",
        "2025-03-26");
    private static final List<String> SUPPORTED = List.of(MODERN,
        LEGACY,
        "2025-06-18",
        "2025-03-26");

    @Resource
    private ObjectMapper mapper;

    @Resource
    private McpAccessTokenService tokens;

    @Resource
    private McpToolService tools;

    /** 验证独立令牌并处理一个有界的 MCP 请求或通知。 */
    @PostMapping(path = PATH,
        consumes = MediaType.APPLICATION_JSON_VALUE,
        produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ObjectNode> receive(HttpServletRequest request) throws IOException {
        if (request.getHeader(HttpHeaders.ORIGIN) != null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .cacheControl(CacheControl.noStore())
                .build();
        }
        Optional<McpAccessTokenDto> token = tokens.authenticate(request.getHeader(HttpHeaders.AUTHORIZATION));
        if (token.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.WWW_AUTHENTICATE,
                    "Bearer realm=\"sspks-mcp\"")
                .build();
        }
        byte[] input = request
            .getInputStream()
            .readNBytes(MAX_REQUEST_BYTES + 1);
        if (input.length > MAX_REQUEST_BYTES) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .cacheControl(CacheControl.noStore())
                .build();
        }
        JsonNode body;
        try {
            body = mapper
                .reader()
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .readTree(input);
        } catch (JsonProcessingException error) {
            return failure(HttpStatus.BAD_REQUEST,
                NullNode.getInstance(),
                -32700,
                "Parse error",
                null);
        }
        if (body == null ||
            !body.isObject() ||
            !"2.0".equals(body.path("jsonrpc").asText()) ||
            !body.path("method").isTextual() ||
            body.has("result") ||
            body.has("error") ||
            (body.has("params") && !body.path("params").isObject())) {
            return failure(HttpStatus.BAD_REQUEST,
                NullNode.getInstance(),
                -32600,
                "Invalid request",
                null);
        }
        JsonNode id = body.path("id");
        String method = body.path("method").textValue();
        if (id.isMissingNode()) {
            return method.startsWith("notifications/")
                ? ResponseEntity.accepted()
                      .cacheControl(CacheControl.noStore())
                      .build()
                : failure(HttpStatus.BAD_REQUEST,
                      NullNode.getInstance(),
                      -32600,
                      "A request id is required",
                      null);
        }
        if (!id.isIntegralNumber() && !id.isTextual()) {
            return failure(HttpStatus.BAD_REQUEST,
                NullNode.getInstance(),
                -32600,
                "Invalid request id",
                null);
        }
        JsonNode params = body.path("params");
        String versionHeader = request.getHeader("MCP-Protocol-Version");
        JsonNode meta = params.path("_meta");
        String version = meta
            .path("io.modelcontextprotocol/protocolVersion")
            .asText();
        boolean modern =
            !version.isEmpty() ||
            "server/discover".equals(method) ||
            (versionHeader != null && !LEGACY_VERSIONS.contains(versionHeader));
        if (modern) {
            if (version.isEmpty() ||
                !version.equals(versionHeader) ||
                !method.equals(request.getHeader("Mcp-Method")) ||
                ("tools/call".equals(method) &&
                    !params.path("name").asText().equals(toolHeader(request)))) {
                return failure(HttpStatus.BAD_REQUEST,
                    id,
                    -32020,
                    "Missing or mismatched MCP routing headers",
                    null);
            }
            if (!MODERN.equals(version)) {
                ObjectNode data = mapper
                    .createObjectNode()
                    .put("requested", version);
                data.set("supported", mapper.valueToTree(SUPPORTED));
                return failure(HttpStatus.BAD_REQUEST,
                    id,
                    -32022,
                    "Unsupported protocol version",
                    data);
            }
            if (!meta.path("io.modelcontextprotocol/clientInfo").isObject() ||
                !meta
                    .path("io.modelcontextprotocol/clientCapabilities")
                    .isObject()) {
                return failure(HttpStatus.BAD_REQUEST,
                    id,
                    -32602,
                    "Missing MCP client metadata",
                    null);
            }
        }

        ObjectNode result;
        switch (method) {
            case "initialize" -> {
                if (modern) {
                    return failure(HttpStatus.NOT_FOUND,
                        id,
                        -32601,
                        "Method not found",
                        null);
                }
                result = initialize(params);
            }
            case "server/discover" -> result = discover();
            case "ping" -> result = mapper.createObjectNode();
            case "tools/list" -> {
                result = modern ? privateCache() : mapper.createObjectNode();
                result.set("tools", tools.list(token.get()));
            }
            case "tools/call" -> result = invoke(token.get(), params);
            default -> {
                return failure(modern ? HttpStatus.NOT_FOUND : HttpStatus.OK,
                    id,
                    -32601,
                    "Method not found",
                    null);
            }
        }
        if (modern) {
            result.put("resultType", "complete");
            result
                .putObject("_meta")
                .set("io.modelcontextprotocol/serverInfo", serverInfo());
        }
        ObjectNode response = envelope(id);
        response.set("result", result);
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(response);
    }

    private String toolHeader(HttpServletRequest request) {
        String name = request.getHeader("Mcp-Name");
        if (name != null && name.startsWith("=?base64?") && name.endsWith("?=")) {
            try {
                return new String(Base64.getDecoder().decode(name.substring(9, name.length() - 2)),
                    StandardCharsets.UTF_8);
            } catch (IllegalArgumentException error) {
                return null;
            }
        }
        return name;
    }

    private ObjectNode initialize(JsonNode params) {
        String requested = params.path("protocolVersion").asText();
        ObjectNode result = mapper
            .createObjectNode()
            .put("protocolVersion",
                LEGACY_VERSIONS.contains(requested) ? requested : LEGACY);
        result.set("serverInfo", serverInfo());
        result.putObject("capabilities").putObject("tools");
        return result;
    }

    private ObjectNode discover() {
        ObjectNode result = privateCache();
        result.set("supportedVersions", mapper.valueToTree(SUPPORTED));
        result.putObject("capabilities").putObject("tools");
        return result;
    }

    private ObjectNode privateCache() {
        return mapper
            .createObjectNode()
            .put("ttlMs", 0)
            .put("cacheScope", "private");
    }

    private ObjectNode serverInfo() {
        return mapper
            .createObjectNode()
            .put("name", "sspks-workbench")
            .put("version", "1.0.0");
    }

    private ObjectNode invoke(McpAccessTokenDto token, JsonNode params) {
        try {
            JsonNode data = tools.call(token,
                params.path("name").asText(),
                params.path("arguments"));
            ObjectNode result = toolResult(data.toString(), false);
            result.set("structuredContent", data);
            return result;
        } catch (IllegalArgumentException | ServiceException error) {
            return toolResult(error.getMessage(), true);
        }
    }

    private ObjectNode toolResult(String text, boolean error) {
        ObjectNode result = mapper.createObjectNode().put("isError", error);
        result
            .putArray("content")
            .addObject()
            .put("type", "text")
            .put("text", text);
        return result;
    }

    private ResponseEntity<ObjectNode> failure(HttpStatus status,
        JsonNode id,
        int code,
        String message,
        ObjectNode data) {
        ObjectNode response = envelope(id);
        ObjectNode error = response
            .putObject("error")
            .put("code", code)
            .put("message", message);
        if (data != null) {
            error.set("data", data);
        }
        return ResponseEntity.status(status)
            .cacheControl(CacheControl.noStore())
            .body(response);
    }

    private ObjectNode envelope(JsonNode id) {
        ObjectNode response = mapper.createObjectNode().put("jsonrpc", "2.0");
        response.set("id", id);
        return response;
    }
}
