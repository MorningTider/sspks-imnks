package com.morningtider.spk.upstream.controller;

import com.morningtider.spk.ai.dto.AiRecipePolicyDto;
import com.morningtider.spk.ai.dto.AiRecipeRepairDto;
import com.morningtider.spk.ai.dto.AiRecipeRepairRecordDto;
import com.morningtider.spk.ai.dto.AiRecipeSuggestionDto;
import com.morningtider.spk.ai.dto.AiReusableRepairDto;
import com.morningtider.spk.ai.service.AiProviderService;
import com.morningtider.spk.ai.service.AiRecipeRepairService;
import com.morningtider.spk.ai.vo.AiRecipeCallVo;
import com.morningtider.spk.ai.vo.AiRecipePolicyVo;
import com.morningtider.spk.ai.vo.AiRecipeRepairVo;
import com.morningtider.spk.ai.vo.AiRecipeSuggestionVo;
import com.morningtider.spk.artifact.vo.SpkArtifactVo;
import com.morningtider.spk.build.vo.BuildDependencyArchiveVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.platform.component.PlatformSchedules;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisReportDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamMonitorDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowCalendarDto;
import com.morningtider.spk.upstream.mapper.UpstreamProjectMapper.ScheduleRow;
import com.morningtider.spk.upstream.service.UpstreamAnalysisService;
import com.morningtider.spk.upstream.service.UpstreamAssetImportService;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamScheduleService;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import com.morningtider.spk.upstream.vo.UpstreamAnalysisReportVo;
import com.morningtider.spk.upstream.vo.UpstreamAnalysisVo;
import com.morningtider.spk.upstream.vo.UpstreamAssetImportRequest;
import com.morningtider.spk.upstream.vo.UpstreamCandidateVo;
import com.morningtider.spk.upstream.vo.UpstreamFailureVo;
import com.morningtider.spk.upstream.vo.UpstreamProjectVo;
import com.morningtider.spk.upstream.vo.UpstreamRecipeRepairRequest;
import com.morningtider.spk.upstream.vo.UpstreamRecipeSuggestionRequest;
import com.morningtider.spk.upstream.vo.UpstreamScheduleVo;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端上游项目配置接口。
 */
@RestController
@RequestMapping("/api/admin/upstream/projects")
public class UpstreamProjectController {

    @Resource
    private PlatformSchedules schedules;

    /** 返回后台实际使用的上游检测周期和时区。 */
    @GetMapping("/schedule-status")
    public Result<ScheduleStatus> scheduleStatus() {
        return ResultUtils.success(platformSchedule());
    }

    /**
     * 校验触发节点的时间表并预览后续三次触发，不修改已保存的计划。
     *
     * @param draft 调度表单的时间配置
     * @return 未来三次触发的 Unix 毫秒时间
     */
    @PostMapping("/schedule-preview")
    public Result<List<Long>> previewSchedule(@RequestBody UpstreamWorkflowCalendarDto draft) {
        return ResultUtils.success(workflows.previewSchedule(draft));
    }

    private ScheduleStatus platformSchedule() {
        PlatformSchedules.TriggerStatus timer = schedules.upstreamStatus();
        boolean enabled = timer.cron() != null && !"-".equals(timer.cron());
        return new ScheduleStatus(enabled,
            enabled ? timer.cron() : null,
            timer.zone(),
            timer.next() == null ? null : timer.next().toEpochMilli());
    }

    public record ScheduleStatus(boolean enabled,
        String cron,
        String zone,
        Long nextCheckAt) {}

    @Resource
    private UpstreamProjectService projects;

    @Resource
    private UpstreamWorkflowService workflows;

    /**
     * 创建仅检查版本的 Git 项目和每小时触发入口。
     *
     * @param request 公开仓库的检测配置
     * @param principal 当前登录的管理员
     * @return 已接入的项目
     */
    // prettier-ignore
    @PostMapping("/monitor")
    public Result<UpstreamProjectVo> monitor(@Valid @RequestBody UpstreamMonitorDto request
            , Principal principal) {
        return ResultUtils.success(UpstreamProjectVo.from(workflows.monitor(request, principal.getName())));
    }

    @Resource
    private UpstreamAssetImportService imports;

    @Resource
    private UpstreamScheduleService upstreamScheduleService;

    @Resource
    private UpstreamAnalysisService analysis;

    @Resource
    private AiProviderService aiProviders;

    @Resource
    private AiRecipeRepairService aiRepairs;

