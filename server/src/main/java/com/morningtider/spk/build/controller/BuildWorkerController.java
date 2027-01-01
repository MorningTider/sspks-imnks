package com.morningtider.spk.build.controller;

import com.morningtider.spk.artifact.component.UpgradeDeclarations;
import com.morningtider.spk.build.component.BuildAdmission;
import com.morningtider.spk.build.component.BuildEnvironmentMonitor;
import com.morningtider.spk.build.component.BuildLogStream;
import com.morningtider.spk.build.dto.BuildCapacity;
import com.morningtider.spk.build.dto.BuildClaimDto;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Check;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.DockerStatus;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.DockerUsage;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.ProcessSample;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Resources;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.State;
import com.morningtider.spk.build.dto.BuildImageDto;
import com.morningtider.spk.build.dto.BuildScriptFilesDto.Content;
import com.morningtider.spk.build.service.BuildImageService;
import com.morningtider.spk.build.service.BuildScriptFileService;
import com.morningtider.spk.build.service.BuildTaskService;
import com.morningtider.spk.build.support.WorkerLease;
import com.morningtider.spk.build.vo.BuildClaimVo;
import com.morningtider.spk.build.vo.BuildImageVo;
import com.morningtider.spk.build.vo.BuildPipelineVo;
import com.morningtider.spk.build.vo.BuildTaskVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.platform.component.DependencyVerifications;
import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.dto.RuntimePolicy;
import com.morningtider.spk.platform.service.DependencySourcesService;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.platform.vo.DependencyVerificationVo;
import com.morningtider.spk.upstream.dto.GitRepositoryAccessDto;
import jakarta.annotation.Resource;
import java.security.Principal;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 独立构建 Worker 的任务领取及回传接口。
 */
@RestController
@ConditionalOnProperty(name = "platform.local-build.enabled",
    havingValue = "false",
    matchIfMissing = true)
@RequestMapping("/api/worker/builds")
public class BuildWorkerController {

    @Resource
    private UpgradeDeclarations bindingCatalog;

    @Resource
    private DependencySourcesService dependencySources;

    @Resource
    private DependencyVerifications probes;

    @Resource
    private PlatformSettingsService policies;

    @Value("${SPK_BUILD_TIMEOUT_SECONDS:900}")
    private int buildSeconds;

    @Resource
    private BuildTaskService buildTaskService;

    @Resource
    private BuildScriptFileService scriptFiles;

    @Resource
    private BuildImageService images;

    @Resource
    private BuildEnvironmentMonitor environmentMonitor;

    @Resource
    private BuildAdmission admission;

    @Resource
    private BuildLogStream logStream;

    /**
     * 回报告知是否可领取任务及构建节点的剩余资源。
     *
     * @param state 有限的预检状态
     * @param freeBytes 工作区可用字节数，可空
     * @param minimumFreeBytes 预检要求的最少字节数，可空
     * @param availableMemoryBytes 宿主可用内存字节数，可空
     * @param minimumAvailableMemoryBytes 预检要求的最少可用内存，可空
     * @param dockerStatus 本次 Docker 采集状态，旧版或关闭采集时省略
     * @param dockerEngine Docker 引擎 ID 的 SHA-256
     * @param dockerImageBytes 镜像占用估值
     * @param dockerCacheBytes 构建缓存占用估值
     * @param dockerReclaimableBytes 构建缓存预计可回收量
     * @param resources 主机和 Docker 实时采样，旧客户端可省略
     * @param processSample 执行进程的 CPU 和常驻内存，可省略
     * @param principal 通过节点认证的执行账号
     * @return 报告确认
     */
    @PostMapping("/preflight")
    public Result<Void> preflight(@RequestParam State state,
        @RequestParam(required = false) Long freeBytes,
        @RequestParam(required = false) Long minimumFreeBytes,
        @RequestParam(required = false) Long availableMemoryBytes,
        @RequestParam(required = false) Long minimumAvailableMemoryBytes,
        @RequestParam(required = false) DockerStatus dockerStatus,
        @RequestParam(required = false) String dockerEngine,
        @RequestParam(required = false) Long dockerImageBytes,
        @RequestParam(required = false) Long dockerCacheBytes,
        @RequestParam(required = false) Long dockerReclaimableBytes,
        @RequestParam(required = false) String resources,
        @RequestParam(required = false) String processSample,
        Principal principal) {
        DockerUsage docker =
            dockerStatus == null &&
            dockerEngine == null &&
            dockerImageBytes == null &&
            dockerCacheBytes == null &&
            dockerReclaimableBytes == null
                ? null
                : new DockerUsage(dockerStatus,
                      dockerEngine,
                      dockerImageBytes,
                      dockerCacheBytes,
                      dockerReclaimableBytes);
        environmentMonitor.report(principal.getName(),
            new Check(state,
                freeBytes,
                minimumFreeBytes,
                availableMemoryBytes,
                minimumAvailableMemoryBytes,
                docker,
                Resources.parse(resources)),
            ProcessSample.parse(processSample));
        return ResultUtils.success();
    }

