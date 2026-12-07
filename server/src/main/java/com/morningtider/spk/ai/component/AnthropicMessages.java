package com.morningtider.spk.ai.component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.ai.exception.AiErrorCode;
import java.util.List;

/**
 * 在平台的生成请求和 Anthropic Messages 协议之间转换消息、工具及用量。
 */
public final class AnthropicMessages {

    public static final String PROTOCOL = "ANTHROPIC_MESSAGES";
    public static final String API_VERSION = "2026-10-21";

    private AnthropicMessages() {}

    /**
     * 为 Anthropic 的消息接口准备请求体。
     *
     * @param mapper 用于构建请求体
     * @param original 平台的原始生成请求
     * @param operation 请求所对应的能力检查或配方操作
     * @return Messages API 请求体
     */
    public static ObjectNode request(ObjectMapper mapper,
        ObjectNode original,
        AiErrorCode operation) {
        ObjectNode body = original.deepCopy();
        if (body.remove("response_format") != null) {
            ObjectNode format = body
                .putObject("output_config")
                .putObject("format")
                .put("type", "json_schema");
            format.set("schema", outputSchema(mapper, operation));
        }
        JsonNode originalTools = body.remove("tools");
        if (originalTools != null) {
            ArrayNode tools = body.putArray("tools");
            for (JsonNode entry : originalTools) {
                JsonNode function = entry.path("function");
                tools
                    .addObject()
                    .put("name", function.path("name").asText())
                    .put("description", function.path("description").asText())
                    .set("input_schema", function.path("parameters"));
            }
            if ("auto".equals(body.path("tool_choice").asText())) {
                body.putObject("tool_choice").put("type", "auto");
            } else {
                body.putObject("tool_choice")
                    .put("type", "tool")
                    .put("name",
                        originalTools
                            .path(0)
                            .path("function")
                            .path("name")
                            .asText());
            }
        }
        adaptMessages(mapper, body, operation);
        return body;
    }

    private static void adaptMessages(ObjectMapper mapper,
        ObjectNode body,
        AiErrorCode operation) {
        if (operation != AiErrorCode.AI_DRAFT_INVALID) return;
        JsonNode original = body.remove("messages");
        ArrayNode messages = body.putArray("messages");
        StringBuilder system = new StringBuilder();
        for (JsonNode message : original) {
            String role = message.path("role").asText();
            String text = message.path("content").asText("");
            if ("system".equals(role)) {
                system.append(text).append('\n');
            } else if ("tool".equals(role)) {
                JsonNode previous = messages.isEmpty()
                    ? null
                    : messages.get(messages.size() - 1);
                ArrayNode blocks =
                    previous != null &&
                    "user".equals(previous.path("role").asText()) &&
                    previous.path("content").isArray()
                        ? (ArrayNode) previous.path("content")
                        : messages
                              .addObject()
                              .put("role", "user")
                              .putArray("content");
                blocks
                    .addObject()
                    .put("type", "tool_result")
                    .put("tool_use_id", message.path("tool_call_id").asText())
                    .put("content", text);
            } else if (message.path("tool_calls").isArray()) {
                ArrayNode blocks = messages
                    .addObject()
                    .put("role", "assistant")
                    .putArray("content");
                if (!text.isBlank()) blocks
                    .addObject()
                    .put("type", "text")
                    .put("text", text);
                for (JsonNode call : message.path("tool_calls")) {
                    JsonNode function = call.path("function");
                    try {
                        blocks
                            .addObject()
                            .put("type", "tool_use")
                            .put("id", call.path("id").asText())
                            .put("name", function.path("name").asText())
                            .set("input",
                                mapper.readTree(function.path("arguments").asText("{}")));
                    } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
                        throw new com.morningtider.spk.ai.exception.AiException(operation);
                    }
                }
            } else {
                messages.addObject().put("role", role).put("content", text);
            }
        }
        if (!system.isEmpty()) body.put("system", system.toString());
    }

    private static ObjectNode outputSchema(ObjectMapper mapper,
        AiErrorCode operation) {
        ObjectNode schema = mapper
            .createObjectNode()
            .put("type", "object")
            .put("additionalProperties", false);
        ObjectNode properties = schema.putObject("properties");
        ArrayNode required = schema.putArray("required");
        if (operation == AiErrorCode.AI_JSON_PROBE_FAILED) {
            properties.putObject("ok").put("type", "boolean");
            required.add("ok");
            return schema;
        }
        for (String field : List.of("deploymentMode", "summary")) {
            properties.putObject(field).put("type", "string");
            required.add(field);
        }
        for (String field : List.of("template",
            "workDirectory",
            "artifactPath",
            "packageInfo",
            "serviceScript")) {
            properties
                .putObject(field)
                .putArray("type")
                .add("string")
                .add("null");
            required.add(field);
        }
        return schema;
    }

    /**
     * 规范化生成结果，以便沿用平台对 JSON、工具调用以及模型用量的校验。
     *
     * @param mapper 用于构建生成结果
     * @param body Messages API 响应体
     * @return 平台生成结果
     */
    public static JsonNode response(ObjectMapper mapper, JsonNode body) {
        ObjectNode outcome = mapper.createObjectNode();
        if (body == null || !body.path("content").isArray()) {
            return outcome;
        }
        ObjectNode usage = outcome.putObject("usage");
        usage.set("prompt_tokens", body.path("usage").get("input_tokens"));
        usage.set("completion_tokens", body.path("usage").get("output_tokens"));

        ObjectNode choice = outcome.putArray("choices").addObject();
        String stopReason = body.path("stop_reason").asText();
        choice.put("finish_reason",
            switch (stopReason) {
                case "end_turn" -> "stop";
                case "tool_use" -> "tool_calls";
                default -> "";
            });
        ObjectNode message = choice.putObject("message");
        StringBuilder text = new StringBuilder();
        ArrayNode calls = mapper.createArrayNode();
        for (JsonNode block : body.path("content")) {
            String blockType = block.path("type").asText();
            if ("text".equals(blockType) && block.path("text").isTextual()) {
                text.append(block.path("text").asText());
            } else if ("tool_use".equals(blockType) && block.path("input").isObject()) {
                calls
                    .addObject()
                    .put("type", "function")
                    .put("id", block.path("id").asText())
                    .putObject("function")
                    .put("name", block.path("name").asText())
                    .put("arguments", block.path("input").toString());
            }
        }
        if (!calls.isEmpty()) {
            message.set("tool_calls", calls);
        }
        message.put("content", text.toString());
        return outcome;
    }
}
