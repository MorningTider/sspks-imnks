package com.morningtider.spk.build.component;

import com.morningtider.spk.build.dto.BuildCapacity;
import com.morningtider.spk.build.dto.BuildEnvironmentDto;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Check;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.DockerStatus;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.DockerUsage;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Resources;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.support.WorkerLease;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 保存当前平台进程收到的最后一次构建预检，不据此更改任务状态。
 */
@Component
public class BuildEnvironmentMonitor {

    private static final Duration FRESHNESS = Duration.ofSeconds(90);

    private final Map<String, Activity> activities = new ConcurrentHashMap<>();
    private final Map<String, Scheduling> decisions = new ConcurrentHashMap<>();

    /**
     * 领取时使用的并发计数、主机预留、当前任务额度及其依据。
     */
    public record Scheduling(String reason,
        int hostRunning,
        int hostLimit,
        int globalRunning,
        int globalLimit,
        long reservedMemoryBytes,
        int reservedCpuMillis,
        long taskMemoryBytes,
        int taskCpuMillis,
        String basis) {}

    private record Activity(int schema,
        BuildCapacity capacity,
        long lastSeen,
        String activity,
        String taskId) {}

    /** 已认证的工作节点，不包括任何令牌或工作区路径。 */
    public record Worker(String name,
        int schema,
        int executionVersion,
        int buildSeconds,
        int clientGiB,
        int builderGiB,
        long lastSeen,
        String activity,
        String taskId,
        String snapshotter,
        boolean controlledNetwork,
        String hostArchitecture,
        String targetPlatform,
        Check check,
        Long checkedAt,
        Scheduling scheduling) {}

    private final Map<String, Observation> checks = new ConcurrentHashMap<>();

    /**
     * 调度器使用租约账号，本机监控保留既有显示名称。HTTP 模式允许同名远程账号。
     */
    private String monitorName(String name) {
        return localBuild && WorkerLease.LOCAL_ACCOUNT.equals(name)
            ? "local"
            : name;
    }

    /** 按领取时使用的账号读取本次声明的资源上限。 */
    public BuildCapacity capacity(String name) {
        Activity current = activities.get(monitorName(name));
        return current == null ? BuildCapacity.LEGACY : current.capacity();
    }

    /**
     * 读取最近九十秒内的环境与资源数据。
     *
     * @param name 已认证 Worker 账号
     * @return 最近采样，缺失或过期时返回 null
     */
    public Check freshCheck(String name) {
        return freshCheck(name, Instant.now());
    }

    Check freshCheck(String name, Instant now) {
        Observation value = checks.get(monitorName(name));
        return value == null || value.checkedAt().plus(FRESHNESS).isBefore(now)
            ? null
            : value.check();
    }

    /**
     * 保存节点最近一次领取决策。后续心跳和预检不覆盖判断依据。
     *
     * @param name 已认证 Worker 账号
     * @param scheduling 最近调度结论
     */
    public void scheduling(String name, Scheduling scheduling) {
        decisions.put(monitorName(name), scheduling);
    }

    /** 只在领取和有效心跳后更新活动状态。 */
    public void observe(String name,
        int schema,
        BuildCapacity capacity,
        String activity,
        String taskId) {
        activities.put(monitorName(name),
            new Activity(schema,
                capacity,
                System.currentTimeMillis(),
                activity,
                taskId));
    }

    /** 确认任务续租后刷新该节点。 */
    public void active(String name, String id) {
        active(name, id, null);
    }

    /**
     * 接收有效租约的实时样本。未携带新样本的心跳只更新在线状态。
     *
     * @param name 认证账号
     * @param id 构建任务
     * @param resources 任务运行期间采集的资源
     */
    public void active(String name, String id, Resources resources) {
        String key = monitorName(name);
        if (resources != null) {
            if (!resources.valid()) throw new BuildException(BuildErrorCode.BUILD_ENVIRONMENT_REPORT_INVALID);
            Observation measured = checks.compute(key, (ignored, previous) -> {
                Check prior =
                    previous == null
                        ? new Check(BuildEnvironmentDto.State.NO_RESPONSE,
                              null,
                              null,
                              null,
                              null)
                        : previous.check();
                if (prior.resources() != null &&
                    !prior.resources().hostId().equals(resources.hostId())) {
                    throw new BuildException(BuildErrorCode.BUILD_ENVIRONMENT_REPORT_INVALID);
                }
                return new Observation(prior.withResources(resources),
                    Instant.now(),
                    previous == null ? null : previous.docker());
            });
            last.set(measured);
        }
        activities.compute(key, (ignored, previous) ->
            new Activity(previous == null ? 0 : previous.schema(),
                previous == null ? BuildCapacity.LEGACY : previous.capacity(),
                System.currentTimeMillis(),
                "正在执行",
                id));
    }

