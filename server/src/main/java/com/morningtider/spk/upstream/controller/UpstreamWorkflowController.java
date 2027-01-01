package com.morningtider.spk.upstream.controller;

import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.build.vo.BuildPipelineRequest;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.AdaptationScope;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalDecision;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ChildRun;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Notification;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ResourcePreview;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.RunSummary;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ScheduleCheck;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowSetupDto;
import com.morningtider.spk.upstream.dto.WorkflowDiscoveryDto;
import com.morningtider.spk.upstream.dto.WorkflowNotificationDeliveryDto;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import com.morningtider.spk.upstream.service.WorkflowNotificationService;
import com.morningtider.spk.upstream.service.WorkflowOnboardingService;
import com.morningtider.spk.upstream.vo.UpstreamWorkflowVo;
import com.morningtider.spk.upstream.vo.UpstreamWorkflowVo.Run;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端可视化更新流程及运行记录。
 */
@RestController
@RequestMapping("/api/admin/upstream/projects/{projectId}/workflow")
public class UpstreamWorkflowController {

    @Resource
    private UpstreamWorkflowService workflow;

    @Resource
    private WorkflowNotificationService notifications;

    @Resource
    private WorkflowOnboardingService onboarding;

    @Value("${platform.upstream.workflow-runner.enabled:true}")
    private boolean runner;

    /** 读取流程节点和调度配置。 */
    @GetMapping
    public Result<UpstreamWorkflowVo> configuration(@PathVariable String projectId) {
        return ResultUtils.success(UpstreamWorkflowVo.from(workflow.configuration(projectId),
                onboarding.receipt(projectId),
                runner ? onboarding.discovery(projectId) : null));
    }

    /**
     * 读取单节点检测流程可补全的手工编排草稿，不保存或触发任务。
     *
     * @param projectId 项目标识
     * @return 保留检测设置的完整节点草稿
     */
    @GetMapping("/template")
    public Result<UpstreamWorkflowVo> template(@PathVariable String projectId) {
        return ResultUtils.success(UpstreamWorkflowVo.from(workflow.completionTemplate(projectId)));
    }

    /**
     * 读取画布对应的提交适配范围，不保存、不执行。
     *
     * @param projectId 项目标识
     * @param configuration 当前草稿
     * @return 适配范围
     */
    @PostMapping("/adaptation-preview")
    public Result<List<AdaptationScope>> adaptationCoverage(@PathVariable String projectId,
        @RequestBody UpstreamWorkflowVo configuration) {
        return ResultUtils.success(workflow.adaptationCoverage(projectId, configuration.toDraft()));
    }

    /** 校验并保存项目的可视化流程。 */
    @PutMapping
    public Result<UpstreamWorkflowVo> save(@PathVariable String projectId,
        @RequestBody UpstreamWorkflowVo configuration,
        Principal principal) {
        return ResultUtils.success(UpstreamWorkflowVo.from(workflow.save(projectId,
                    configuration.toDraft(),
                    principal.getName())));
    }

    /** 只接受修订标识，服务端读取审批后的实际配置。 */
    public record ToolchainMigration(String expectedRevision,
        String fromRevision,
        String toRevision) {}

    /**
     * 管理员迁移或回退应用构建工具锁，不执行流水线。
     *
     * @param projectId 流水线所属项目
     * @param request 预期流程修订及待替换的两个配方修订
     * @param principal 已登录的管理员
     * @return 切换后的流程配置
     */
    @PostMapping("/toolchain-migration")
    public Result<UpstreamWorkflowVo> migrateToolchain(@PathVariable String projectId,
        @RequestBody ToolchainMigration request,
        Principal principal) {
        return ResultUtils.success(UpstreamWorkflowVo.from(workflow.migrateToolchain(projectId,
                    request.expectedRevision(),
                    request.fromRevision(),
                    request.toRevision(),
                    principal.getName())));
    }

    /** 管理员确认的自动接入配置。 */
    public record Setup(String commitSha,
        BuildPipelineRequest recipe,
        BuildPipelineRequest fallback,
        Boolean startNow,
        String expectedRevision,
        UpstreamWorkflowSetupDto.Release release,
        Integer minute,
        DsmTarget.Profile target,
        UpstreamWorkflowSetupDto.ApprovalMode approvalMode,
        UpstreamWorkflowSetupDto.Reuse reuse) {}

