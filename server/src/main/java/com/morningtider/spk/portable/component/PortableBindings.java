package com.morningtider.spk.portable.component;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.portable.component.PortableCodec.Declaration;
import com.morningtider.spk.portable.dto.TransferDto.Slot;
import com.morningtider.spk.portable.exception.PortableErrorCode;
import com.morningtider.spk.portable.exception.PortableException;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.entity.UpstreamResourceDo;
import com.morningtider.spk.upstream.mapper.UpstreamResourceMapper;
import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 仅从允许的工作流结构生成引用，拒绝由文件指定任意写入路径。
 * 每次导入重新确定目标项目的资源、镜像、设备与人工审批要求。
 */
@Component
public class PortableBindings {

    private static final String MARKER = "$bind";
    private static final Pattern SECRET = Pattern.compile("(?i)(?:-----BEGIN [^\\n]*PRIVATE KEY|github_pat_|\\bgh[pousr]_[a-z0-9]{8,}|\\bbearer\\s+\\S+|(?:pass(?:word|wd)?|secret|token|api[_-]?key|authorization)[\"']?\\s*[:=]\\s*[^\\s]+|://[^/\\s]+@)");
    private static final Set<String> CONFIRMATION_REQUIRED = Set.of("RELEASE",
        "WEBSITE",
        "WEBSITE_RELEASE",
        "DIRECT",
        "CATALOG");
    private static final Set<String> RESOURCE_KINDS = Set.of("GIT",
        "PROJECT_RELEASE",
        "LOCAL_APPLICATION",
        "UPLOAD",
        "ARCHIVE",
        "BINARY",
        "SOURCE_ARCHIVE",
        "STORED_ARCHIVE",
        "RELEASE",
        "WEBSITE",
        "WEBSITE_RELEASE",
        "DIRECT",
        "CATALOG");

    @Resource
    private PortableCodec codec;

    @Resource
    private UpstreamResourceMapper resources;

    /**
     * 已移除部署状态的结构与服务端生成的绑定位置。
     */
    public record Plan(ObjectNode tree, List<Slot> slots) {}

    /**
     * 已保存的工作流中只提取可移植的声明部分。
     *
     * @param project 上游项目
     * @param workflow 待处理的工作流
     * @return 保留可移植字段的声明
     */
    public Plan extract(UpstreamProjectDto project,
        UpstreamWorkflowDto workflow) {
        return prepare(new Declaration(PortableCodec.SCHEMA,
                project.source(),
                present(project.credentialId()) ? MARKER : null,
                present(project.githubCredentialId()) ? MARKER : null,
                workflow.steps()),
            false);
    }

    /**
     * 拒绝包含真实环境值、审批配置或无法识别的额外字段的文件。
     *
     * @param content 声明文件正文
     * @param format 文件格式 JSON 或 YAML
     * @return 规范化的声明及必填引用
     */
    public Plan inspect(String content, String format) {
        return prepare(codec.read(content, format), true);
    }

    /**
     * 拦截明显的凭据文本，阻止它们进入模板描述和声明。
     *
     * @param text 待检查的文字
     * @return 是否含疑似凭据
     */
    public boolean sensitive(String text) {
        return text != null && SECRET.matcher(text).find();
    }

    private boolean present(String value) {
        return value != null && !value.isBlank();
    }

    private Plan prepare(Declaration declaration, boolean importing) {
        ObjectNode tree = codec.tree(declaration);
        List<Slot> slots = new ArrayList<>();
        slot(tree,
            "gitCredential",
            "",
            "项目",
            "GIT_CREDENTIAL",
            "目标项目的 Git 凭据",
            slots);
        slot(tree,
            "githubCredential",
            "",
            "项目",
            "GITHUB_CREDENTIAL",
            "目标项目的 GitHub API 凭据",
            slots);
        clean((ArrayNode) tree.get("steps"), "/steps", slots);
        if (importing && !codec.tree(declaration).equals(tree)) throw PortableCodec.malformed();
        validateText(tree);
        return new Plan(tree, List.copyOf(slots));
    }

