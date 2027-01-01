package com.morningtider.spk.build.component;

import com.morningtider.spk.build.component.BuildAdmission.Demand;
import com.morningtider.spk.build.dto.BuildCapacity;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Check;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.WorkerPoolDto.Report;
import com.morningtider.spk.build.entity.BuildImageDo;
import com.morningtider.spk.build.entity.BuildReservationDo.Usage;
import com.morningtider.spk.build.entity.BuildTaskDo;
import com.morningtider.spk.build.entity.WorkerPoolDo.Instance;
import com.morningtider.spk.build.mapper.BuildImageMapper;
import com.morningtider.spk.build.mapper.BuildReservationMapper;
import com.morningtider.spk.build.mapper.BuildTaskMapper;
import com.morningtider.spk.build.service.BuildImageService;
import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.Resource;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 以管理器本次上报的真实能力预估新增实例能否领取任务。
 * 不注册虚拟执行账号，不改变任务状态，实际领取时仍在写事务内重新核验。
 */
@Component
public class WorkerPoolDemand {

    /**
     * 跨池短期排除用的任务键和调度说明。
     *
     * @param taskKey 预估可处理的任务键，不需扩容时为空
     * @param reason 调度说明
     */
    public record Forecast(String taskKey, String reason) {}

    @Resource
    private BuildAdmission admission;

    @Resource
    private BuildReservationMapper reservations;

    @Resource
    private BuildTaskMapper tasks;

    @Resource
    private BuildImageMapper preparations;

    @Resource
    private BuildImageService imageService;

    @Resource
    private PlatformSettingsService policies;

    @Value("${SPK_BUILD_TIMEOUT_SECONDS:900}")
    private int buildSeconds;

    /**
     * 以数据库的有效构建、取消中和镜像预热租约判断成员是否仍有任务。
     *
     * @param worker 工作节点账号
     * @param now 当前 Unix 毫秒
     * @return 有有效租约时为真
     */
    public boolean busy(String worker, long now) {
        return reservations.usage(null, worker, now).owned() > 0;
    }

    /**
     * 核验常驻进程的启动条件，空进程不占用构建并发名额或新增任务预算。
     *
     * @param hostId 宿主标识摘要
     * @param check 管理器最新预检及资源采样
     * @param now 当前 Unix 毫秒
     * @return 阻塞原因，可启动时为空
     */
    @Transactional(readOnly = true)
    public String capacityBlock(String hostId, Check check, long now) {
        if (!matches(hostId, check)) return "等待当前宿主的有效资源采样";
        AutomationSettings settings = policies.automation();
        Usage usage = reservations.usage(hostId, null, now);
        String pause = admission.resourcePressure(settings,
            check,
            check.resources(),
            usage);
        if (pause != null) return pause;
        return admission.insufficient(settings,
            check,
            check.resources(),
            usage,
            new Demand(0, 0, 0, "空闲进程"));
    }

    private boolean matches(String hostId, Check check) {
        return (hostId != null &&
            check != null &&
            check.resources() != null &&
            hostId.equals(check.resources().hostId()));
    }

    /**
     * 失败退避身份保留其物理名额，但不代表可以接单的空闲容量。
     * 未启用资源调度的主机仍然禁止多实例自动扩容。
     *
     * @param members 包含排空和恢复中成员的当前主机清单
     * @return 按当前策略可纳入扩容预测的身份
     */
    public List<String> available(List<Instance> members) {
        boolean multiple = policies.automation().resourceScheduling();
        return members
            .stream()
            .filter(i ->
                    !i.retiring() &&
                    (!multiple || i.pid() != null || i.retryAt() == 0))
            .map(Instance::name)
            .toList();
    }

