package com.morningtider.spk.mcp.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.artifact.entity.SpkArtifactDo;
import com.morningtider.spk.artifact.service.SpkArtifactDoService;
import com.morningtider.spk.common.util.SensitiveText;
import com.morningtider.spk.mcp.dto.McpAccessTokenDto;
import com.morningtider.spk.mcp.service.McpToolService;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Run;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowEntryDto;
import com.morningtider.spk.upstream.entity.UpstreamProjectDo;
import com.morningtider.spk.upstream.mapper.UpstreamProjectMapper;
import com.morningtider.spk.upstream.mapper.WorkflowLogSearchMapper.LogFilter;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import com.morningtider.spk.upstream.service.WorkflowLogSearchService;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.stereotype.Service;

/** 复用工作台的流程和产物服务，对外仅返回指定字段。 */
@Service
public class McpToolServiceImpl implements McpToolService {

    private static final String START = "start_workflow";

    @Resource
    private ObjectMapper mapper;

    @Resource
    private UpstreamProjectMapper projects;

    @Resource
    private UpstreamWorkflowService workflows;

    @Resource
    private WorkflowLogSearchService logs;

    @Resource
    private SpkArtifactDoService artifacts;

    @Override
    public ArrayNode list(McpAccessTokenDto token) {
        ArrayNode tools = mapper.createArrayNode();
        tool(tools, "get_project", "查看当前授权的项目和手动入口", true);
        ObjectNode runPage = tool(tools,
            "list_runs",
            "分页查看项目运行记录",
            true);
        textField(runPage,
            "state",
            "运行状态，例如 SUCCEEDED、FAILED、RUNNING",
            32);
        pageFields(runPage);
        textField(tool(tools, "get_run", "查看指定运行和节点状态", true, "runId"),
            "runId",
            "运行 ID",
            64);
        ObjectNode logPage = tool(tools,
            "search_logs",
            "搜索授权项目的流程和构建日志，省略含凭证的日志行",
            true,
            "keyword");
        textField(logPage, "keyword", "日志关键词", 240);
        pageFields(logPage);
        textField(tool(tools,
                "get_artifact",
                "查看运行关联的 SPK 产物版本、摘要和发布状态",
                true,
                "runId"),
            "runId",
            "产生 SPK 的运行 ID",
            64);
        if (token.triggerAllowed()) {
            ObjectNode input = tool(tools,
                START,
                "触发已保存的流水线。若已有自动发布节点，跑通后会按配置发布",
                false,
                "requestId");
            textField(input,
                "requestId",
                "调用方生成的唯一去重标识，重复提交请使用同一标识",
                128);
            textField(input,
                "entryId",
                "选填。已启用的手动入口 ID，省略时运行默认入口",
                64);
        }
        return tools;
    }

    @Override
    public JsonNode call(McpAccessTokenDto token,
        String name,
        JsonNode arguments) {
        String projectId = token.projectId();
        JsonNode args = arguments.isMissingNode()
            ? mapper.createObjectNode()
            : arguments;
        if (!args.isObject()) {
            throw new IllegalArgumentException("工具参数必须为对象");
        }
        JsonNode result = switch (name) {
            case "get_project" -> project(projectId, token.triggerAllowed());
            case "list_runs" -> mapper.valueToTree(workflows.history(projectId,
                    null,
                    field(args, "state", 32, false),
                    null,
                    null,
                    integer(args, "page", 1, 1000000),
                    integer(args, "pageSize", 20, 50)));
            case "get_run" -> runInfo(workflows.readRun(projectId, field(args, "runId", 64, true)),
                true);
            case "search_logs" -> mapper.valueToTree(logs.search(new LogFilter(field(args, "keyword", 240, true),
                        projectId,
                        null,
                        null,
                        null,
                        true),
                    integer(args, "page", 1, 1000000),
                    integer(args, "pageSize", 20, 50)));
            case "get_artifact" -> artifact(projectId,
                field(args, "runId", 64, true));
            case START -> start(token, args);
            default -> throw new IllegalArgumentException("未知工具");
        };
        return suppressCredentials(result);
    }