    private void validateText(JsonNode node) {
        if (node.isTextual()) {
            String text = node.textValue();
            if (text.length() > 512 ||
                text.indexOf(0) >= 0 ||
                sensitive(text) ||
                text.contains("://")) throw PortableCodec.malformed();
        } else if (node.isObject()) {
            node.fields().forEachRemaining(entry -> {
                if (entry.getKey().length() > 100 || sensitive(entry.getKey())) throw PortableCodec.malformed();
                validateText(entry.getValue());
            });
        } else if (node.isArray()) {
            node.forEach(this::validateText);
        }
    }

    private void clean(ArrayNode steps, String prefix, List<Slot> slots) {
        if (steps == null || steps.isEmpty() || steps.size() > 24) throw PortableCodec.malformed();
        Set<String> ids = new HashSet<>();
        for (int index = 0; index < steps.size(); index++) {
            if (!(steps.get(index) instanceof ObjectNode step)) throw PortableCodec.malformed();
            String id = step.path("id").asText();
            if (!id.matches("[a-zA-Z0-9_-]{1,64}") ||
                !ids.add(id) ||
                !step.hasNonNull("kind") ||
                !step.path("after").isArray()) throw PortableCodec.malformed();
            String node = step.path("name").asText("").isBlank()
                ? id
                : step.path("name").asText();
            String path = prefix + "/" + index;
            switch (step.path("kind").asText()) {
                case "BUILD_APPLICATION", "BUILD_SPK", "PACKAGE_SPK" -> {
                    if (!step.path("settings").path("variants").isEmpty()) step.put("value", "");
                    else required(step,
                        "value",
                        path,
                        node,
                        "RECIPE",
                        "构建或组包修订",
                        slots);
                }
                case "USE_SPK" -> required(step,
                    "value",
                    path,
                    node,
                    "ARTIFACT",
                    "本地制品",
                    slots);
                case "DEVICE_ACCEPTANCE" -> required(step,
                    "value",
                    path,
                    node,
                    "DEVICE_POLICY",
                    "目标测试设备和验收策略",
                    slots);
                case "FETCH_SPK", "CATALOG_SPK" -> required(step,
                    "value",
                    path,
                    node,
                    "CONFIRM",
                    "确认使用外部下载来源",
                    slots);
                case "RESOURCE" -> {
                    if (!RESOURCE_KINDS.contains(step.path("value").asText())) throw PortableCodec.malformed();
                }
                case "GATE" -> {
                    if (!step.path("value").asText("").isBlank()) slot(step,
                        "value",
                        path,
                        node,
                        "STRING",
                        "确认提示",
                        slots);
                }
                case
                    "VERIFY_SPK",
                    "DOWNLOAD_SPK",
                    "CHECK_PACKAGE",
                    "MERGE",
                    "APPROVAL",
                    "FOR_EACH" -> {
                    if (!step
                            .path("value")
                            .asText("")
                            .matches("[A-Za-z0-9._+\\-]{0,180}")) throw PortableCodec.malformed();
                }
                default -> {
                    if (!step.path("value").asText("").isEmpty()) throw PortableCodec.malformed();
                }
            }
            if (step.get("script") instanceof ObjectNode script) {
                required(script,
                    "image",
                    path + "/script",
                    node,
                    "IMAGE",
                    "构建镜像摘要",
                    slots);
                required(script,
                    "command",
                    path + "/script",
                    node,
                    "SCRIPT",
                    "脚本正文",
                    slots);
            }
            if ("RESOURCE".equals(step.path("kind").asText()) &&
                CONFIRMATION_REQUIRED.contains(step.path("value").asText())) {
                if (!step.path("settings").hasNonNull("confirmed")) throw PortableCodec.malformed();
            }
            if (step.get("settings") instanceof ObjectNode settings) cleanSettings(step, settings, path, node, slots);
            cleanValues(step, path, node, slots);
            if (step.get("action") instanceof ObjectNode action) {
                slot(action,
                    "target",
                    path + "/action",
                    node,
                    "HTTP_TARGET",
                    "HTTP 连接",
                    slots);
                slot(action,
                    "path",
                    path + "/action",
                    node,
                    "STRING",
                    "请求路径",
                    slots);
                slot(action,
                    "body",
                    path + "/action",
                    node,
                    "JSON",
                    "请求体",
                    slots);
            }
            if (step.get("call") instanceof ObjectNode call) {
                call.remove("revision");
                if (call.hasNonNull("projectId")) {
                    call.remove("steps");
                    slot(call,
                        "projectId",
                        path + "/call",
                        node,
                        "PROJECT",
                        "子流程项目",
                        slots);
                } else {
                    clean((ArrayNode) call.get("steps"),
                        path + "/call/steps",
                        slots);
                }
                slot(call,
                    "argument",
                    path + "/call",
                    node,
                    "JSON",
                    "调用参数",
                    slots);
            }
        }
        checkEdges(steps, ids);
    }