    /**
     * 在同一个调度快照中寻找首个可由新增成员执行的任务。
     *
     * @param active 当前启用的同池成员，允许从零启动
     * @param hostId 宿主标识摘要
     * @param excluded 已分配给其他实例池的任务键
     * @param now 当前 Unix 毫秒
     * @param check 管理器最新预检及资源采样
     * @param capacity 同机新成员的运行额度与目标架构
     * @param schema 管理器声明的流水线协议版本
     * @param offlineImages 是否支持离线镜像
     * @param pythonWheels 是否支持准备 BuildKit 的离线 wheel 输入
     * @return 扩容依据或等待原因
     */
    @Transactional(readOnly = true)
    public Forecast forecast(List<String> active,
        String hostId,
        Set<String> excluded,
        long now,
        Check check,
        BuildCapacity capacity,
        int schema,
        boolean offlineImages,
        boolean pythonWheels) {
        AutomationSettings settings = policies.automation();
        if (!active.isEmpty() && !settings.resourceScheduling()) return new Forecast(null, "多实例自动扩容需要开启资源调度");
        if (!matches(hostId, check) || capacity == null) return new Forecast(null,
            "等待当前宿主的有效资源采样");
        for (String worker : active) {
            if (!busy(worker, now)) return new Forecast(null,
                "已有空闲或正在启动的实例");
        }
        // 空账号仅汇总预留，模拟尚未领单的新成员，已有成员的占用仍计入单机和全局。
        Usage usage = reservations.usage(hostId, null, now);
        if (usage.sameHost() < active.size()) return new Forecast(null,
            "等待同一宿主的有效租约");
        String pause = admission.pressure(settings,
            check,
            check.resources(),
            usage,
            true);
        if (pause != null) return new Forecast(null, pause);
        // 尚未领单的新进程也暂占一个启动名额，避免多个宿主同时争用最后一个构建槽位。
        if (usage.running() + excluded.size() >= settings.maxConcurrentBuilds()) {
            return new Forecast(null, "剩余全局名额已由正在启动的实例预订");
        }

        // 镜像预热只有一个全局槽位。其他池已为预热启动成员时仍可匹配普通构建。
        String reason = null;
        String platform = capacity.targetPlatform();
        if (excluded.stream().noneMatch(key -> key.startsWith("image:"))) {
            BuildImageDo pending = preparations.peek(offlineImages,
                platform,
                now);
            if (pending != null && imageService.allowed(pending.getImage())) {
                reason = admission.insufficient(settings,
                    check,
                    check.resources(),
                    usage,
                    admission.estimate(null, capacity, settings.runtime()));
                if (reason == null) return new Forecast("image:" + pending.getId(),
                    "有可执行的镜像预热任务");
                // 关闭资源调度时执行端会先领取镜像，不能使用后面的轻任务作为启动依据。
                if (!settings.resourceScheduling()) return new Forecast(null,
                    reason);
            }
        }
        if (!capacity.supports(settings.runtime(), buildSeconds)) return new Forecast(null, "构建协议或资源额度不匹配");
        long cutoff =
            now - Duration.ofMinutes(settings.queueMinutes()).toMillis();
        boolean wheelSupport =
            pythonWheels &&
            settings
                .operations()
                .effective(policies.operationLimits())
                .toolchainPublicEnabled();
        for (int offset = 0; ; offset += BuildAdmission.PAGE_SIZE) {
            List<BuildTaskDo> batch = candidates(schema,
                platform,
                offset,
                wheelSupport);
            for (BuildTaskDo task : batch) {
                String key = "build:" + task.getId();
                if (excluded.contains(key) ||
                    Instant.parse(task.getQueuedAt()).toEpochMilli() <= cutoff) continue;
                String block = admission.cooldown(settings,
                    task,
                    check.resources().hostId(),
                    now);
                if (block == null) block = admission.insufficient(settings,
                    check,
                    check.resources(),
                    usage,
                    admission.estimate(task, capacity, settings.runtime()));
                if (block == null) return new Forecast(key,
                    "有可执行的排队构建");
                if (!settings.resourceScheduling()) return new Forecast(null,
                    block);
                if (reason == null) reason = block;
            }
            if (batch.size() < BuildAdmission.PAGE_SIZE) break;
        }
        return new Forecast(null,
            reason == null ? "暂无需要扩容的匹配任务" : reason);
    }

    /**
     * 手动调低常驻数时，为匹配本机协议和架构的待领任务保留空闲实例。
     *
     * @param report 管理器最近一次上报的执行能力
     * @param now 当前 Unix 毫秒
     * @return 存在候选构建或镜像预热时为真
     */
    public boolean hasPendingWork(Report report, long now) {
        String platform = report.capacity().targetPlatform();
        return (preparations.peek(report.offlineImages(), platform, now) != null ||
            !candidates(report.schema(),
                platform,
                0,
                report.pythonWheels() &&
                    policies.operations().toolchainPublicEnabled()).isEmpty());
    }

    private List<BuildTaskDo> candidates(int schema,
        String platform,
        int offset,
        boolean pythonWheels) {
        // 与 HTTP Worker 领取协议一致。基础执行器支持 HTTPS Git，但不支持流水线和脚本。
        boolean pipeline = schema > 0;
        return tasks.selectCandidates(pipeline,
            pipeline,
            schema,
            pipeline,
            true,
            pipeline,
            pipeline,
            pipeline,
            pipeline,
            platform,
            true,
            pythonWheels && schema >= BuildPipelineDto.BUILDKIT_TOOLS,
            Set.of(),
            BuildAdmission.PAGE_SIZE,
            offset);
    }
}
