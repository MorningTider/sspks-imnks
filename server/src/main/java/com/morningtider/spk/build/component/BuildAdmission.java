package com.morningtider.spk.build.component;

import com.morningtider.spk.build.component.BuildEnvironmentMonitor.Scheduling;
import com.morningtider.spk.build.dto.BuildCapacity;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Check;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Resources;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.State;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.entity.BuildReservationDo;
import com.morningtider.spk.build.entity.BuildReservationDo.Peak;
import com.morningtider.spk.build.entity.BuildReservationDo.Usage;
import com.morningtider.spk.build.entity.BuildTaskDo;
import com.morningtider.spk.build.mapper.BuildPipelineMapper;
import com.morningtider.spk.build.mapper.BuildReservationMapper;
import com.morningtider.spk.build.mapper.WorkerPoolMapper;
import com.morningtider.spk.build.support.WorkerLease;
import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.dto.RuntimePolicy;
import jakarta.annotation.Resource;
import java.time.Instant;
import java.util.List;
import java.util.function.IntFunction;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 在队列写事务内按宿主分摊额度。构建和镜像预热共用同一份账本。
 * 过期、被替换或已结束的租约不参与统计，服务重启无需重建内存计数器。
 */
@Component
public class BuildAdmission {

    /** 按页扫描，遇到首个可执行的任务即停止。 */
    public static final int PAGE_SIZE = 32;
    private static final long MIB = 1L << 20;
    private static final long GIB = 1L << 30;

    @Resource
    private BuildReservationMapper reservations;

    @Resource
    private WorkerPoolMapper pools;

    @Resource
    private BuildPipelineMapper pipelines;

    @Resource
    private BuildEnvironmentMonitor monitor;

    /** 避免 WAL 模式下先读策略再争抢写锁产生不可重试的旧快照。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockQueue() {
        reservations.acquireWriter();
    }

    /** 只有实际写入同一领取事务的决策才允许向 Worker 发出任务。 */
    public record Decision(BuildTaskDo task,
        BuildReservationDo budget,
        String worker,
        Scheduling status) {}

    /** 领取与扩容预估共用同一份单任务资源需求。 */
    record Demand(long memory, int cpu, long disk, String basis) {}

    /**
     * 按兼容队列的顺序尝试，允许轻任务越过当前资源不够的重任务。
     *
     * @param worker 已认证节点
     * @param settings 当前调度修订
     * @param tasks 按排队时间排列的兼容任务
     * @param now 领取事务时间
     * @return 可提交的决策，等待时为空
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Decision select(String worker,
        AutomationSettings settings,
        IntFunction<List<BuildTaskDo>> tasks,
        long now) {
        return choose(worker, settings, tasks, false, now);
    }

    /** 为独立的镜像准备任务申请一份轻量预算。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public Decision image(String worker,
        AutomationSettings settings,
        long now) {
        return choose(worker, settings, offset -> List.of(), true, now);
    }

    private Decision choose(String worker,
        AutomationSettings settings,
        IntFunction<List<BuildTaskDo>> tasks,
        boolean image,
        long now) {
        Check check = monitor.freshCheck(worker);
        Resources host = check == null ? null : check.resources();
        String hostId = host == null ? null : host.hostId();
        // 实例凭证属于签发它的主机。用实际计入预算的同一份采样核对，防止主机变更后错算额度。
        if (worker.matches("wi-[0-9a-f]{20}") &&
            (hostId == null ||
                check.state() != State.READY ||
                !pools.accepting(worker, hostId, now - 45000))) return null;
        Usage usage = reservations.usage(hostId, worker, now);
        String pause = pressure(settings,
            check,
            host,
            usage,
            settings.resourceScheduling());
        if (pause != null) {
            monitor.scheduling(worker,
                status(settings, usage, null, pause, false));
            return null;
        }
        Scheduling first = null;
        BuildCapacity capacity = monitor.capacity(worker);
        int offset = 0;
        List<BuildTaskDo> batch;
        do {
            batch = tasks.apply(offset);
            for (int i = 0; i < (image ? 1 : batch.size()); i++) {
                BuildTaskDo task = image ? null : batch.get(i);
                Demand demand = estimate(task, capacity, settings.runtime());
                String reason = cooldown(settings, task, hostId, now);
                if (reason == null && settings.resourceScheduling()) {
                    reason = insufficient(settings, check, host, usage, demand);
                }
                if (reason == null) {
                    BuildReservationDo budget = new BuildReservationDo(hostId,
                        demand.memory(),
                        demand.cpu(),
                        demand.disk());
                    return new Decision(task,
                        budget,
                        worker,
                        status(settings,
                            usage,
                            demand,
                            image ? "已领取镜像预热" : "已领取构建",
                            true));
                }
                if (first == null) first = status(settings,
                    usage,
                    demand,
                    reason,
                    false);
            }
            offset += batch.size();
        } while (batch.size() == PAGE_SIZE);
        monitor.scheduling(worker,
            first == null
                ? status(settings, usage, null, "等待匹配任务", false)
                : first);
        return null;
    }

    /** 执行前资源耗尽时，重新入队后先留出一个轮询窗口给其他宿主。 */
    String cooldown(AutomationSettings settings,
        BuildTaskDo task,
        String hostId,
        long now) {
        if (settings.resourceScheduling() &&
            task != null &&
            hostId != null &&
            hostId.equals(task.getResourcePressureHost()) &&
            Instant.parse(task.getQueuedAt()).toEpochMilli() > now - 30000L) {
            return "本机上次执行前资源不足，重新排队后 30 秒内优先由其他宿主领取";
        }
        return null;
    }