    /**
     * 空闲时仅领取当前账号的单出口样本检测。
     *
     * @param dependencyCatalogV2 能否读取新版完整受管目录
     * @param principal 已认证的执行账号
     * @return 当前租约，无检测时为空
     */
    @PostMapping("/dependency-probes/claim")
    public Result<DependencyVerificationVo.Claim> claimProbe(@RequestParam(defaultValue = "false") boolean dependencyCatalogV2,
        Principal principal) {
        return ResultUtils.success(probes.claim(principal.getName(), dependencyCatalogV2));
    }

    /**
     * 回报受限的检测计量值，不接收原始正文、地址或异常信息。
     *
     * @param id 探测标识
     * @param leaseId 本次领取标识
     * @param outcome 结论
     * @param bytes 样本大小
     * @param elapsedMillis 用时
     * @param digest 样本摘要
     * @param proxy 实际代理标识
     * @param principal 已认证的执行账号
     * @return 确认
     */
    @PostMapping("/dependency-probes/{id}/finish")
    public Result<Void> finishProbe(@PathVariable String id,
        @RequestParam String leaseId,
        @RequestParam DependencyVerifications.Outcome outcome,
        @RequestParam int bytes,
        @RequestParam long elapsedMillis,
        @RequestParam(required = false) String digest,
        @RequestParam(required = false) String proxy,
        Principal principal) {
        probes.finish(principal.getName(),
            id,
            leaseId,
            outcome,
            bytes,
            elapsedMillis,
            digest,
            proxy);
        return ResultUtils.success();
    }

    /**
     * 领取一个固定镜像缓存任务。
     *
     * @param offlineImages 此执行端能否读取离线镜像归档
     * @param principal 已认证的节点账号
     * @return 镜像引用和执行租约，队列为空时数据为空
     */
    @PostMapping("/image-preparations/claim")
    public Result<BuildImageVo.Claim> claimImage(@RequestParam(defaultValue = "false") boolean offlineImages,
        @RequestParam(required = false) String hostArchitecture,
        @RequestParam(required = false) String targetPlatform,
        Principal principal) {
        BuildImageDto.Claim claim = images.claim(offlineImages,
            principal.getName(),
            BuildCapacity.checkedTarget(hostArchitecture, targetPlatform));
        return ResultUtils.success(claim == null
                ? null
                : new BuildImageVo.Claim(claim.id(),
                      claim.image(),
                      WorkerLease.token(claim.leaseId()),
                      claim.resourceFetchSettings()));
    }

    /**
     * 回传镜像缓存结果。
     *
     * @param id 镜像任务标识
     * @param leaseId 执行租约
     * @param actualImageId 校验成功后的本地镜像标识
     * @param failure 下载或校验失败原因
     * @param principal 已认证的节点账号
     * @return 完成确认
     */
    @PostMapping("/image-preparations/{id}/finish")
    public Result<Void> finishImage(@PathVariable String id,
        @RequestParam String leaseId,
        @RequestParam(required = false) String actualImageId,
        @RequestParam(required = false) String failure,
        Principal principal) {
        images.finish(id,
            WorkerLease.scope(principal.getName(), leaseId),
            new BuildImageDto.Outcome(actualImageId, failure));
        return ResultUtils.success();
    }