    private void checkEdges(ArrayNode steps, Set<String> ids) {
        Set<String> available = new HashSet<>();
        for (JsonNode step : steps) {
            Set<String> parents = new HashSet<>();
            for (JsonNode predecessor : step.path("after")) {
                if (!ids.contains(predecessor.asText()) ||
                    !parents.add(predecessor.asText())) throw PortableCodec.malformed();
            }
            if (step.hasNonNull("input") &&
                !ids.contains(step.path("input").asText())) throw PortableCodec.malformed();
        }
        for (int previous = -1; available.size() > previous; ) {
            previous = available.size();
            for (JsonNode step : steps) {
                boolean ready = true;
                for (JsonNode id : step.path("after"))
                    ready &= available.contains(id.asText());
                if (ready) available.add(step.path("id").asText());
            }
        }
        if (!available.equals(ids)) throw PortableCodec.malformed();
    }

    private void cleanSettings(ObjectNode step,
        ObjectNode settings,
        String prefix,
        String node,
        List<Slot> slots) {
        String path = prefix + "/settings";
        settings.remove("approval");
        if (settings.get("resource") instanceof ObjectNode pin) {
            pin.removeAll();
            pin.put("revisionId", MARKER);
            step.remove("values");
            slot(pin,
                "revisionId",
                path + "/resource",
                node,
                "RESOURCE",
                "上游资源修订",
                slots);
        }
        if ("RESOURCE".equals(step.path("kind").asText()) &&
            CONFIRMATION_REQUIRED.contains(step.path("value").asText())) {
            slot(settings,
                "confirmed",
                path,
                node,
                "CONFIRM",
                "确认外部来源",
                slots);
            settings.put("confirmed", false);
        } else {
            settings.remove("confirmed");
        }
        if (settings.path("useCatalogDownloadToken").asBoolean()) {
            slot(settings,
                "useCatalogDownloadToken",
                path,
                node,
                "CATALOG_CREDENTIAL",
                "目标平台的下载令牌",
                slots);
            settings.put("useCatalogDownloadToken", true);
        }
        slot(settings,
            "fallbackRevision",
            path,
            node,
            "RECIPE",
            "备用构建修订",
            slots);
        int index = 0;
        for (JsonNode variant : settings.path("variants")) {
            if (!(variant instanceof ObjectNode item)) throw PortableCodec.malformed();
            required(item,
                "revision",
                path + "/variants/" + index++,
                node,
                "RECIPE",
                "架构修订 " + item.path("architecture").asText(),
                slots);
        }
        index = 0;
        for (JsonNode notification : settings.path("notifications")) {
            if (!(notification instanceof ObjectNode item)) throw PortableCodec.malformed();
            String at = path + "/notifications/" + index++;
            slot(item, "target", at, node, "HTTP_TARGET", "通知连接", slots);
            slot(item, "recipient", at, node, "STRING", "通知接收人", slots);
            slot(item, "text", at, node, "STRING", "通知内容", slots);
        }
    }

