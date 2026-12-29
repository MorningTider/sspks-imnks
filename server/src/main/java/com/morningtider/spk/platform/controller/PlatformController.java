package com.morningtider.spk.platform.controller;

import com.morningtider.spk.ai.component.AiRecipePricing;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.build.component.BuildDependencyMirrorClient;
import com.morningtider.spk.build.dto.BuildDependencyArchiveDto.Mirror;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.platform.component.DeploymentProxies;
import com.morningtider.spk.platform.component.NetworkRoutes;
import com.morningtider.spk.platform.component.NetworkRoutes.Check;
import com.morningtider.spk.platform.component.NetworkRoutes.Test;
import com.morningtider.spk.platform.component.PlatformSchedules;
import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.dto.GitFetchSettings;
import com.morningtider.spk.platform.dto.OperationalWarning;
import com.morningtider.spk.platform.dto.OperationsPolicy;
import com.morningtider.spk.platform.dto.PlatformSettingsDto;
import com.morningtider.spk.platform.dto.PolicyRevision;
import com.morningtider.spk.platform.dto.RuntimePolicy;
import com.morningtider.spk.platform.dto.ServicePolicy;
import com.morningtider.spk.platform.service.DependencyMirrorService;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.platform.vo.MirrorRequest;
import com.morningtider.spk.platform.vo.PlatformHealthVo;
import com.morningtider.spk.platform.vo.PlatformSettingsVo;
import com.morningtider.spk.upstream.component.UpstreamWorkflowHttp;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台健康状态与管理员部署设置接口。
 */
@RestController
@RequestMapping("/api")
public class PlatformController {

    @Resource
    private PlatformSettingsService platformSettingsService;

    @Resource
    private BuildDependencyMirrorClient mirrors;

    @Resource
    private DependencyMirrorService registered;

    @Resource
    private DeploymentProxies proxies;

    @Resource
    private NetworkRoutes routes;

    @Resource
    private AiRecipePricing pricing;

    @Resource
    private PlatformSchedules timers;

    @Resource
    private UpstreamWorkflowHttp http;

    /** 仅返回授权标识、非敏感计费基线和实际触发状态。 */
    public record ServiceInfo(List<ServicePolicy.Rate> rates,
        List<AiRecipePricing.DailyBudget> budgets,
        Set<String> proxies,
        Set<String> imageMirrors,
        List<Check> networkChecks,
        List<UpstreamWorkflowHttp.Connection> connections,
        List<PlatformSchedules.TriggerStatus> schedules) {}

    /** 查询可选服务配置。 */
    @GetMapping("/admin/platform/settings/services")
    public Result<ServiceInfo> services() {
        return ResultUtils.success(new ServiceInfo(pricing.baselineRates(),
                pricing.baselineBudgets(),
                proxies.names(),
                proxies.mirrors().keySet(),
                routes.recent(),
                http.declared(),
                timers.status()));
    }

    /** 测试所选业务及出口，不保存策略，不接收请求地址或凭证。 */
    @PostMapping("/admin/platform/settings/network/probe")
    public Result<Check> probeNetwork(@Valid @RequestBody Test test) {
        if (test.kind() == NetworkRoutes.Kind.toolchain &&
            !platformSettingsService.operations().toolchainPublicEnabled()) throw new BuildException(BuildErrorCode.TOOLCHAIN_UNAVAILABLE);
        return ResultUtils.success(routes.probe(test));
    }

    /** 测试部署授权的流水线连接。 */
    @PostMapping("/admin/platform/settings/http/{id}/probe")
    public Result<Integer> probe(@PathVariable String id) {
        return ResultUtils.success(http.probe(id));
    }

