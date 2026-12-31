package com.morningtider.spk.upstream.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.artifact.dto.PublicationTargetDto;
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
    List<UpstreamWorkflowEntryDto> entries,
    Boolean tagOnly) {
    /** 画布保存前展示每项构建的提交适配范围，不含脚本及镜像凭据。 */
    public record AdaptationScope(String stepId,
        String revision,
        String strategy,
        List<String> packages) {}

    public UpstreamWorkflowDto(boolean scheduled,
        String revision,
        List<Step> steps,
        Integer intervalMinutes,
        UpstreamWorkflowCalendarDto calendar,
        List<UpstreamWorkflowEntryDto> entries) {
        this(scheduled,
            revision,
            steps,
            intervalMinutes,
            calendar,
            entries,
            null);
    }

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
        RESOURCE,
        ENVIRONMENT,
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
        DEVICE_ACCEPTANCE,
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
                this == ENVIRONMENT ||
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
            return this == IF || this == GATE || this == APPROVAL;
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
        WAITING_APPROVAL,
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
        UpstreamWorkflowActionDto action,
        Routing routing,
        Settings settings) {
        public Step {
            conditions = conditions == null ? Map.of() : conditions;
        }

        public Step(Kind kind,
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
            this(kind,
                value,
                versionFromTag,
                id,
                name,
                after,
                input,
                targetArchitecture,
                script,
                position,
                conditions,
                files,
                values,
                decision,
                call,
                action,
                null,
                null);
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
                action,
                routing == null ||
                    (routing.predicates().isEmpty() && routing.join() == null)
                    ? null
                    : new Routing(routing.predicates(), routing.join(), null),
                settings);
        }

        public boolean projectResource() {
            return (kind == Kind.RESOURCE &&
                ("GIT".equals(value) || "PROJECT_RELEASE".equals(value)));
        }

        public boolean detectsSource() {
            return (kind == Kind.DETECT ||
                (kind == Kind.RESOURCE && "GIT".equals(value)));
        }

        public boolean inlineBodySupported() {
            return ((!kind.invokesWorkflow() && kind.generic()) ||
                List.of(Kind.BUILD_APPLICATION,
                    Kind.PACKAGE_SPK,
                    Kind.VERIFY_SPK).contains(kind));
        }

        /**
         * 仅显式指定的多架构制品集共用首次发布约束。
         *
         * @return 本次循环是否采用多架构发布规则
         */
        public boolean spkMatrix() {
            return kind == Kind.FOR_EACH && "SPK_MATRIX".equals(value);
        }

        public Step loopVerification() {
            if (kind != Kind.FOR_EACH ||
                call == null ||
                call.projectId() != null ||
                call.steps() == null) return null;
            return call
                .steps()
                .stream()
                .filter(child ->
                        child.kind() == Kind.VERIFY_SPK &&
                        call
                            .steps()
                            .stream()
                            .noneMatch(next ->
                                next.after().contains(child.id())))
                .findFirst()
                .orElse(null);
        }

        public boolean workflowApproval() {
            return (kind == Kind.GATE ||
                (kind == Kind.APPROVAL && "WORKFLOW".equals(value)));
        }

        public boolean resourceProvidesDraft() {
            return (kind == Kind.RESOURCE &&
                !List.of("GIT",
                    "ARCHIVE",
                    "BINARY",
                    "SOURCE_ARCHIVE",
                    "LOCAL_APPLICATION",
                    "STORED_ARCHIVE").contains(value));
        }

        /** 将资源修订的有效值写入节点定义，随运行快照一起保存。 */
        public Step withResource(ResourcePin pin, ScriptValues pinnedInputs) {
            return new Step(kind,
                value,
                versionFromTag,
                id,
                name,
                after,
                input,
                targetArchitecture,
                script,
                position,
                conditions,
                files,
                pinnedInputs,
                decision,
                call,
                action,
                routing,
                new Settings(settings.dependencies(),
                    settings.confirmed(),
                    settings.approval(),
                    settings.checks(),
                    settings.notifications(),
                    settings.variants(),
                    settings.useCatalogDownloadToken(),
                    pin,
                    settings.incrementRevision(),
                    settings.fallbackRevision(),
                    settings.changelogMode()));
        }
    }

    /** 流水线保存时选择的资源修订及其历史展示数据。 */
    public record ResourcePin(String id,
        String revisionId,
        Integer revision,
        String name,
        String sha256,
        @JsonInclude(JsonInclude.Include.NON_NULL) Boolean followLatest) {
        public ResourcePin(String id,
            String revisionId,
            Integer revision,
            String name,
            String sha256) {
            this(id, revisionId, revision, name, sha256, null);
        }
    }

    /** 生成 SPK 时使用的更新日志来源。未设置的节点按本次上游版本生成，不调用 AI。 */
    public enum ChangelogMode {
        MANUAL,
        UPSTREAM,
        COMMIT,
        AI,
        AI_CUSTOM,
    }

    /** 节点表单所声明的附加配置。 */
    public record Settings(List<Dependency> dependencies,
        Boolean confirmed,
        Approval approval,
        Checks checks,
        List<Notification> notifications,
        List<Variant> variants,
        Boolean useCatalogDownloadToken,
        ResourcePin resource,
        @JsonInclude(JsonInclude.Include.NON_NULL) Boolean incrementRevision,
        @JsonInclude(JsonInclude.Include.NON_NULL) String fallbackRevision,
        @JsonInclude(JsonInclude.Include.NON_NULL) ChangelogMode changelogMode) {
        public Settings(List<Dependency> dependencies,
            Boolean confirmed,
            Approval approval,
            Checks checks,
            List<Notification> notifications,
            List<Variant> variants,
            Boolean useCatalogDownloadToken,
            ResourcePin resource,
            Boolean incrementRevision,
            String fallbackRevision) {
            this(dependencies,
                confirmed,
                approval,
                checks,
                notifications,
                variants,
                useCatalogDownloadToken,
                resource,
                incrementRevision,
                fallbackRevision,
                null);
        }

        /** 新建的组包节点默认使用公开发行说明或公开提交标题。 */
        public static Settings packageDefaults() {
            return new Settings(null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                ChangelogMode.UPSTREAM);
        }

        public Settings(List<Dependency> dependencies,
            Boolean confirmed,
            Approval approval,
            Checks checks,
            List<Notification> notifications,
            List<Variant> variants,
            Boolean useCatalogDownloadToken,
            ResourcePin resource,
            Boolean incrementRevision) {
            this(dependencies,
                confirmed,
                approval,
                checks,
                notifications,
                variants,
                useCatalogDownloadToken,
                resource,
                incrementRevision,
                null);
        }

        public Settings {
            dependencies =
                dependencies == null ? List.of() : List.copyOf(dependencies);
            notifications =
                notifications == null ? List.of() : List.copyOf(notifications);
            variants = variants == null ? List.of() : List.copyOf(variants);
        }

        public Settings(List<Dependency> dependencies,
            Boolean confirmed,
            Approval approval,
            Checks checks,
            List<Notification> notifications,
            List<Variant> variants,
            Boolean useCatalogDownloadToken) {
            this(dependencies,
                confirmed,
                approval,
                checks,
                notifications,
                variants,
                useCatalogDownloadToken,
                null,
                null);
        }
    }

    /** 循环架构与构建或打包修订的绑定。 */
    public record Variant(String architecture, String revision) {}

    /** 审批方式及执行时核对的规则。 */
    public record Approval(Mode mode,
        String packageId,
        String firmware,
        String provider,
        String model,
        String instructions,
        String approver,
        Notification notification,
        Boolean rejectMissingEvidence,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        PublicationTargetDto publishTarget) {
        /** 原有固件规则仅匹配未绑定设备的人工记录。 */
        public Approval(Mode mode,
            String packageId,
            String firmware,
            String provider,
            String model,
            String instructions,
            String approver,
            Notification notification,
            Boolean rejectMissingEvidence) {
            this(mode,
                packageId,
                firmware,
                provider,
                model,
                instructions,
                approver,
                notification,
                rejectMissingEvidence,
                null);
        }

        public enum Mode {
            MANUAL,
            AUTO,
            AI,
        }
    }

    /** 通知节点的一项投递连接及消息模板。 */
    public record Notification(String target, String recipient, String text) {}

    /** 安装包校验节点的可选内容约束。 */
    public record Checks(String packageId, String sha256, String targetModel) {}

    /** 一个具名环境依赖，输入字段由类型固定。 */
    public record Dependency(String name, DependencyKind kind) {}

    public enum DependencyKind {
        NPM,
        PYTHON,
        RELEASE,
        ARCHIVE,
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

    /**
     * 入线上的输出判断，以及多条入线共享的汇合策略。
     */
    public record Routing(Map<String, Decision> predicates,
        Join join,
        Map<String, Position> waypoints) {
        public Routing {
            predicates = predicates == null ? Map.of() : Map.copyOf(predicates);
            waypoints = waypoints == null ? Map.of() : Map.copyOf(waypoints);
        }
    }

    /** 入线何时允许目标节点运行。 */
    public enum Join {
        ALL,
        ANY,
    }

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
            if (projectId == null) return this;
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

    /** 来源节点预览中已经解析的固定版本和文件证据。 */
    public record ResourcePreview(String version,
        String commit,
        String file,
        String sha256,
        String address) {}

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
        String parentRunId,
        RunTiming timing,
        RunOutcome outcome) {}

    /** 业务结论与独立的通知错误。 */
    public record RunOutcome(String label,
        String node,
        int attempts,
        String reason,
        String notificationError) {}

    /** 执行记录列表摘要，不携带节点日志或流程快照。 */
    public record RunSummary(String id,
        String revision,
        String ref,
        String state,
        String artifactId,
        String buildId,
        String message,
        long createdAt,
        Long completedAt,
        String entryName,
        String trigger,
        String triggerReason,
        String commitSha,
        String previousCommitSha,
        String spkVersion,
        RunTiming timing,
        RunOutcome outcome) {}

    /** 可展示的运行起止、排队与审批等待数据，历史记录可能缺少起点。 */
    public record RunTiming(Long startedAt,
        Long completedAt,
        Long queueMs,
        Long executionMs,
        Long approvalMs) {}

    /** 一次调度触发检查和可选的后续运行。 */
    public record ScheduleCheck(String id,
        String entryName,
        Long scheduledAt,
        long checkedAt,
        String outcome,
        String detail,
        String ref,
        String runId,
        String runState,
        boolean retryable,
        Long retryAt,
        Integer retryAttempt,
        String projectId,
        String projectName,
        String retryOutcome) {}

    /** 运行列表和同一筛选范围内的统计。 */
    public record MonitorPage(List<MonitoredRun> items,
        long total,
        int page,
        int pageSize,
        List<MonitorGroup> metrics,
        CacheSummary cache) {}

    /** 按北京时间入队日期、结果和失败线索分组，耗时仅累计有时间记录的终态运行。 */
    public record MonitorGroup(String day,
        String result,
        String reason,
        long amount,
        long timed,
        long executionMs) {}

    /** 只统计直接关联且有 BuildKit 步骤样本的构建任务。 */
    public record CacheSummary(long hits, long total, long builds) {}

    /** 管理台跨项目监控行。 */
    public record MonitoredRun(String projectId,
        String projectName,
        RunSummary run,
        List<PendingApproval> approvals) {}

    /** 运行中的审批节点摘要，供本人待办及管理员监控使用。 */
    public record PendingApproval(String projectId,
        String projectName,
        String runId,
        String nodeId,
        String nodeName,
        String ref,
        String approver,
        Long waitingSince) {}

    /** 向指定账号展示与当前审批相关的最小必要信息。 */
    public record ApprovalTask(String project,
        String node,
        String ref,
        String artifactId,
        String instructions,
        String status,
        String reviewer,
        Long reviewedAt,
        String note,
        List<ApprovalArtifact> artifacts) {}

    /** 审批所涉及的产物信息及与该产物对应的验证结果。 */
    public record ApprovalArtifact(String id,
        String packageId,
        String displayName,
        String version,
        String architecture,
        String minimumDsm,
        String maximumDsm,
        String sha256,
        boolean available,
        List<ApprovalStaticCheck> staticChecks,
        List<ApprovalRuntimeCheck> runtimeChecks,
        List<ApprovalDeviceCheck> deviceChecks) {}

    /** 本次运行中与指定制品关联的自动化验收摘要。 */
    public record ApprovalDeviceCheck(String nodeId,
        String node,
        String state,
        Long checkedAt,
        String message) {}

    /** 本次流程中的目标兼容性检查。 */
    public record ApprovalStaticCheck(String node,
        String targetDsm,
        String state,
        Long checkedAt) {}

    /** 与审批包摘要匹配的实机验证记录。 */
    public record ApprovalRuntimeCheck(String firmware,
        String result,
        String checkedAt,
        String model,
        String architecture) {}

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
        Map<String, JsonNode> outputs,
        List<String> incoming,
        String approver) {}
}