    private Scheduling status(AutomationSettings settings,
        Usage usage,
        Demand task,
        String reason,
        boolean accepted) {
        int added = accepted ? 1 : 0;
        return new Scheduling(reason,
            usage.sameHost() + added,
            settings.resourceScheduling() ? settings.maxBuildsPerHost() : 0,
            usage.running() + added,
            settings.maxConcurrentBuilds(),
            usage.memoryBytes() + (accepted ? task.memory() : 0),
            usage.cpuMillis() + (accepted ? task.cpu() : 0),
            task == null ? 0 : task.memory(),
            task == null ? 0 : task.cpu(),
            task == null ? "" : task.basis());
    }

    /** 只读检查实例、宿主和全局的领取条件。启动新进程时始终要求实测资源足够。 */
    String pressure(AutomationSettings settings,
        Check check,
        Resources host,
        Usage usage,
        boolean requireResources) {
        if (usage.owned() > 0) return "当前节点已有有效租约";
        if (usage.running() >= settings.maxConcurrentBuilds()) return "已达到全局并发上限";
        if (!requireResources) return null;
        if (usage.sameHost() >= settings.maxBuildsPerHost()) return "已达到本机并发上限";
        return resourcePressure(settings, check, host, usage);
    }

    /** 常驻进程启动也要验证采样和剩余资源，但不占用构建并发名额。 */
    String resourcePressure(AutomationSettings settings,
        Check check,
        Resources host,
        Usage usage) {
        if (check == null ||
            check.state() != State.READY ||
            host == null ||
            host.cpuCores() == null ||
            host.cpuPercent() == null ||
            host.availableBytes() == null ||
            host.memoryBytes() == null ||
            check.freeBytes() == null ||
            check.minimumFreeBytes() == null ||
            host.dockerCores() == null ||
            host.dockerMemoryBytes() == null ||
            host.dockerCpuPercent() == null ||
            host.dockerUsedBytes() == null) {
            return "等待有效的宿主和 Docker 资源采样";
        }
        if (usage.unknown() > 0) return "等待未上报宿主的旧租约结束";
        if (host.cpuPercent() >= settings.cpuPressurePercent()) return "宿主 CPU 繁忙，负载下降后自动恢复";
        if (host.dockerCpuPercent() >= settings.cpuPressurePercent()) return "Docker CPU 繁忙，负载下降后自动恢复";
        if (host.availableBytes() <= settings.memoryHeadroomMiB() * MIB) return "宿主可用内存已达保留线";
        if (host.dockerMemoryBytes() - host.dockerUsedBytes() <=
            settings.dockerHeadroomMiB() * MIB) return "Docker 可用内存已达保留线";
        return null;
    }

    /** 应用当前有效预留和最新实测占用，返回阻塞原因。 */
    String insufficient(AutomationSettings settings,
        Check check,
        Resources host,
        Usage usage,
        Demand demand) {
        long cpu = Math.min(host.cpuCores(), host.dockerCores()) * 1000L;
        if (usage.cpuMillis() + demand.cpu() > cpu) return "等待释放 CPU 预留";
        // 实时余量已扣掉本机容器消耗。只有同一活动租约刚刚上报的实测部分可抵扣，且不超过本次观测。
        long consumed = Math.min(usage.measured(), host.dockerUsedBytes());
        long memory = usage.memoryBytes() - consumed + demand.memory();
        if (host.dockerMemoryBytes() -
                host.dockerUsedBytes() -
                settings.dockerHeadroomMiB() * MIB <
            memory) return "Docker 内存不足以容纳预留和新任务";
        // macOS 的 Docker 虚拟机可能早已驻留。独占时只另计宿主侧的工作空间开销，
        // 第二个任务仍须满足完整的双重余量。Docker 侧始终按完整预算检查。
        long hostDemand =
            "macos".equals(host.os()) && usage.sameHost() == 0
                ? Math.min(memory, 2 * GIB)
                : memory;
        if (host.availableBytes() - settings.memoryHeadroomMiB() * MIB <
            hostDemand) return "宿主内存不足以容纳预留和新任务";
        if (check.freeBytes() - check.minimumFreeBytes() <
            usage.diskBytes() + demand.disk()) return "等待释放工作区磁盘空间";
        return null;
    }