    private void cleanValues(ObjectNode step,
        String path,
        String node,
        List<Slot> slots) {
        int index = 0;
        for (JsonNode value : step.path("values").path("inputs")) {
            if (!(value instanceof ObjectNode item)) throw PortableCodec.malformed();
            String name = item.path("name").asText();
            String kind = switch (item.path("type").asText()) {
                case "NUMBER" -> "NUMBER";
                case "BOOLEAN" -> "BOOLEAN";
                case "STRING" -> "artifactId".equals(name)
                    ? "ARTIFACT"
                    : "STRING";
                default -> "JSON";
            };
            slot(item,
                "literal",
                path + "/values/inputs/" + index++,
                node,
                kind,
                "输入参数 " + name,
                slots);
        }
        if (step.get("decision") instanceof ObjectNode decision) slot(decision,
            "expected",
            path + "/decision",
            node,
            "JSON",
            "条件比较值",
            slots);
        step.path("routing")
            .path("predicates")
            .fields()
            .forEachRemaining(pair -> {
                if (!pair.getKey().matches("[a-zA-Z0-9_-]{1,64}") ||
                    !(pair.getValue() instanceof ObjectNode item)) throw PortableCodec.malformed();
                slot(item,
                    "expected",
                    path + "/routing/predicates/" + pair.getKey(),
                    node,
                    "JSON",
                    "前置条件 " + pair.getKey(),
                    slots);
            });
    }

    private void required(ObjectNode object,
        String field,
        String path,
        String node,
        String kind,
        String label,
        List<Slot> slots) {
        if (!object.hasNonNull(field)) throw PortableCodec.malformed();
        slot(object, field, path, node, kind, label, slots);
    }

    private void slot(ObjectNode object,
        String field,
        String path,
        String node,
        String kind,
        String label,
        List<Slot> slots) {
        if (!object.hasNonNull(field)) return;
        object.put(field, MARKER);
        slots.add(new Slot(path + "/" + field, kind, node, label));
    }

    /**
     * 将明确提供的参数写入服务端确认的引用位置。
     *
     * @param plan 清理后的声明及其必填输入
     * @param target 目标项目
     * @param bindings 字段路径与输入值
     * @return 重新绑定目标环境的节点集合
     */
    public List<Step> bind(Plan plan,
        UpstreamProjectDto target,
        Map<String, String> bindings) {
        ObjectNode result = plan.tree().deepCopy();
        for (Slot slot : plan.slots()) {
            String value = bindings.get(slot.key());
            if (!present(value) ||
                MARKER.equals(value) ||
                value.length() > 65536 ||
                sensitive(value)) throw invalid();
            JsonPointer pointer = JsonPointer.compile(slot.key());
            ObjectNode parent = (ObjectNode) result.at(pointer.head());
            String field = pointer.last().getMatchingProperty();
            switch (slot.kind()) {
                case "NUMBER", "BOOLEAN", "JSON" -> {
                    JsonNode parsed = codec.parameter(value);
                    if (("NUMBER".equals(slot.kind()) && !parsed.isNumber()) ||
                        ("BOOLEAN".equals(slot.kind()) && !parsed.isBoolean())) throw invalid();
                    parent.set(field, parsed);
                }
                case "RESOURCE" -> {
                    UpstreamResourceDo row = resources.selectById(value);
                    if (row == null || row.isArchived()) throw new PortableException(PortableErrorCode.RESOURCE_MISSING);
                    parent.put("id", row.getResourceId());
                    parent.put(field, value);
                }
                case "CONFIRM" -> {
                    if (!"CONFIRMED".equals(value)) throw invalid();
                    if ("confirmed".equals(field)) parent.put(field, true);
                    else parent.put(field, value);
                }
                case "GIT_CREDENTIAL", "GITHUB_CREDENTIAL" -> {
                    if (!"TARGET".equals(value) ||
                        !present("GIT_CREDENTIAL".equals(slot.kind())
                                ? target.credentialId()
                                : target.githubCredentialId())) throw new PortableException(PortableErrorCode.CREDENTIAL_MISSING);
                }
                case "CATALOG_CREDENTIAL" -> {
                    if (!"TARGET".equals(value)) throw invalid();
                    parent.put(field, true);
                }
                default -> parent.put(field, value);
            }
        }
        return codec.steps(result);
    }

    private PortableException invalid() {
        return new PortableException(PortableErrorCode.INVALID_BINDINGS);
    }
}