    /** 移除已销毁的执行身份，避免将残留心跳计为在线实例。 */
    public void forget(String name) {
        activities.remove(name);
        checks.remove(name);
        decisions.remove(name);
    }

    /** 返回当前进程见过的节点，过期记录由页面单独标明。 */
    public List<Worker> workers() {
        return activities
            .entrySet()
            .stream()
            .map(entry -> worker(entry.getKey(), entry.getValue()))
            .sorted(Comparator.comparing(Worker::name))
            .toList();
    }

    private Worker worker(String name, Activity activity) {
        Observation observed = checks.get(name);
        BuildCapacity capacity = activity.capacity();
        return new Worker(name,
            activity.schema(),
            capacity.executionVersion(),
            capacity.buildLimit(),
            capacity.clientLimit(),
            capacity.builderLimit(),
            activity.lastSeen(),
            activity.activity(),
            activity.taskId(),
            capacity.snapshotter(),
            capacity.controlledNetwork(),
            capacity.hostArchitecture(),
            capacity.targetPlatform(),
            observed == null ? null : observed.check(),
            observed == null ? null : observed.checkedAt().toEpochMilli(),
            decisions.get(name));
    }

    private final AtomicReference<Observation> last = new AtomicReference<>();

    @Value("${platform.local-build.enabled:false}")
    private boolean localBuild;

    /**
     * 记录执行端真实完成的预检，时间由平台生成。
     *
     * @param name 节点标识
     * @param check 预检结果
     */
    public void report(String name, Check check) {
        if (check == null || !check.valid()) {
            throw new BuildException(BuildErrorCode.BUILD_ENVIRONMENT_REPORT_INVALID);
        }
        Observation value = checks.compute(monitorName(name),
            (key, previous) -> {
                Instant now = Instant.now();
                DockerUsage usage = check.docker();
                DockerObservation docker = null;
                if (usage != null && usage.status() == DockerStatus.DEFERRED) {
                    docker =
                        previous != null && previous.docker() != null
                            ? previous.docker()
                            : new DockerObservation(usage, null);
                } else if (usage != null) {
                    docker = new DockerObservation(usage, now.toEpochMilli());
                }
                return new Observation(check, now, docker);
            });
        last.set(value);
        activities.compute(monitorName(name), (key, previous) ->
            new Activity(previous == null ? 0 : previous.schema(),
                previous == null ? BuildCapacity.LEGACY : previous.capacity(),
                value.checkedAt().toEpochMilli(),
                check.state() == BuildEnvironmentDto.State.READY
                    ? "预检通过"
                    : "预检阻塞",
                null));
    }

    /**
     * 读取最近一次预检。没有报告或报告过旧时交给管理台说明。
     *
     * @return 最近的观测状态
     */
    public BuildEnvironmentDto status() {
        String executor = localBuild ? "JAVA_LOCAL" : "HTTP_WORKER";
        Observation observation = last.get();
        if (observation == null) {
            return new BuildEnvironmentDto(executor, null, null, false);
        }
        return new BuildEnvironmentDto(executor,
            observation.check(),
            observation.checkedAt().toEpochMilli(),
            observation.checkedAt().plus(FRESHNESS).isBefore(Instant.now()));
    }

    /**
     * 查询最近一次真正的 Docker 采集，跳过的轮次不更新观测时间。
     *
     * @param name 已认证的构建节点账号
     * @return 采集结果，关闭或旧版节点为 null，等待下次采集时无时间戳
     */
    public DockerObservation docker(String name) {
        Observation observation = checks.get(monitorName(name));
        return observation == null ? null : observation.docker();
    }

    /** 最近一次 Docker 采集及平台收到时的时间戳。 */
    public record DockerObservation(DockerUsage usage, Long checkedAt) {}

    private record Observation(Check check,
        Instant checkedAt,
        DockerObservation docker) {}
}