    /** 管理员登记锁文件镜像，令牌永远不回显。 */
    @PutMapping("/admin/platform/settings/mirrors")
    public Result<Void> saveMirror(@Valid @RequestBody MirrorRequest request,
        Principal principal) {
        if (platformSettingsService
                .automation()
                .services()
                .usesDependencyProxy()) throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_FORBIDDEN);
        mirrors.validateMirror(request.origin());
        registered.write(request, principal.getName());
        return ResultUtils.success();
    }

    /** 已经被使用的目标需要先移除策略引用。 */
    @PostMapping("/admin/platform/settings/mirrors/remove")
    public Result<Void> removeMirror(@Valid @RequestBody MirrorRequest request) {
        registered.remove(request);
        return ResultUtils.success();
    }

    /** 探测已登记目标，返回根路径的实际响应状态。 */
    @PostMapping("/admin/platform/settings/mirrors/probe")
    public Result<Integer> probeMirror(@Valid @RequestBody MirrorRequest request) {
        return ResultUtils.success(mirrors.snapshot().probe(request.origin()));
    }

    /** 脱敏的管理员登记记录。 */
    public record Registration(String origin,
        String version,
        boolean authenticated) {}

    @Value("${SPK_BUILD_TIMEOUT_SECONDS:900}")
    private int buildLimit;

    /** 回看提交人和修订保存时间。 */
    @GetMapping("/admin/platform/settings/automation/revisions")
    public Result<List<PolicyRevision>> revisions() {
        return ResultUtils.success(platformSettingsService.revisions());
    }

    /** 用于回看并恢复旧策略。 */
    @GetMapping("/admin/platform/settings/automation/{revision}")
    public Result<AutomationSettings> history(@PathVariable long revision) {
        return ResultUtils.success(platformSettingsService.history(revision));
    }

    /** 展示生效的部署边界。 */
    @GetMapping("/admin/platform/settings/limits")
    public Result<Limits> limits() {
        boolean selectedProxy = platformSettingsService
            .automation()
            .services()
            .usesDependencyProxy();
        return ResultUtils.success(new Limits(buildLimit,
                RuntimePolicy.PUBLIC_ORIGINS,
                mirrors.mirrors(),
                selectedProxy || mirrors.usesProxy(),
                !selectedProxy && mirrors.acceptsPublicMirrors(),
                registered.canEncrypt(),
                registered
                    .bindings()
                    .stream()
                    .map(item ->
                        new Registration(item.origin(),
                            item.version(),
                            item.ciphertext() != null))
                    .toList(),
                platformSettingsService.operationLimits()));
    }

    /** 只提供脱敏的镜像绑定。 */
    public record Limits(int buildSeconds,
        Set<String> registries,
        List<Mirror> mirrors,
        boolean proxy,
        boolean allowManaged,
        boolean canEncrypt,
        List<Registration> managed,
        OperationsPolicy operations) {}

    /**
     * 读取静态校验默认值和根据设备快照推断的构建架构。
     *
     * @return 静态校验配置与可选的架构建议
     */
    @GetMapping("/admin/platform/settings/target")
    public Result<Target> target() {
        List<DsmTarget.Profile> profiles =
            platformSettingsService.targetProfiles();
        String model = profiles.isEmpty()
            ? "暂无有效机型"
            : profiles.size() == 1
              ? profiles.getFirst().model()
              : "多个设备目标";
        return ResultUtils.success(new Target(model,
                platformSettingsService.acceptanceFirmware(),
                platformSettingsService.targetArchitecture(),
                profiles,
                DsmTarget.LEGACY_MODEL,
                DsmTarget.DEFAULT));
    }

    /** firmware 是平台设置值，profiles 分别记录有效设备清单中的实际固件。 */
    public record Target(String model,
        String firmware,
        String architecture,
        List<DsmTarget.Profile> profiles,
        String legacyModel,
        DsmTarget legacyTarget) {}

    /** 当前仍需处理的异常。 */
    @GetMapping("/admin/platform/settings/warnings")
    public Result<List<OperationalWarning>> warnings() {
        return ResultUtils.success(platformSettingsService.warnings());
    }

    /** 查看队列、重试、发布保护和环境配置。 */
    @GetMapping("/admin/platform/settings/automation")
    public Result<AutomationSettings> automation() {
        return ResultUtils.success(platformSettingsService.automation());
    }

    /** 读取部署锁定的套件标识。 */
    @GetMapping("/admin/platform/settings/locked-packages")
    public Result<Set<String>> lockedPackages() {
        return ResultUtils.success(platformSettingsService.lockedPackages());
    }

    /** 保存自动化策略，保留部署层保护。 */
    @Transactional
    @PutMapping("/admin/platform/settings/automation")
    public Result<Void> saveAutomation(@Valid @RequestBody AutomationSettings settings,
        Principal principal) {
        if (settings.runtime().buildSeconds() != null &&
            settings.runtime().buildSeconds() > buildLimit) {
            throw new BuildException(BuildErrorCode.BUILD_POLICY_LIMIT);
        }
        proxies.resolve(settings.services().gitProxy(), null);
        proxies.resolve(settings.services().githubProxy(), null);
        if (!Objects.equals(settings.services().toolchainProxy(),
                platformSettingsService.automation().services().toolchainProxy())) {
            routes.validateToolchain(settings.services().toolchainProxy());
        }
        if (settings.services().imageMirror() != null) proxies.mirror(settings.services().imageMirror());
        proxies.resolve(settings.services().dependencyProxy(), null);
        proxies.resolve(settings.services().externalProxy(), null);
        if (settings.services().usesDependencyProxy() &&
            !registered.bindings().isEmpty()) throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_FORBIDDEN);
        mirrors.validateRoutes(settings.runtime());
        platformSettingsService.saveAutomation(settings, principal.getName());
        return ResultUtils.success();
    }

    /** 读取源码拉取策略。 */
    @GetMapping("/admin/platform/settings/git-fetch")
    public Result<GitFetchSettings> gitFetch() {
        return ResultUtils.success(platformSettingsService.gitFetch());
    }

    /** 更新 Worker 下次领取任务时使用的策略。 */
    @PutMapping("/admin/platform/settings/git-fetch")
    public Result<Void> saveGitFetch(@Valid @RequestBody GitFetchSettings settings) {
        platformSettingsService.saveGitFetch(settings);
        return ResultUtils.success();
    }

    @Value("${SPK_TARGET_DSM:UNCONFIRMED}")
    private String targetDsm;

    /**
     * 获取管理员可见的当前部署设置。
     *
     * @return 生效的公开源地址、存储目录和上传限制
     */
    @GetMapping("/admin/platform/settings")
    public Result<PlatformSettingsVo> settings() {
        PlatformSettingsDto settings = platformSettingsService.settings();
        return ResultUtils.success(new PlatformSettingsVo(settings.publicBaseUrl(),
                settings.storageDirectory(),
                settings.maxFileBytes(),
                settings.maxRequestBytes(),
                settings.archiveRecoveryDays()));
    }

    /**
     * 查询平台健康状态。
     *
     * @return 服务状态、适用平台及 DSM 验证状态。公开接口不提供已登记设备信息
     */
    @GetMapping("/health")
    public Result<PlatformHealthVo> health() {
        return ResultUtils.success(new PlatformHealthVo("UP", "DSM", targetDsm));
    }
}
