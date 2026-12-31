package com.morningtider.spk.upstream.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.build.dto.BuildScriptDto;
import com.morningtider.spk.build.dto.BuildScriptValuesDto.Port;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph;
import com.morningtider.spk.upstream.component.UpstreamWorkflowPorts;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowActionDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowCalendarDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Decision;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.FlowCall;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Outcome;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Position;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Routing;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ScriptFiles;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ScriptValues;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Settings;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowEntryDto;
import com.morningtider.spk.upstream.dto.WorkflowDiscoveryDto;
import com.morningtider.spk.upstream.dto.WorkflowOnboardingDto;
import java.util.List;
import java.util.Map;

/**
 * 工作台编辑器读取和提交的流程配置。
 */
public record UpstreamWorkflowVo(boolean scheduled,
    String revision,
    List<Node> steps,
    Integer intervalMinutes,
    UpstreamWorkflowCalendarDto calendar,
    List<UpstreamWorkflowEntryDto> entries,
    Boolean tagOnly,
    Boolean monitorOnly,
    @JsonInclude(JsonInclude.Include.NON_NULL) WorkflowOnboardingDto onboarding,
    @JsonInclude(JsonInclude.Include.NON_NULL) WorkflowDiscoveryDto discovery) {
    /**
     * 表示一个可配置的流程节点。
     */
    public record Node(Kind kind,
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
        Settings settings,
        List<Port> outputPorts) {}

    /**
     * 转换已保存的流程配置。
     *
     * @param workflow 业务层配置
     * @return 管理台配置
     */
    public static UpstreamWorkflowVo from(UpstreamWorkflowDto workflow) {
        return from(workflow, null);
    }

    /**
     * 查询项目配置时附带最近的后台接入回执。
     *
     * @param workflow 当前项目流程
     * @param receipt 最近的接入结果，未启用后台接入时为空
     * @return 管理台流程配置
     */
    public static UpstreamWorkflowVo from(UpstreamWorkflowDto workflow,
        WorkflowOnboardingDto receipt) {
        return from(workflow, receipt, null);
    }

    /**
     * 附带识别任务回执，供重新打开页面时继续查看。
     *
     * @param workflow 当前工作流
     * @param receipt 申请启用的结果
     * @param discovery 识别结果
     * @return 工作流及接入状态
     */
    public static UpstreamWorkflowVo from(UpstreamWorkflowDto workflow,
        WorkflowOnboardingDto receipt,
        WorkflowDiscoveryDto discovery) {
        return new UpstreamWorkflowVo(workflow.scheduled(),
            workflow.revision(),
            stepViews(workflow.steps()),
            workflow.intervalMinutes(),
            workflow.calendar(),
            workflow.entries(),
            workflow.tagOnly(),
            UpstreamWorkflowGraph.isMonitorOnly(workflow),
            receipt,
            discovery);
    }

    /**
     * 转换待校验的节点和可配置参数。
     *
     * @return 业务层保存请求
     */
    public UpstreamWorkflowDto toDraft() {
        return new UpstreamWorkflowDto(scheduled,
            revision,
            steps == null
                ? null
                : steps
                      .stream()
                      .map(step ->
                          step == null
                              ? null
                              : new UpstreamWorkflowDto.Step(step.kind(),
                                    step.value(),
                                    step.versionFromTag(),
                                    step.id(),
                                    step.name(),
                                    step.after(),
                                    step.input(),
                                    step.targetArchitecture(),
                                    step.script(),
                                    step.position(),
                                    step.conditions(),
                                    step.files(),
                                    step.values(),
                                    step.decision(),
                                    step.call(),
                                    step.action(),
                                    step.routing(),
                                    step.settings()))
                      .toList(),
            intervalMinutes,
            calendar,
            entries,
            tagOnly);
    }

    private static List<Node> stepViews(List<UpstreamWorkflowDto.Step> steps) {
        return steps
            .stream()
            .map(step ->
                new Node(step.kind(),
                    step.value(),
                    step.versionFromTag(),
                    step.id(),
                    step.name(),
                    step.after(),
                    step.input(),
                    step.targetArchitecture(),
                    step.script(),
                    step.position(),
                    step.conditions(),
                    step.files(),
                    step.values(),
                    step.decision(),
                    step.call() == null ? null : step.call().withoutSteps(),
                    step.action(),
                    step.routing(),
                    step.settings(),
                    UpstreamWorkflowPorts.outputs(step)))
            .toList();
    }

    /** 一个节点的执行结果和重试次数。 */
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

    /**
     * 运行快照以及当次执行的节点和状态。
     */
    public record Run(String id,
        String revision,
        List<Node> steps,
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
        UpstreamWorkflowDto.RunTiming timing,
        UpstreamWorkflowDto.RunOutcome outcome) {
        /**
         * 转换业务层运行快照。
         *
         * @param run 流程运行
         * @return 管理台运行状态
         */
        public static Run from(UpstreamWorkflowDto.Run run) {
            return new Run(run.id(),
                run.revision(),
                stepViews(run.steps()),
                run.ref(),
                run.state(),
                run.nextStep(),
                run.artifactId(),
                run.buildId(),
                run.message(),
                run.createdAt(),
                run
                    .nodes()
                    .stream()
                    .map(node ->
                        new NodeRun(node.id(),
                            node.state(),
                            node.artifactId(),
                            node.buildId(),
                            node.message(),
                            node.attempts(),
                            node.completedAt(),
                            node.log(),
                            node.children(),
                            node.outputs(),
                            node.incoming(),
                            node.approver()))
                    .toList(),
                run.entryName(),
                run.parentRunId(),
                run.timing(),
                run.outcome());
        }
    }
}