    /** 与独立预热的领取约定一致，空任务代表镜像预热。 */
    Demand estimate(BuildTaskDo task,
        BuildCapacity capacity,
        RuntimePolicy policy) {
        if (task == null) return new Demand(512 * MIB, 500, GIB, "镜像预热");
        List<BuildPipelineStageDto> stages =
            task.getPipelineRevisionId() == null
                ? List.of()
                : pipelines.findTaskStages(task.getId());
        long memory = stages.isEmpty() ? GIB : 0;
        int cpu = stages.isEmpty() ? 1000 : 0;
        boolean buildkit = false;
        for (BuildPipelineStageDto step : stages) {
            long stepBytes =
                step.memoryMiB() == null ? GIB : step.memoryMiB() * MIB;
            int stepCpu =
                step.cpuPercent() == null ? 1000 : step.cpuPercent() * 10;
            if ("buildkit-shell".equals(step.executor())) {
                buildkit = true;
                int limit =
                    policy.builderGiB() != null
                        ? policy.builderGiB()
                        : capacity.builderLimit() < 1
                          ? 2
                          : capacity.builderLimit();
                int clientLimit =
                    policy.clientGiB() != null
                        ? policy.clientGiB()
                        : Math.max(1, capacity.clientLimit());
                if (step.memoryMiB() == null) stepBytes = Math.max(GIB,
                    (clientLimit * GIB) / 3);
                // 额度为容器硬上限。冷启动按半额估算 builder，至少 1 GiB，另计客户端。
                stepBytes += Math.max(GIB, (limit * GIB) / 2);
                stepCpu +=
                    policy.builderCpus() == null
                        ? 2000
                        : policy.builderCpus() * 1000;
            }
            memory = Math.max(memory, stepBytes);
            cpu = Math.max(cpu, stepCpu);
        }
        String basis = buildkit
            ? "BuildKit 构建器与客户端"
            : stages.isEmpty()
              ? "普通任务默认额度"
              : "流水线步骤最大额度";
        Peak peak = reservations.peak(task);
        if (peak != null &&
            (peak.memoryBytes() != null || peak.cpuMillis() != null)) {
            if (peak.memoryBytes() != null) memory = Math.max(memory,
                peak.memoryBytes() + peak.memoryBytes() / 5);
            if (peak.cpuMillis() != null) cpu = Math.max(cpu, peak.cpuMillis());
            basis += "及近期实测峰值";
        }
        return new Demand(memory, cpu, buildkit ? 2 * GIB : 512 * MIB, basis);
    }

    /**
     * 将预留与实际发出的租约一起提交，回滚时不向监控页报告成功。
     *
     * @param decision 已批准的调度决策
     * @param lease 当前内部租约
     * @param imageId 镜像任务标识，普通构建为空
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reserve(Decision decision, String lease, String imageId) {
        String attempt = WorkerLease.token(lease);
        if (decision.worker().matches("wi-[0-9a-f]{20}")) {
            pools.claimed(decision.worker(), System.currentTimeMillis());
            if (imageId == null) pools.queueTime(decision.worker(), attempt);
        }
        if (imageId == null) reservations.reserve(attempt, decision.budget());
        else reservations.reserveImage(imageId, attempt, decision.budget());
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    monitor.scheduling(decision.worker(), decision.status());
                }
            });
    }

    /** 在续租成功后按精确租约和主机更新采样峰值，迟到的旧心跳不能污染下一次尝试。 */
    public void sample(String taskId, String leaseId, Resources resources) {
        if (resources.taskMemoryBytes() == null &&
            resources.taskCpuMillis() == null) return;
        reservations.sample(taskId,
            leaseId,
            resources.hostId(),
            resources.taskMemoryBytes(),
            resources.taskCpuMillis(),
            System.currentTimeMillis());
    }
}