    // 运行摘要和其他自由文本可能重复旧日志中的凭证。两种 MCP 响应使用同一份结果。
    private JsonNode suppressCredentials(JsonNode value) {
        if (value instanceof ObjectNode object) {
            object
                .properties()
                .forEach(entry ->
                    entry.setValue(suppressCredentials(entry.getValue())));
        } else if (value instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) array.set(i,
                suppressCredentials(array.get(i)));
        } else if (value.isTextual() &&
            SensitiveText.containsCredentials(value.textValue())) {
            return mapper.getNodeFactory().textNode("[已隐藏敏感内容]");
        }
        return value;
    }

    private ObjectNode project(String projectId, boolean triggerAllowed) {
        UpstreamProjectDo project = projects.selectById(projectId);
        UpstreamWorkflowDto flow = workflows.configuration(projectId);
        ObjectNode output = mapper
            .createObjectNode()
            .put("projectId", projectId)
            .put("name", project.getName())
            .put("source", project.getSource())
            .put("workflowConfigured", flow.revision() != null)
            .put("localArchiveRequired", requiresArchive(flow))
            .put("triggerAllowed", triggerAllowed);
        ArrayNode entries = output.putArray("manualEntries");
        if (flow.entries() != null) {
            for (UpstreamWorkflowEntryDto entry : flow.entries()) {
                if (manual(entry)) {
                    entries
                        .addObject()
                        .put("id", entry.id())
                        .put("name", entry.name());
                }
            }
        }
        return output;
    }

    private boolean manual(UpstreamWorkflowEntryDto entry) {
        return (entry.enabled() &&
            entry.mode() == UpstreamWorkflowEntryDto.Mode.MANUAL);
    }

    private boolean requiresArchive(UpstreamWorkflowDto flow) {
        return flow
            .steps()
            .stream()
            .anyMatch(step ->
                    step.kind() == Kind.RESOURCE &&
                    "LOCAL_APPLICATION".equals(step.value()));
    }

    private ObjectNode start(McpAccessTokenDto token, JsonNode args) {
        if (!token.triggerAllowed()) {
            throw new IllegalArgumentException("此令牌只有读取权限");
        }
        String requestId = field(args, "requestId", 128, true);
        if (!requestId.matches("[A-Za-z0-9._:-]{8,128}")) {
            throw new IllegalArgumentException("requestId 须为 8 至 128 位字母、数字或 . _ : -");
        }
        String entryId = field(args, "entryId", 64, false);
        UpstreamWorkflowDto flow = workflows.configuration(token.projectId());
        if (flow.revision() == null) {
            throw new IllegalArgumentException("项目还没有已保存的流水线");
        }
        if (requiresArchive(flow)) {
            throw new IllegalArgumentException("此流水线需要本地应用归档，请用平台归档上传入口发起运行");
        }
        List<UpstreamWorkflowEntryDto> entries =
            flow.entries() == null ? List.of() : flow.entries();
        if (entryId != null &&
            entries
                .stream()
                .noneMatch(entry -> entry.id().equals(entryId) && manual(entry))) {
            throw new IllegalArgumentException("请选择当前项目已启用的手动入口");
        }
        String event = "mcp:" + token.id() + ":" + requestId;
        Run run =
            entryId == null
                ? workflows.startIntegration(token.projectId(), event)
                : workflows.startEntry(token.projectId(),
                      entryId,
                      event,
                      false);
        return runInfo(run, false);
    }

    private ObjectNode runInfo(Run run, boolean nodes) {
        ObjectNode output = mapper
            .createObjectNode()
            .put("runId", run.id())
            .put("state", run.state())
            .put("version", run.ref())
            .put("artifactId", run.artifactId())
            .put("createdAt", run.createdAt())
            .put("entryName", run.entryName());
        output.set("timing", mapper.valueToTree(run.timing()));
        if (nodes) {
            ArrayNode list = output.putArray("nodes");
            for (UpstreamWorkflowDto.NodeRun node : run.nodes()) {
                list.addObject()
                    .put("id", node.id())
                    .put("state", node.state())
                    .put("attempts", node.attempts())
                    .put("completedAt", node.completedAt());
            }
        }
        return output;
    }

    private ObjectNode artifact(String projectId, String runId) {
        Run run = workflows.readRun(projectId, runId);
        SpkArtifactDo item =
            run.artifactId() == null
                ? null
                : artifacts.getById(run.artifactId());
        if (item == null) {
            throw new IllegalArgumentException("此运行没有可用的 SPK 产物");
        }
        return mapper
            .createObjectNode()
            .put("id", item.getId())
            .put("packageId", item.getPackageId())
            .put("name", item.getDisplayName())
            .put("version", item.getVersion())
            .put("architecture", item.getArch())
            .put("state", item.getState())
            .put("sha256", item.getSha256())
            .put("sizeBytes", item.getSizeBytes());
    }

    private ObjectNode tool(ArrayNode tools,
        String name,
        String description,
        boolean readOnly,
        String... required) {
        ObjectNode tool = tools
            .addObject()
            .put("name", name)
            .put("description", description);
        tool.putObject("annotations")
            .put("readOnlyHint", readOnly)
            .put("destructiveHint", !readOnly)
            .put("idempotentHint", true);
        ObjectNode schema = tool
            .putObject("inputSchema")
            .put("type", "object")
            .put("additionalProperties", false);
        ArrayNode mandatory = schema.putArray("required");
        for (String key : required) {
            mandatory.add(key);
        }
        return schema.putObject("properties");
    }

    private void pageFields(ObjectNode schema) {
        schema
            .putObject("page")
            .put("type", "integer")
            .put("minimum", 1)
            .put("maximum", 1000000);
        schema
            .putObject("pageSize")
            .put("type", "integer")
            .put("minimum", 1)
            .put("maximum", 50);
    }

    private void textField(ObjectNode schema,
        String name,
        String description,
        int max) {
        schema
            .putObject(name)
            .put("type", "string")
            .put("description", description)
            .put("minLength", 1)
            .put("maxLength", max);
    }

    private String field(JsonNode args,
        String name,
        int max,
        boolean required) {
        JsonNode value = args.get(name);
        if (value == null && !required) {
            return null;
        }
        if (value == null ||
            !value.isTextual() ||
            value.textValue().isBlank() ||
            value.textValue().length() > max) {
            throw new IllegalArgumentException("参数 " + name + " 无效");
        }
        return value.textValue().strip();
    }

    private int integer(JsonNode args, String name, int defaultValue, int max) {
        JsonNode value = args.get(name);
        if (value == null) {
            return defaultValue;
        }
        if (!value.isIntegralNumber() ||
            !value.canConvertToInt() ||
            value.intValue() < 1 ||
            value.intValue() > max) {
            throw new IllegalArgumentException("参数 " + name + " 超出范围");
        }
        return value.intValue();
    }
}