    /**
     * 领取一个排队的构建任务。
     *
     * @param platformPipeline Worker 是否支持平台管理的流水线
     * @param spkVersionOverride Worker 是否支持任务指定的 SPK 版本
     * @param pipelineSchemaVersion Worker 支持的最高流水线格式版本
     * @param upgradeHooks Worker 是否支持自定义升级脚本
     * @param httpsGit Worker 是否支持通用 HTTPS Git 拉取
     * @param heartbeat Worker 是否支持短租约心跳
     * @param composePipeline Worker 是否支持 Compose 流水线
     * @param managedAcceptance 是否按租约读取验收参数
     * @param acceptanceExtensionsSha256 原始业务规则摘要
     * @param acceptanceContractsSha256 原始升级契约摘要
     * @param dependencySourcesSha256 Worker 受信依赖源目录摘要
     * @param dependencyCatalog 是否支持本机共享的依赖源授权副本
     * @param dependencyCatalogV2 是否支持完整受管目录和可配置的默认源
     * @param pythonWheels 支持 BuildKit 在命令执行前准备离线 Python wheel
     * @param buildkitPnpmRevisions 部署授权准备 pnpm 依赖的 BuildKit 修订清单
     * @param executionPermit 执行第一条项目命令前向平台申请许可
     * @param principal 已认证的节点账号
     * @return 任务与租约，队列为空时返回空数据
     */
    @Transactional
    // prettier-ignore
    @PostMapping("/claim")
    public Result<BuildClaimVo> claim(@RequestParam(defaultValue = "false") boolean platformPipeline,
        @RequestParam(defaultValue = "false") boolean spkVersionOverride,
        @RequestParam(defaultValue = "1") int pipelineSchemaVersion,
        @RequestParam(defaultValue = "false") boolean upgradeHooks,
        @RequestParam(defaultValue = "false") boolean httpsGit,
        @RequestParam(defaultValue = "false") boolean heartbeat,
        @RequestParam(defaultValue = "false") boolean composePipeline,
        @RequestParam(defaultValue = "false") boolean scriptTasks,
        @RequestParam(defaultValue = "false") boolean scriptFileTransfers,
        @RequestParam(defaultValue = "false") boolean scriptValueTransfers,
        @RequestParam(defaultValue = "false") boolean managedAcceptance,
        @RequestParam(required = false) String acceptanceExtensionsSha256,
        @RequestParam(required = false) String acceptanceContractsSha256,
        @RequestParam(required = false) String dependencySourcesSha256,
        @RequestParam(defaultValue = "false") boolean dependencyCatalog,
        @RequestParam(defaultValue = "false") boolean dependencyCatalogV2,
        @RequestParam(defaultValue = "false") boolean pythonWheels,
        @RequestParam(defaultValue = "") String buildkitPnpmRevisions,
        @RequestParam(defaultValue = "false") boolean executionPermit,
        @RequestParam(defaultValue = "0") int executionVersion,
        @RequestParam(defaultValue = "0") int buildLimit,
        @RequestParam(defaultValue = "0") int builderLimit,
        @RequestParam(defaultValue = "0") int clientLimit,
        @RequestParam(required = false) String snapshotter,
        @RequestParam(defaultValue = "false") boolean controlledNetwork,
        @RequestParam(required = false) String hostArchitecture,
        @RequestParam(required = false) String targetPlatform,
        Principal principal) {
        admission.lockQueue();
        AutomationSettings settings = policies.automation();
        RuntimePolicy runtime = settings.runtime();
        BuildCapacity capacity = new BuildCapacity(executionVersion,
            buildLimit,
            clientLimit,
            builderLimit,
            snapshotter,
            controlledNetwork,
            hostArchitecture,
            targetPlatform);
        if (!bindingCatalog.compatible(managedAcceptance
                    ? acceptanceExtensionsSha256 +
                          " " +
                          acceptanceContractsSha256
                    : null)) {
            environmentMonitor.observe(principal.getName(),
                pipelineSchemaVersion,
                capacity,
                "请升级 Worker 并同步受信验收基线",
                null);
            return ResultUtils.success(null);
        }
        if (!capacity.supports(runtime, buildSeconds)) {
            environmentMonitor.observe(principal.getName(),
                pipelineSchemaVersion,
                capacity,
                executionVersion == 0
                    ? "旧版 Worker 不支持当前额度"
                    : "执行协议或资源额度不匹配",
                null);
            return ResultUtils.success(null);
        }
        environmentMonitor.observe(principal.getName(),
            pipelineSchemaVersion,
            capacity,
            "正在匹配",
            null);
        BuildClaimDto claim = buildTaskService.claim(platformPipeline,
            spkVersionOverride,
            pipelineSchemaVersion,
            upgradeHooks,
            httpsGit,
            heartbeat,
            composePipeline,
            scriptTasks,
            scriptFileTransfers,
            scriptValueTransfers,
            principal.getName(),
            capacity.targetPlatform(),
            dependencySourcesSha256,
            pythonWheels,
            dependencyCatalog,
            dependencyCatalogV2,
            buildkitPnpmRevisions);
        boolean permit = heartbeat && executionPermit;
        if (claim != null && permit) buildTaskService.reserveExecution(claim.leaseId());
        environmentMonitor.observe(principal.getName(),
            pipelineSchemaVersion,
            capacity,
            claim != null
                ? "已领取"
                : dependencySources.compatible(dependencySourcesSha256,
                        dependencyCatalog,
                        dependencyCatalogV2)
                  ? "等待匹配任务"
                  : "自动下载依赖需升级 Worker、同步依赖源目录并复核策略",
            claim == null ? null : claim.task().id());
        return ResultUtils.success(claim == null
                ? null
                : new BuildClaimVo(BuildTaskVo.from(claim.task()),
                      WorkerLease.token(claim.leaseId()),
                      claim.leaseUntil(),
                      claim.pipeline() == null
                          ? null
                          : BuildPipelineVo.from(claim.pipeline()),
                      claim.packageVersion(),
                      heartbeat,
                      claim.packageIcon(),
                      claim.nativePackageRequired(),
                      claim.script(),
                      claim.scriptFiles(),
                      claim.scriptValues(),
                      claim.sourceArchive(),
                      claim.applicationOnly(),
                      claim.applicationArchive(),
                      claim.releaseAssets(),
                      claim.gitFetchSettings(),
                      claim.resourceFetchSettings(),
                      claim.executionBudget(),
                      claim.managedAcceptance(),
                      claim.dependencySources(),
                      claim.environmentPlan(),
                      permit,
                      permit && settings.resourceScheduling()
                          ? settings.memoryHeadroomMiB()
                          : 0));
    }