    /**
     * 查询已保存的版本来源配置。
     *
     * @return 项目配置列表
     */
    @GetMapping
    public Result<List<UpstreamProjectVo>> list() {
        return ResultUtils.success(projects.list().stream().map(UpstreamProjectVo::from).toList());
    }

    /** 按项目、触发器名称和启用状态分页读取调度。 */
    @GetMapping("/schedules/page")
    public Result<ListPage<ScheduleRow>> schedules(@RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int pageSize,
        @RequestParam(defaultValue = "") String keyword,
        @RequestParam(defaultValue = "") String status,
        @RequestParam(defaultValue = "") String projectId) {
        ScheduleStatus platform = platformSchedule();
        return ResultUtils.success(projects.schedules(page,
                pageSize,
                keyword,
                status,
                projectId,
                platform.enabled(),
                platform.zone(),
                platform.nextCheckAt()));
    }

    /** 根据筛选条件分页读取项目和流水线列表。 */
    @GetMapping("/page")
    public Result<ListPage<UpstreamProjectVo>> page(@RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int pageSize,
        @RequestParam(defaultValue = "") String keyword,
        @RequestParam(defaultValue = "") String source,
        @RequestParam(defaultValue = "") String policy,
        @RequestParam(defaultValue = "") String kind) {
        return ResultUtils.success(projects
                .page(page, pageSize, keyword, source, policy, kind)
                .map(UpstreamProjectVo::from));
    }

