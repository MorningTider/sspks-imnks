package com.morningtider.spk.verification.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.ai.dto.AiProviderDto;
import com.morningtider.spk.ai.dto.AiRecipePolicyDto;
import com.morningtider.spk.ai.service.AiProviderService;
import com.morningtider.spk.verification.dto.VerificationDto.Evidence;
import com.morningtider.spk.verification.dto.VerificationDto.Findings;
import com.morningtider.spk.verification.entity.VerificationReportDo;
import com.morningtider.spk.verification.exception.VerificationErrorCode;
import com.morningtider.spk.verification.exception.VerificationException;
import com.morningtider.spk.verification.mapper.VerificationMapper;
import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 只向所选模型提供接口编号、类型和状态码。模型只能在已发现的操作内追加声明式检查。
 */
@Component
class VerificationPlanner {

    private static final String INSTRUCTIONS = """
    根据操作清单设计隔离升级测试，只返回 JSON 对象 {"checks": [...]}。
    至多 8 项。每项包含 operation（输入中给出的编号）和 phase，可选 body、expect、headers、capture。
    不要提供 URL、命令或真实身份信息。样本名用 {{sample}}，密码仅用 {{password}}。
    phase 为 SEED（旧版写入）、VERIFY（新版读取）、AFTER（新版写入）、RESTART（重启后读取）或 RESTORE（恢复后读取）。
    expect 为响应字段路径到期望值的映射，capture 为变量名到响应字段路径的映射。
    优先在 SEED 写入，VERIFY、RESTART 和 RESTORE 校验。不要重复注册或重复创建。
    接口用途或字段不确定时优先使用 GET 读取。无可用操作时返回空检查列表。
    """;
    private static final Pattern OPERATION = Pattern.compile("(GET|POST|PUT|PATCH|DELETE) (/[A-Za-z0-9_./-]{0,240})");
    private static final Set<String> GENERATED_KEYS = Set.of("operation",
        "phase",
        "body",
        "expect",
        "headers",
        "capture");
    private static final Set<String> CAPABILITIES = Set.of("process",
        "http",
        "tcp",
        "files",
        "sqlite",
        "api",
        "upgrade",
        "backup",
        "restart",
        "services",
        "archive",
        "redis",
        "postgres",
        "mysql",
        "rabbitmq",
        "openapi");

    @Resource
    private AiProviderService providers;

    @Resource
    private VerificationMapper records;

    @Resource
    private VerificationTool tool;

    @Resource
    private ObjectMapper mapper;

    List<String> providers(String project) {
        AiRecipePolicyDto policy = providers.recipePolicy(project);
        return providers
            .list()
            .stream()
            .filter(AiProviderDto::enabled)
            .filter(AiProviderDto::credentialConfigured)
            .map(AiProviderDto::name)
            .filter(name ->
                    policy == null ||
                    policy.providers().isEmpty() ||
                    policy.providers().contains(name))
            .toList();
    }

    ObjectNode workerPolicy(ObjectNode saved) {
        ObjectNode plan = saved.deepCopy();
        plan.remove("aiProvider");
        return plan;
    }

    ObjectNode enhance(VerificationReportDo row,
        ObjectNode base,
        String provider,
        Findings preview) {
        String project = row.getProjectId();
        row.setFingerprint(preview.fingerprint());
        if (!preview.plan().hasNonNull("port")) {
            row.setAiStatus("UNAVAILABLE");
            return base;
        }
        String cached = records.cached(project,
            row.getRevision(),
            preview.fingerprint());
        boolean reuse = cached != null;
        try {
            ArrayNode checks;
            if (reuse) {
                checks = mapper.readValue(cached, ArrayNode.class);
            } else {
                row.setAiStatus("UNAVAILABLE");
                List<Operation> operations = operations(preview);
                if (operations.isEmpty() ||
                    !providers(project).contains(provider)) return base;
                JsonNode generated = providers.chatDraft(project,
                    provider,
                    null,
                    request(preview, operations));
                row.setAiStatus("REJECTED");
                checks = convert(generated, operations);
                if (checks == null || checks.isEmpty()) return base;
            }
            ObjectNode enhanced = base.deepCopy();
            // 补充而非替换工具已发现的接口。已有用户检查在预览计划中原样保留。
            if (!base.has("checks") && preview.plan().has("checks")) {
                enhanced.set("checks", preview.plan().get("checks").deepCopy());
            }
            enhanced.withArray("checks").addAll(checks);
            tool.validate(enhanced);
            row.setGeneratedChecks(checks.toString());
            row.setAiStatus(reuse ? "REUSED" : "GENERATED");
            return enhanced;
        } catch (VerificationException error) {
            if (error
                    .getErrorCode()
                    .equals(VerificationErrorCode.TOOL.getCode())) throw error;
            row.setAiStatus("REJECTED");
        } catch (JsonProcessingException | IllegalArgumentException error) {
            row.setAiStatus("REJECTED");
        } catch (RuntimeException error) {
            // 服务或配额异常时继续执行原计划，不将调用异常和模型文本写入报告。
            row.setAiStatus("UNAVAILABLE");
        }
        return base;
    }

