package com.morningtider.spk.build.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.build.component.BuildEnvironmentMonitor;
import com.morningtider.spk.build.component.BuildLogStream;
import com.morningtider.spk.build.dto.BuildProgressDto;
import com.morningtider.spk.build.dto.BuildScriptFilesDto.Content;
import com.morningtider.spk.build.service.BuildInfoParameterService;
import com.morningtider.spk.build.service.BuildScriptFileService;
import com.morningtider.spk.build.service.BuildScriptValuesService;
import com.morningtider.spk.build.service.BuildTaskService;
import com.morningtider.spk.build.vo.BuildAttemptLogVo;
import com.morningtider.spk.build.vo.BuildAttemptPhaseVo;
import com.morningtider.spk.build.vo.BuildEnvironmentVo;
import com.morningtider.spk.build.vo.BuildHistoryVo;
import com.morningtider.spk.build.vo.BuildInfoParameterVo;
import com.morningtider.spk.build.vo.BuildProgressVo;
import com.morningtider.spk.build.vo.BuildTaskRequest;
import com.morningtider.spk.build.vo.BuildTaskVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 管理端构建队列接口。
 */
@RestController
@RequestMapping("/api/admin/builds")
public class BuildTaskController {

    @Resource
    private BuildTaskService buildTaskService;

    @Resource
    private BuildInfoParameterService infoParameters;

    @Resource
    private BuildScriptFileService scriptFiles;

    @Resource
    private BuildScriptValuesService scriptValues;

    @Resource
    private BuildEnvironmentMonitor environmentMonitor;

    @Resource
    private BuildLogStream logStream;