    /** 删除项目配置、调度及选定的构建历史。 */
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable String id,
        @RequestParam(defaultValue = "false") boolean purgeHistory) {
        projects.delete(id, purgeHistory);
        return ResultUtils.success();
    }

    /**
     * 保存新项目。
     *
     * @param draft 待保存配置
     * @return 新项目
     */
    @PostMapping
    public Result<UpstreamProjectVo> create(@RequestBody UpstreamProjectVo draft) {
        return ResultUtils.success(UpstreamProjectVo.from(projects.save(null, draft.toDraft())));
    }

    /**
     * 修改已有项目。
     *
     * @param id 项目标识
     * @param draft 新版本来源配置
     * @return 更新后的项目
     */
    // prettier-ignore
    @PutMapping("/{id}")
    public Result<UpstreamProjectVo> update(@PathVariable String id
            , @RequestBody UpstreamProjectVo draft) {
        return ResultUtils.success(UpstreamProjectVo.from(projects.save(id, draft.toDraft())));
    }

    /**
     * 读取项目定期检测间隔。
     *
     * @param id 项目标识
     * @return 项目检测周期
     */
    @GetMapping("/{id}/schedule")
    public Result<UpstreamScheduleVo> schedule(@PathVariable String id) {
        UpstreamScheduleService.Schedule schedule =
            upstreamScheduleService.schedule(id);
        return ResultUtils.success(new UpstreamScheduleVo(schedule.intervalMinutes(),
                schedule.nextCheckAt()));
    }

    /**
     * 修改项目定期检测间隔。
     *
     * @param id 项目标识
     * @param intervalMinutes 分钟数，零表示跟随平台
     * @return 保存后的周期
     */
    // prettier-ignore
    @PutMapping("/{id}/schedule")
    public Result<UpstreamScheduleVo> updateSchedule(@PathVariable String id
            , @RequestParam int intervalMinutes) {
        upstreamScheduleService.setInterval(id, intervalMinutes);
        return schedule(id);
    }

    /**
     * 使用已保存项目配置检查上游版本。
     *
     * @param id 项目标识
     * @return 当前候选及固定提交
     */
    @PostMapping("/{id}/candidate")
    public Result<UpstreamCandidateVo> candidate(@PathVariable String id) {
        return ResultUtils.success(UpstreamCandidateVo.from(projects.check(id)));
    }

    /**
     * 返回最近一次成功检测，不访问上游。
     *
     * @param id 项目标识
     * @return 已保存结果，暂无记录时数据为空
     */
    @GetMapping("/{id}/candidate")
    public Result<UpstreamCandidateVo> latestCandidate(@PathVariable String id) {
        UpstreamCheckDto result = projects.latestCheck(id);
        return ResultUtils.success(result == null ? null : UpstreamCandidateVo.from(result));
    }

    /**
     * 分析已保存项目的固定提交。
     *
     * @param id 项目标识
     * @param commitSha 管理员当前查看的提交
     * @param parameters 可选的 Compose 公开参数
     * @return 构建入口、可选模板和未知配置
     */
    @PostMapping("/{id}/analysis")
    public Result<UpstreamAnalysisVo> analyze(@PathVariable String id,
        @RequestParam String commitSha,
        @RequestBody(required = false) List<String> parameters) {
        return ResultUtils.success(UpstreamAnalysisVo.from(parameters == null || parameters.isEmpty()
                    ? analysis.analyze(id, commitSha)
                    : analysis.preview(id, commitSha, parameters)));
    }

    /**
     * 读取当前候选的分析和最近一次失败摘要。
     *
     * @param id 项目标识
     * @param commitSha 管理员当前查看的提交
     * @return 最近一次成功的分析及尝试状态
     */
    @GetMapping("/{id}/analysis")
    public Result<UpstreamAnalysisReportVo> latestAnalysis(@PathVariable String id,
        @RequestParam String commitSha) {
        UpstreamAnalysisReportDto report = analysis.latest(id, commitSha);
        return ResultUtils.success(report == null
                ? null
                : new UpstreamAnalysisReportVo(report.analysis() == null
                          ? null
                          : UpstreamAnalysisVo.from(report.analysis()),
                      report.analyzedAt(),
                      report.attemptedAt(),
                      report.errorCode(),
                      report.errorMessage()));
    }

    /**
     * 根据固定提交和管理员说明请求候选配方。
     *
     * @param id 项目标识
     * @param input 提交、模型服务及人工补充
     * @return 可供人工检查的配方建议
     */
    @PostMapping("/{id}/recipe-suggestion")
    public Result<AiRecipeSuggestionVo> suggestRecipe(@PathVariable String id,
        @RequestBody UpstreamRecipeSuggestionRequest input) {
        AiRecipeSuggestionDto result = aiProviders.suggestRecipe(id,
            input.provider(),
            analysis.analyze(id, input.commitSha()),
            input.notes());
        return ResultUtils.success(toSuggestionVo(result));
    }

    /**
     * 根据失败的流水线任务生成候选修复。
     *
     * @param id 项目标识
     * @param input 失败任务和管理员选定的日志
     * @return 待审核的建议、原修订和剩余次数
     */
    @PostMapping("/{id}/recipe-repair")
    public Result<AiRecipeRepairVo> repairRecipe(@PathVariable String id,
        @RequestBody UpstreamRecipeRepairRequest input) {
        AiRecipeRepairDto result = aiRepairs.repair(id,
            input.taskId(),
            input.commitSha(),
            input.provider(),
            input.excerpt());
        return ResultUtils.success(new AiRecipeRepairVo(toSuggestionVo(result.suggestion()),
                result.originalRevisionId(),
                result.changedFields(),
                result.remaining(),
                result.repairId()));
    }

    /**
     * 由管理员提交已核对的修复差异进行试构建。
     *
     * @param id 项目标识
     * @param taskId 原失败任务
     * @param repairId 建议标识
     * @param principal 当前管理员
     * @return 含试构建进展的历史
     */
    @PostMapping("/{id}/recipe-repairs/{taskId}/{repairId}/replay")
    public Result<List<AiRecipeRepairRecordDto>> replay(@PathVariable String id,
        @PathVariable String taskId,
        @PathVariable String repairId,
        Principal principal) {
        return ResultUtils.success(aiRepairs.replay(id, taskId, repairId, principal.getName()));
    }

    /**
     * 登记对已通过独立脚本试构建的人工审批。
     *
     * @param id 项目标识
     * @param taskId 原失败任务
     * @param repairId 建议标识
     * @param principal 审批管理员
     * @return 操作结果
     */
    @PostMapping("/{id}/recipe-repairs/{taskId}/{repairId}/approve-script")
    public Result<Void> approveScript(@PathVariable String id,
        @PathVariable String taskId,
        @PathVariable String repairId,
        Principal principal) {
        aiRepairs.approveScript(id, taskId, repairId, principal.getName());
        return ResultUtils.success();
    }

    /**
     * 查看同一项目可复核的历史差异，不发送日志或请求模型。
     *
     * @param id 项目标识
     * @param taskId 当前失败任务
     * @return 满足相同输入和错误条件的已审批记录
     */
    @GetMapping("/{id}/recipe-repairs/{taskId}/candidates")
    public Result<List<AiReusableRepairDto>> candidates(@PathVariable String id,
        @PathVariable String taskId) {
        return ResultUtils.success(aiRepairs.candidates(id, taskId));
    }

    /**
     * 从已审批历史修复创建一次新的独立试构建。
     *
     * @param id 项目标识
     * @param taskId 当前失败任务
     * @param repairId 原建议标识
     * @param principal 操作者
     * @return 当前任务的修复请求
     */
    @PostMapping("/{id}/recipe-repairs/{taskId}/{repairId}/reuse")
    public Result<List<AiRecipeRepairRecordDto>> reuse(@PathVariable String id,
        @PathVariable String taskId,
        @PathVariable String repairId,
        Principal principal) {
        return ResultUtils.success(aiRepairs.reuse(id, taskId, repairId, principal.getName()));
    }

    @GetMapping("/{id}/recipe-repairs/{taskId}")
    public Result<List<AiRecipeRepairRecordDto>> recipeRepairHistory(@PathVariable String id,
        @PathVariable String taskId) {
        return ResultUtils.success(aiRepairs.history(id, taskId));
    }

    private AiRecipeSuggestionVo toSuggestionVo(AiRecipeSuggestionDto result) {
        return new AiRecipeSuggestionVo(result.model(),
            result.deploymentMode(),
            result.template(),
            result.workDirectory(),
            result.artifactPath(),
            result.packageInfo(),
            result.serviceScript(),
            result.summary());
    }

    /**
     * 查看项目已结束的候选配方模型调用。
     *
     * @param id 项目标识
     * @return 最近的调用状态、令牌用量及可估算的费用
     */
    @GetMapping("/{id}/recipe-calls")
    public Result<List<AiRecipeCallVo>> recipeCalls(@PathVariable String id) {
        return ResultUtils.success(aiProviders
                .recipeCalls(id)
                .stream()
                .map(AiRecipeCallVo::from)
                .toList());
    }

    /**
     * 查询项目的候选配方模型策略。
     *
     * @param id 项目标识
     * @return 服务顺序与预算
     */
    @GetMapping("/{id}/recipe-policy")
    public Result<AiRecipePolicyVo> recipePolicy(@PathVariable String id) {
        return ResultUtils.success(toRecipePolicyVo(aiProviders.recipePolicy(id)));
    }

    /**
     * 保存项目的候选配方模型顺序与预算。
     *
     * @param id 项目标识
     * @param input 有序服务与预算
     * @return 保存后的项目策略
     */
    @PutMapping("/{id}/recipe-policy")
    public Result<AiRecipePolicyVo> saveRecipePolicy(@PathVariable String id,
        @RequestBody AiRecipePolicyVo input) {
        return ResultUtils.success(toRecipePolicyVo(aiProviders.saveRecipePolicy(id,
                    new AiRecipePolicyDto(input.providers(),
                        input.dailyCalls(),
                        input.maxOutputTokens()))));
    }

    private AiRecipePolicyVo toRecipePolicyVo(AiRecipePolicyDto policy) {
        return policy == null
            ? null
            : new AiRecipePolicyVo(policy.providers(),
                  policy.dailyCalls(),
                  policy.maxOutputTokens());
    }

    /**
     * 查询项目近期检测失败记录。
     *
     * @param id 项目标识
     * @return 失败历史
     */
    @GetMapping("/{id}/failures")
    public Result<List<UpstreamFailureVo>> failures(@PathVariable String id) {
        return ResultUtils.success(projects
                .recentFailures(id)
                .stream()
                .map(UpstreamFailureVo::from)
                .toList());
    }

    /**
     * 导入已确认的正式发行版附件。
     *
     * @param id 项目标识
     * @param asset 已预览的候选和附件
     * @return 草稿或重复上传的已有安装包
     * @throws Exception 下载和写入失败时抛出
     */
    // prettier-ignore
    @PostMapping("/{id}/import")
    public Result<SpkArtifactVo> importAsset(@PathVariable String id
            , @RequestBody UpstreamAssetImportRequest asset) throws Exception {
        return ResultUtils.success(SpkArtifactVo.from(imports.importAsset(id, asset.commitSha(), asset.name(), asset.digest())));
    }

    /**
     * 将固定发行附件保存为构建步骤的只读依赖。
     *
     * @param id 项目标识
     * @param asset 已确认的标签、提交、文件名和原始摘要
     * @return 供构建步骤填写的归档摘要
     */
    @PostMapping("/{id}/release-dependency")
    public Result<BuildDependencyArchiveVo> prepareReleaseDependency(@PathVariable String id,
        @RequestBody UpstreamAssetImportRequest asset) {
        return ResultUtils.success(BuildDependencyArchiveVo.from(imports.prepareBuildAsset(id,
                    asset.commitSha(),
                    asset.releaseTag(),
                    asset.name(),
                    asset.digest())));
    }
}