    private List<Operation> operations(Findings preview) {
        List<Operation> items = new ArrayList<>();
        for (Evidence evidence : preview.evidence()) {
            if (!"operation".equals(evidence.kind()) ||
                evidence.value() == null ||
                !evidence.value().matches("2[0-9]{2}")) continue;
            Matcher match = OPERATION.matcher(evidence.source());
            if (!match.matches() ||
                match.group(2).contains("..") ||
                match.group(2).contains("//")) continue;
            items.add(new Operation(match.group(1),
                    match.group(2),
                    Integer.parseInt(evidence.value())));
            if (items.size() == 48) break;
        }
        return items;
    }

    private ObjectNode request(Findings preview, List<Operation> operations) {
        ObjectNode data = mapper.createObjectNode();
        ArrayNode features = data.putArray("capabilities");
        preview
            .capabilities()
            .stream()
            .filter(CAPABILITIES::contains)
            .distinct()
            .forEach(features::add);
        ArrayNode routes = data.putArray("operations");
        for (int i = 0; i < operations.size(); i++) {
            Operation op = operations.get(i);
            routes
                .addObject()
                .put("operation", i)
                .put("method", op.method())
                .put("type", op.role())
                .put("status", op.status());
        }
        ObjectNode payload = mapper.createObjectNode().put("max_tokens", 1024);
        ArrayNode messages = payload.putArray("messages");
        messages.addObject().put("role", "system").put("content", INSTRUCTIONS);
        messages
            .addObject()
            .put("role", "user")
            .put("content", data.toString());
        return payload;
    }

    private ArrayNode convert(JsonNode choice,
        List<Operation> operations) throws JsonProcessingException {
        JsonNode message = choice.path("message");
        JsonNode content = message.path("content");
        if (!"stop".equals(choice.path("finish_reason").asText()) ||
            message.hasNonNull("refusal") ||
            !message.path("tool_calls").isEmpty() ||
            !content.isTextual() ||
            content.textValue().length() > 16384) return null;
        JsonNode result = mapper.readTree(content.textValue());
        if (result == null ||
            result.size() != 1 ||
            !result.path("checks").isArray() ||
            result.path("checks").size() > 8) return null;
        ArrayNode checks = mapper.createArrayNode();
        for (JsonNode value : result.path("checks")) {
            if (!(value instanceof ObjectNode step) ||
                !step.path("operation").isInt()) return null;
            if (step
                    .properties()
                    .stream()
                    .anyMatch(entry -> !GENERATED_KEYS.contains(entry.getKey()))) return null;
            int index = step.remove("operation").asInt();
            if (index < 0 || index >= operations.size()) return null;
            Operation op = operations.get(index);
            step.put("id", "ai_" + (checks.size() + 1))
                .put("method", op.method())
                .put("path", op.path())
                .put("status", op.status());
            checks.add(step);
        }
        return checks;
    }

    private record Operation(String method, String path, int status) {
        String role() {
            String lower = path.toLowerCase(Locale.ROOT);
            if (lower.contains("login") || lower.contains("token")) return "LOGIN";
            if (lower.contains("register") || lower.contains("signup")) return "REGISTER";
            if (lower.contains("health") || lower.contains("ready")) return "HEALTH";
            return switch (method) {
                case "GET" -> "READ";
                case "POST" -> "CREATE";
                case "PUT", "PATCH" -> "UPDATE";
                default -> "DELETE";
            };
        }
    }
}