    /**
     * 在首次执行项目命令前核对执行身份和当前租约，等待数据库提交后放行。
     *
     * @param id 构建标识
     * @param leaseId 执行端得到的租约令牌
     * @param principal 已认证的执行账号
     * @return 仅首次有效请求可获得执行许可
     */
    @PostMapping("/{id}/execution-permit")
    public Result<Boolean> grantExecution(@PathVariable String id,
        @RequestParam String leaseId,
        Principal principal) {
        buildTaskService.grantExecution(id,
            WorkerLease.scope(principal.getName(), leaseId));
        return ResultUtils.success(true);
    }

    /**
     * 确认 Worker 仍在执行，并为当前租约续期。
     *
     * @param id 任务标识
     * @param leaseId 当前租约
     * @param phase 正在执行的阶段，旧 Worker 可省略
     * @param logTail 最近的脱敏日志片段
     * @param resources 运行中的主机和本租约任务采样
     * @param processSample 本次心跳新取得的执行进程采样，可省略
     * @param principal 已认证的节点账号
     * @return 心跳确认
     */
    @PostMapping("/{id}/heartbeat")
    public Result<Void> heartbeat(@PathVariable String id,
        @RequestParam String leaseId,
        @RequestParam(required = false) String phase,
        @RequestParam(required = false) String logTail,
        @RequestParam(required = false) String resources,
        @RequestParam(required = false) String processSample,
        Principal principal) {
        String scoped = WorkerLease.scope(principal.getName(), leaseId);
        Resources sample = Resources.parse(resources);
        String visible = buildTaskService.heartbeat(id, scoped, phase, logTail);
        if (phase != null) logStream.publish(id, phase, visible, false);
        environmentMonitor.active(principal.getName(),
            id,
            sample,
            ProcessSample.parse(processSample));
        if (sample != null) admission.sample(id, scoped, sample);
        return ResultUtils.success();
    }