    /**
     * 订阅指定构建的实时输出，与进度接口使用相同的管理权限。
     *
     * @param id 任务编号
     * @return 当前连接内的阶段和日志增量
     */
    @GetMapping(value = "/{id}/events",
        produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> events(@PathVariable String id) {
        buildTaskService.progress(id);
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .header("X-Accel-Buffering", "no")
            .body(logStream.subscribe(id));
    }

    /**
     * 读取成功脚本任务的结构化输出。
     *
     * @param id 构建任务标识
     * @return 脚本输出对象
     */
    @GetMapping("/{id}/script-values")
    public ResponseEntity<Result<JsonNode>> scriptValues(@PathVariable String id) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ResultUtils.success(scriptValues.outputs(id)));
    }

    /**
     * 下载脚本任务的独立输出文件。
     *
     * @param id 构建任务标识
     * @return 文件及完整性摘要
     */
    @GetMapping("/{id}/script-output")
    public ResponseEntity<byte[]> scriptOutput(@PathVariable String id) {
        Content file = scriptFiles.output(id);
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .contentType(MediaType.APPLICATION_OCTET_STREAM)
            .header(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"script-output.bin\"")
            .header("X-Content-SHA256", file.sha256())
            .body(file.bytes());
    }

    /**
     * 查看各执行实例的最近活动、预检、调度决策和进程趋势。
     *
     * @return 按认证身份区分的节点详情
     */
    @GetMapping("/workers")
    public Result<List<BuildEnvironmentMonitor.Worker>> workers() {
        return ResultUtils.success(environmentMonitor.workers());
    }

    /** 查看最近一次预检。 */
    @GetMapping("/environment")
    public Result<BuildEnvironmentVo> environment() {
        return ResultUtils.success(BuildEnvironmentVo.from(environmentMonitor.status()));
    }

    /**
     * 查询打包编辑器的 INFO 参数字典。
     *
     * @return 按展示顺序排列的字段名称、含义、示例和分组
     */
    @GetMapping("/info-parameters")
    public Result<List<BuildInfoParameterVo>> infoParameters() {
        return ResultUtils.success(infoParameters
                .listParameters()
                .stream()
                .map(BuildInfoParameterVo::from)
                .toList());
    }

    /**
     * 提交一个已检测版本的构建任务。
     *
     * @param request 项目、提交及镜像
     * @return 队列中的构建任务
     */
    @PostMapping
    public Result<BuildTaskVo> enqueue(@RequestBody BuildTaskRequest request) {
        return ResultUtils.success(BuildTaskVo.from(buildTaskService.enqueue(request.projectId(),
                    request.commitSha(),
                    request.image(),
                    request.pipelineRevisionId(),
                    request.packageVersion(),
                    request.applicationVersion())));
    }

    /**
     * 查询最近的构建任务。
     *
     * @return 最近任务及当前状态
     */
    @GetMapping
    public Result<List<BuildTaskVo>> recent() {
        return ResultUtils.success(buildTaskService.recent().stream().map(BuildTaskVo::from).toList());
    }

    /** 删除不再使用的已结束构建任务。 */
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable String id) {
        buildTaskService.delete(id);
        return ResultUtils.success();
    }

    /**
     * 查询按项目和状态筛选的完整构建历史。
     *
     * @param projectId 项目筛选，可为空
     * @param state 状态筛选，可为空
     * @param page 当前页
     * @return 本页任务及项目范围内各状态的计数
     */
    @GetMapping("/history")
    public Result<BuildHistoryVo> history(@RequestParam(required = false) String projectId,
        @RequestParam(required = false) String state,
        @RequestParam(defaultValue = "1") int page) {
        return ResultUtils.success(BuildHistoryVo.from(buildTaskService.history(projectId, state, page)));
    }

    /**
     * 查询产出指定安装包的任务来源。
     *
     * @param artifactId 安装包标识
     * @return 成功构建的固定输入快照
     */
    @GetMapping("/artifacts/{artifactId}")
    public Result<List<BuildTaskVo>> artifactBuilds(@PathVariable String artifactId) {
        return ResultUtils.success(buildTaskService
                .findByArtifact(artifactId)
                .stream()
                .map(BuildTaskVo::from)
                .toList());
    }

    /**
     * 重新排队一个失败、超时或已取消的任务。
     *
     * @param id 构建任务标识
     * @return 更新后的任务
     */
    @PostMapping("/{id}/retry")
    public Result<BuildTaskVo> retry(@PathVariable String id) {
        return ResultUtils.success(BuildTaskVo.from(buildTaskService.retry(id)));
    }

    /**
     * 取消排队或正在运行的构建任务。
     *
     * @param id 构建任务标识
     * @return 正在取消或已取消的任务
     */
    @PostMapping("/{id}/cancel")
    public Result<BuildTaskVo> cancel(@PathVariable String id) {
        return ResultUtils.success(BuildTaskVo.from(buildTaskService.cancel(id)));
    }

    /**
     * 查询指定构建任务的历史尝试阶段。
     *
     * @param id 任务标识
     * @return 最近的阶段时间线
     */
    @GetMapping("/{id}/phases")
    public Result<List<BuildAttemptPhaseVo>> phases(@PathVariable String id) {
        return ResultUtils.success(buildTaskService
                .phases(id)
                .stream()
                .map(phase ->
                    new BuildAttemptPhaseVo(phase.attemptId(),
                        phase.position(),
                        phase.stage(),
                        phase.elapsedMillis(),
                        phase.finishedAt(),
                        phase.name(),
                        phase.executor(),
                        phase.durationMillis(),
                        phase.state()))
                .toList());
    }

    /**
     * 查询运行阶段和最新的任务状态。
     *
     * @param id 任务标识
     * @return 当前阶段及任务详情
     */
    @GetMapping("/{id}/progress")
    public Result<BuildProgressVo> progress(@PathVariable String id) {
        BuildProgressDto progress = buildTaskService.progress(id);
        return ResultUtils.success(new BuildProgressVo(BuildTaskVo.from(progress.task()),
                progress.phase(),
                progress.phaseName(),
                progress.logTail(),
                progress.claim(),
                progress.projectTests(),
                progress.failureReason(),
                buildTaskService.recovery(progress.task())));
    }

    /**
     * 查询指定构建任务最近的执行输出。
     *
     * @param id 任务标识
     * @return 按尝试区分的输出文本
     */
    @GetMapping("/{id}/logs")
    public Result<List<BuildAttemptLogVo>> logs(@PathVariable String id) {
        return ResultUtils.success(buildTaskService
                .logs(id)
                .stream()
                .map(BuildAttemptLogVo::from)
                .toList());
    }

    /**
     * 下载一次构建的 gzip 日志归档。
     *
     * @param id 任务标识
     * @param attempt 该任务的尝试标识
     * @return 日志归档下载响应
     */
    @GetMapping("/{id}/logs/{attempt}/download")
    public ResponseEntity<byte[]> logArchive(@PathVariable String id,
        @PathVariable String attempt) {
        byte[] archive = buildTaskService.logArchive(id, attempt);
        ContentDisposition disposition = ContentDisposition.attachment()
            .filename("build-" + attempt + ".log.gz")
            .build();
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .contentType(MediaType.parseMediaType("application/gzip"))
            .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
            .body(archive);
    }
}