    /**
     * 根据已确认的源码配方或发行附件启用定时发布流程。
     *
     * @param projectId 项目标识
     * @param setup 当前提交及管理员确认的接入配置
     * @param preference 客户端请求服务端后台受理时使用 respond-async
     * @param principal 操作人
     * @return 已启用的流程
     */
    @PostMapping("/initialize")
    public Result<UpstreamWorkflowVo> initialize(@PathVariable String projectId,
        @RequestBody Setup setup,
        Principal principal,
        @RequestHeader(value = "Prefer", required = false) String preference) {
        UpstreamWorkflowSetupDto draft = new UpstreamWorkflowSetupDto(setup.commitSha(),
            setup.recipe() == null ? null : setup.recipe().toDraft(projectId),
            setup.fallback() == null
                ? null
                : setup.fallback().toDraft(projectId),
            Boolean.TRUE.equals(setup.startNow()),
            setup.expectedRevision(),
            setup.release(),
            setup.minute(),
            setup.target(),
            setup.approvalMode(),
            setup.reuse());
        if (runner && "respond-async".equals(preference)) {
            return ResultUtils.success(UpstreamWorkflowVo.from(workflow.configuration(projectId),
                    onboarding.submit(projectId, draft, principal.getName())));
        }
        return ResultUtils.success(UpstreamWorkflowVo.from(workflow.initialize(projectId, draft, principal.getName())));
    }

    /**
     * 只查询版本与声明，不创建流水线或签发审批。
     *
     * @param projectId 项目标识
     * @param mode 识别来源
     * @param principal 提交人
     * @return 后台识别回执，未开启运行器时为空
     */
    @PostMapping("/discovery")
    public Result<WorkflowDiscoveryDto> discover(@PathVariable String projectId,
        @RequestParam(defaultValue = "auto") String mode,
        Principal principal) {
        return ResultUtils.success(runner
                ? onboarding.discover(projectId, mode, principal.getName())
                : null);
    }

    /**
     * 获取当前项目的识别进度与提交。
     *
     * @param projectId 项目标识
     * @return 最近一次识别回执
     */
    @GetMapping("/discovery")
    public Result<WorkflowDiscoveryDto> discovery(@PathVariable String projectId) {
        return ResultUtils.success(runner ? onboarding.discovery(projectId) : null);
    }

    /** 读取运行失败时的通知目标。 */
    @GetMapping("/notifications")
    public Result<List<Notification>> notifications(@PathVariable String projectId) {
        return ResultUtils.success(notifications.configuration(projectId));
    }

    /** 保存运行失败时的通知目标。 */
    @PutMapping("/notifications")
    public Result<Void> updateNotifications(@PathVariable String projectId,
        @RequestBody List<Notification> items) {
        workflow.configuration(projectId);
        notifications.configure(projectId, items);
        return ResultUtils.success();
    }

    /** 读取某次流水线运行的自动通知投递记录。 */
    @GetMapping("/runs/{runId}/notifications")
    public Result<List<WorkflowNotificationDeliveryDto>> deliveries(@PathVariable String projectId,
        @PathVariable String runId) {
        workflow.readRun(projectId, runId);
        return ResultUtils.success(notifications.history(runId));
    }

    /** 在同一运行中只重发选中的失败通知。 */
    @PostMapping("/runs/{runId}/notifications/{deliveryId}/retry")
    public Result<Void> retryNotification(@PathVariable String projectId,
        @PathVariable String runId,
        @PathVariable String deliveryId,
        @RequestBody RetryRecipient request) {
        workflow.readRun(projectId, runId);
        notifications.retry(runId, deliveryId, request.recipient());
        return ResultUtils.success();
    }

    /** 管理员可选填本次重发使用的收件人。 */
    public record RetryRecipient(String recipient) {}

    /** 删除编排和触发配置，保留项目及历史。 */
    @DeleteMapping
    public Result<Void> deleteConfiguration(@PathVariable String projectId) {
        workflow.deleteConfiguration(projectId);
        return ResultUtils.success();
    }

