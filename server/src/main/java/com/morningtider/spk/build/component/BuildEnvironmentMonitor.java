package com.morningtider.spk.build.component;

import com.morningtider.spk.build.dto.BuildCapacity;
import com.morningtider.spk.build.dto.BuildEnvironmentDto;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Check;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.DockerStatus;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.DockerUsage;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import java.time.Duration;
import java.time.Instant;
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

    private final Map<String, Worker> workers = new ConcurrentHashMap<>();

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
        Long checkedAt) {}

    private final Map<String, Observation> checks = new ConcurrentHashMap<>();

    /** 只在领取和有效心跳后更新活动状态。 */
    public void observe(String name,
        int schema,
        BuildCapacity capacity,
        String activity,
        String taskId) {
        Observation observed = checks.get(name);
        workers.put(name,
            new Worker(name,
                schema,
                capacity.executionVersion(),
                capacity.buildLimit(),
                capacity.clientLimit(),
                capacity.builderLimit(),
                System.currentTimeMillis(),
                activity,
                taskId,
                capacity.snapshotter(),
                capacity.controlledNetwork(),
                capacity.hostArchitecture(),
                capacity.targetPlatform(),
                observed == null ? null : observed.check(),
                observed == null ? null : observed.checkedAt().toEpochMilli()));
    }

    /** 确认任务续租后刷新该节点。 */
    public void active(String name, String id) {
        workers.computeIfPresent(name, (key, last) ->
            new Worker(key,
                last.schema(),
                last.executionVersion(),
                last.buildSeconds(),
                last.clientGiB(),
                last.builderGiB(),
                System.currentTimeMillis(),
                "正在执行",
                id,
                last.snapshotter(),
                last.controlledNetwork(),
                last.hostArchitecture(),
                last.targetPlatform(),
                last.check(),
                last.checkedAt()));
    }

    /** 返回当前进程见过的节点，过期记录由页面单独标明。 */
    public List<Worker> workers() {
        return workers
            .values()
            .stream()
            .sorted(java.util.Comparator.comparing(Worker::name))
            .toList();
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
        Observation value = checks.compute(name, (key, previous) -> {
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
        Worker previous = workers.get(name);
        if (previous == null || check.state() != BuildEnvironmentDto.State.READY) {
            observe(name,
                previous == null ? 0 : previous.schema(),
                previous == null
                    ? BuildCapacity.LEGACY
                    : new BuildCapacity(previous.executionVersion(),
                          previous.buildSeconds(),
                          previous.clientGiB(),
                          previous.builderGiB(),
                          previous.snapshotter(),
                          previous.controlledNetwork(),
                          previous.hostArchitecture(),
                          previous.targetPlatform()),
                check.state() == BuildEnvironmentDto.State.READY
                    ? "预检通过"
                    : "预检阻塞",
                null);
        }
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
        Observation observation = checks.get(name);
        return observation == null ? null : observation.docker();
    }

    /** 最近一次 Docker 采集及平台收到时的时间戳。 */
    public record DockerObservation(DockerUsage usage, Long checkedAt) {}

    private record Observation(Check check,
        Instant checkedAt,
        DockerObservation docker) {}
}
