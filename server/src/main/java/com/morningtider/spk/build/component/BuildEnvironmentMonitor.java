package com.morningtider.spk.build.component;

import com.morningtider.spk.build.dto.BuildEnvironmentDto;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Check;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 保存当前平台进程收到的最后一次构建预检，不据此更改任务状态。
 */
@Component
public class BuildEnvironmentMonitor {

    private static final Duration FRESHNESS = Duration.ofSeconds(90);

    private final AtomicReference<Observation> last = new AtomicReference<>();

    @Value("${platform.local-build.enabled:false}")
    private boolean localBuild;

    /**
     * 记录执行端真实完成的预检，时间由平台生成。
     *
     * @param check 预检结果
     */
    public void report(Check check) {
        if (check == null || !check.valid()) {
            throw new BuildException(BuildErrorCode.BUILD_ENVIRONMENT_REPORT_INVALID);
        }
        last.set(new Observation(check, Instant.now()));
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

    private record Observation(Check check, Instant checkedAt) {}
}