    /** 预览从配置中解析的资源，不触发构建或入库。 */
    @PostMapping("/resource-preview")
    public Result<ResourcePreview> previewResource(@PathVariable String projectId,
        @RequestBody UpstreamWorkflowVo source) {
        if (source.steps() == null || source.steps().size() != 1) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SPK_SOURCE_INVALID);
        }
        return ResultUtils.success(workflow.previewResource(projectId,
                source.toDraft().steps().getFirst()));
    }

    /** 检测候选并提交一次流程运行。 */
    @PostMapping("/runs")
    public Result<Run> start(@PathVariable String projectId,
        @RequestParam(required = false) String entryId) {
        return ResultUtils.success(Run.from(entryId == null
                    ? workflow.start(projectId)
                    : workflow.startEntry(projectId,
                          entryId,
                          "manual:" + UUID.randomUUID(),
                          false)));
    }

    /** 运行指定修订的构建和验收节点，不执行审批及发布。 */
    @PostMapping("/runs/verify-only")
    public Result<Run> startVerification(@PathVariable String projectId,
        @RequestParam String revision,
        @RequestParam UUID requestId) {
        return ResultUtils.success(Run.from(workflow.startVerification(projectId, revision, requestId)));
    }

    /** 上传本地应用归档，完成摘要检查后提交打包流水线。 */
    @PostMapping(value = "/runs/application", consumes = "application/gzip")
    public Result<Run> startApplication(@PathVariable String projectId,
        @RequestParam String version,
        @RequestHeader(name = "X-Dependency-SHA256",
            required = false) String sha256,
        HttpServletRequest request) throws IOException {
        try (InputStream content = request.getInputStream()) {
            return ResultUtils.success(Run.from(workflow.startApplication(projectId,
                        version,
                        sha256,
                        content,
                        request.getContentLengthLong())));
        }
    }

    /** 查看运行详情，包括父流程下的子流水线。 */
    @GetMapping("/runs/{runId}")
    public Result<Run> read(@PathVariable String projectId,
        @PathVariable String runId) {
        return ResultUtils.success(Run.from(workflow.readRun(projectId, runId)));
    }

    /** 读取带节点快照的近期运行。 */
    @GetMapping("/runs")
    public Result<List<Run>> recent(@PathVariable String projectId) {
        return ResultUtils.success(workflow.recent(projectId).stream().map(Run::from).toList());
    }

    /** 分页查询全部顶层运行及调度历史。 */
    @GetMapping("/runs/page")
    public Result<ListPage<RunSummary>> history(@PathVariable String projectId,
        @RequestParam(required = false) String keyword,
        @RequestParam(required = false) String state,
        @RequestParam(required = false) String trigger,
        @RequestParam(required = false) String entry,
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int pageSize) {
        return ResultUtils.success(workflow.history(projectId,
                keyword,
                state,
                trigger,
                entry,
                page,
                pageSize));
    }

    /** 查询所选触发入口的调度结果，包括因检查失败而未启动的触发。 */
    @GetMapping("/schedule-history")
    public Result<ListPage<ScheduleCheck>> scheduleHistory(@PathVariable String projectId,
        @RequestParam(defaultValue = "") String entry,
        @RequestParam(defaultValue = "") String keyword,
        @RequestParam(defaultValue = "") String outcome,
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int pageSize) {
        return ResultUtils.success(workflow.scheduleHistory(projectId,
                entry,
                keyword,
                outcome,
                page,
                pageSize));
    }

    /** 补查一次失败的调度触发，保留原失败记录。 */
    @PostMapping("/schedule-history/{checkId}/retry")
    public Result<Void> retrySchedule(@PathVariable String projectId,
        @PathVariable String checkId) {
        workflow.retrySchedule(projectId, checkId);
        return ResultUtils.success();
    }

    /** 删除已结束的运行记录。 */
    @DeleteMapping("/runs/{runId}")
    public Result<Void> delete(@PathVariable String projectId,
        @PathVariable String runId) {
        workflow.deleteRun(projectId, runId);
        return ResultUtils.success();
    }

    /** 查看一个节点的子任务及状态。 */
    @GetMapping("/runs/{runId}/nodes/{nodeId}/children")
    public Result<List<ChildRun>> children(@PathVariable String projectId,
        @PathVariable String runId,
        @PathVariable String nodeId) {
        return ResultUtils.success(workflow.children(projectId, runId, nodeId));
    }

    /** 由当前管理员批准或拒绝等待中的通用审批节点。 */
    @PostMapping("/runs/{runId}/nodes/{nodeId}/decision")
    public Result<Run> decide(@PathVariable String projectId,
        @PathVariable String runId,
        @PathVariable String nodeId,
        @RequestBody ApprovalDecision decision,
        Principal principal) {
        return ResultUtils.success(Run.from(workflow.decide(projectId,
                    runId,
                    nodeId,
                    principal.getName(),
                    decision)));
    }

    /** 请求停止整个运行，包括活动子流程及构建任务。 */
    @PostMapping("/runs/{runId}/cancel")
    public Result<Run> cancel(@PathVariable String projectId,
        @PathVariable String runId,
        Principal principal) {
        return ResultUtils.success(Run.from(workflow.cancel(projectId, runId, principal.getName())));
    }

    /** 重试指定运行的失败节点。 */
    @PostMapping("/runs/{runId}/retry")
    public Result<Run> retry(@PathVariable String projectId,
        @PathVariable String runId,
        @RequestParam(required = false) String nodeId) {
        return ResultUtils.success(Run.from(workflow.retry(projectId, runId, nodeId)));
    }
}
