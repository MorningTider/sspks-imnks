package com.morningtider.spk.upstream.dto;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.build.dto.BuildScriptDto;
import com.morningtider.spk.build.dto.BuildScriptValuesDto.Port;
import com.morningtider.spk.build.dto.BuildScriptValuesDto.ValueType;
import java.util.List;
import java.util.Map;

/**
 * 更新流水线配置及运行快照。
 */
public record UpstreamWorkflowDto(boolean scheduled,
    String revision,
    List<Step> steps,
    Integer intervalMinutes,
    UpstreamWorkflowCalendarDto calendar,
    List<UpstreamWorkflowEntryDto> entries) {
    public UpstreamWorkflowDto(boolean scheduled,
        String revision,
        List<Step> steps,
        Integer intervalMinutes,
        UpstreamWorkflowCalendarDto calendar) {
        this(scheduled, revision, steps, intervalMinutes, calendar, null);
    }

    public UpstreamWorkflowDto(boolean scheduled,
        String revision,
        List<Step> steps,
        Integer intervalMinutes) {
        this(scheduled, revision, steps, intervalMinutes, null);
    }

    public UpstreamWorkflowDto(boolean scheduled,
        String revision,
        List<Step> steps) {
        this(scheduled, revision, steps, null);
    }

    public enum Kind {
        DETECT,
        DOWNLOAD_SPK,
        DISCOVER_SPK,
        USE_SPK,
        FETCH_SPK,
        CATALOG_SPK,
        RESOLVE_RELEASE,
        RELEASE_ARCHIVE,
        FETCH_ARCHIVE,
        READ_SOURCE_VALUE,
        PREPARE_NPM,
        PREPARE_UV,
        PREPARE_SOURCE,
        BUILD_SPK,
        BUILD_APPLICATION,
        PACKAGE_SPK,
        VERIFY_SPK,
        IMPORT_SPK,
        APPROVAL,
        PUBLISH,
        CHECK_PACKAGE,
        SCRIPT,
        IF,
        MERGE,
        FOR_EACH,
        REPEAT,
        CALL,
        GATE,
        HTTP,
        NOTIFY;

        /** 是否可以在没有 Git 来源的独立工作区执行。 */
        public boolean supportsWorkspace() {
            return this != DETECT && this != DOWNLOAD_SPK;
        }

        /** 是否输出已经入库的套件草稿或已有版本。 */
        public boolean providesDraft() {
            return switch (this) {
                case
                    USE_SPK,
                    FETCH_SPK,
                    CATALOG_SPK,
                    BUILD_SPK,
                    PACKAGE_SPK,
                    IMPORT_SPK -> true;
                default -> false;
            };
        }

        /** 可以在独立工作区或 Git 项目编排的通用节点。 */
        public boolean generic() {
            return (this == SCRIPT ||
                this == RESOLVE_RELEASE ||
                this == DISCOVER_SPK ||
                this == RELEASE_ARCHIVE ||
                this == FETCH_ARCHIVE ||
                this == READ_SOURCE_VALUE ||
                this == PREPARE_NPM ||
                this == PREPARE_UV ||
                this == PREPARE_SOURCE ||
                this == IF ||
                this == MERGE ||
                this == GATE ||
                callsService() ||
                invokesWorkflow());
        }

        /** 该节点通过配置的连接调用外部服务。 */
        public boolean callsService() {
            return this == HTTP || this == NOTIFY;
        }

        /** 该节点可以产生条件分支。 */
        public boolean branches() {
            return this == IF || this == GATE;
        }

        /** 该节点创建独立的子流程运行。 */
        public boolean invokesWorkflow() {
            return this == FOR_EACH || this == REPEAT || this == CALL;
        }
    }

    /** 脚本节点等待的前置执行结果。 */
    public enum Outcome {
        SUCCEEDED,
        FAILED,
        FINISHED,
        TRUE,
        FALSE,
    }

    /**
     * 节点配置。value 按类型表示附件后缀、已审批构建修订或目标 DSM。
     */
    public record Step(Kind kind,
        String value,
        Boolean versionFromTag,
        String id,
        String name,
        List<String> after,
        String input,
        String targetArchitecture,
        BuildScriptDto script,
        Position position,
        Map<String, Outcome> conditions,
        ScriptFiles files,
        ScriptValues values,
        Decision decision,
        FlowCall call,
        UpstreamWorkflowActionDto action) {
        public Step {
            conditions = conditions == null ? Map.of() : conditions;
        }

        public Step(Kind kind, String value, Boolean versionFromTag) {
            this(kind,
                value,
                versionFromTag,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                Map.of(),
                null,
                null,
                null,
                null,
                null);
        }

        public Step(Kind kind, String value) {
            this(kind, value, null);
        }

        /** 取参与构建去重的执行定义。 */
        public Step withoutPosition() {
            return new Step(kind,
                value,
                versionFromTag,
                id,
                name,
                after,
                input,
                targetArchitecture,
                script,
                null,
                conditions,
                files,
                values,
                decision,
                call,
                action);
        }
    }

    /** 脚本节点声明的输入和输出。 */
    public record ScriptFiles(boolean output, List<FileInput> inputs) {
        public ScriptFiles {
            inputs = inputs == null ? List.of() : inputs;
        }
    }

    /** 输入名绑定到生成该文件的前置节点。 */
    public record FileInput(String name, String stepId) {}

    /** 脚本节点声明的结构化输入及输出端口。 */
    public record ScriptValues(List<ValueInput> inputs, List<Port> outputs) {
        public ScriptValues {
            inputs = inputs == null ? List.of() : inputs;
            outputs = outputs == null ? List.of() : outputs;
        }
    }

    /** 一个命名输入值或对上游输出端口的绑定。 */
    public record ValueInput(String name,
        ValueType type,
        JsonNode literal,
        ValueBinding binding) {}

    /** 已连线的源节点和该节点声明的输出名。 */
    public record ValueBinding(String stepId, String output) {}

    /** 使用前置脚本输出选择流程分支。 */
    public record Decision(ValueBinding source,
        Comparison comparison,
        JsonNode expected) {}

    /** 支持的有类型比较。 */
    public enum Comparison {
        EQ,
        NE,
        GT,
        GE,
        LT,
        LE,
        CONTAINS,
    }

    /** 子流水线的调用配置。修订和步骤在保存时由服务端固定。 */
    public record FlowCall(String projectId,
        String revision,
        ValueBinding input,
        JsonNode argument,
        ValueBinding output,
        Integer concurrency,
        Integer times,
        boolean untilTrue,
        List<Step> steps) {
        /** 裁掉供运行使用的快照，工作台只编辑调用配置。 */
        public FlowCall withoutSteps() {
            return new FlowCall(projectId,
                revision,
                input,
                argument,
                output,
                concurrency,
                times,
                untilTrue,
                null);
        }
    }

    /** 工作台画布中的像素位置。 */
    public record Position(Integer x, Integer y) {}

    /**
     * 面向管理台的运行进度，包含本次运行实际使用的步骤。
     */
    public record Run(String id,
        String revision,
        List<Step> steps,
        String ref,
        String state,
        int nextStep,
        String artifactId,
        String buildId,
        String message,
        long createdAt,
        List<NodeRun> nodes,
        String entryName,
        String parentRunId) {}

    /** 由当前登录管理员提交的人工决定。 */
    public record ApprovalDecision(Boolean approved, String note) {}

    /** 子流程列表中的位置和运行状态。 */
    public record ChildRun(String id, int index, String state) {}

    /** 一个节点的独立运行状态和可供后续读取的结果。 */
    public record NodeRun(String id,
        String state,
        String artifactId,
        String buildId,
        String message,
        int attempts,
        Long completedAt,
        List<String> log,
        List<String> children,
        Map<String, JsonNode> outputs) {}
}