    /**
     * 向持有有效租约的 Worker 提供 Git 拉取凭证。
     *
     * @param id 任务标识
     * @param leaseId 领取时返回的租约
     * @param principal 已认证的节点账号
     * @return 仅供本次源码拉取使用的凭证
     */
    // prettier-ignore
    @PostMapping("/{id}/git-access")
    public ResponseEntity<Result<GitRepositoryAccessDto>> gitAccess(@PathVariable String id
            , @RequestParam String leaseId
            , Principal principal) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ResultUtils.success(buildTaskService.gitAccess(id, WorkerLease.scope(principal.getName(), leaseId))));
    }

    /**
     * 读取本次任务明确声明的一个前置脚本文件。
     *
     * @param id 领取的任务
     * @param leaseId 当前任务租约
     * @param name 配置中的输入别名
     * @param principal 已认证的 Worker
     * @return 输入文件及摘要
     */
    @PostMapping("/{id}/script-input")
    public ResponseEntity<Result<Content>> scriptInput(@PathVariable String id,
        @RequestParam String leaseId,
        @RequestParam String name,
        Principal principal) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ResultUtils.success(scriptFiles.input(id,
                        WorkerLease.scope(principal.getName(), leaseId),
                        name)));
    }

    /**
     * 回传构建结果，上传的 SPK 交由平台校验。
     *
     * @param id 任务标识
     * @param leaseId 领取时返回的标识
     * @param failureStage 失败阶段，旧 Worker 可省略
     * @param phaseTrace 阶段时间线，旧 Worker 可省略
     * @param phaseEndMillis 从领取任务到最后阶段结束的毫秒数，可为空
     * @param actualImageId Docker 实际镜像 ID，旧 Worker 可省略
     * @param actualImagePlatform Docker 报告的平台，可为空
     * @param recipeSha256 配方摘要，旧 Worker 可省略
     * @param buildLog 受限大小的构建预览，可为空
     * @param archiveLog gzip 日志归档，可为空
     * @param file 成功时上传的 SPK，失败时省略
     * @param principal 已认证的节点账号
     * @return 已结束的任务
     * @throws Exception 产物校验或存储失败
     */
    // prettier-ignore
    @PostMapping("/{id}/finish")
    public Result<BuildTaskVo> finish(@PathVariable String id
            , @RequestParam String leaseId
            , @RequestParam(required = false) String recipeSha256
            , @RequestParam(required = false) String failureStage
            , @RequestParam(required = false) List<String> phaseTrace
            , @RequestParam(required = false) Long phaseEndMillis
            , @RequestParam(required = false) String actualImageId
            , @RequestParam(required = false) String actualImagePlatform
            , @RequestParam(required = false) MultipartFile buildLog
            , @RequestParam(required = false) MultipartFile archiveLog
            , @RequestParam(required = false) MultipartFile file
            , @RequestParam(defaultValue = "false") boolean scriptSucceeded
            , @RequestParam(required = false) MultipartFile valuesOutput
            , Principal principal) throws Exception {
        if (phaseEndMillis != null) {
            phaseTrace = new ArrayList<>(phaseTrace == null ? List.of() : phaseTrace);
            phaseTrace.add("attempt-end:" + phaseEndMillis);
        }
        BuildTaskVo task = BuildTaskVo.from(buildTaskService.finish(id, WorkerLease.scope(principal.getName(), leaseId), recipeSha256, failureStage, phaseTrace, actualImageId, actualImagePlatform, buildLog, archiveLog, file, scriptSucceeded, valuesOutput));
        logStream.publish(id, null, null, true);
        return ResultUtils.success(task);
    }
}
