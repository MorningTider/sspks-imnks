package com.morningtider.spk.build.scheduling;

import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.build.component.BuildAdmission;
import com.morningtider.spk.build.component.BuildEnvironmentMonitor;
import com.morningtider.spk.build.dto.BuildClaimDto;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Resources;
import com.morningtider.spk.build.dto.BuildImageDto;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.service.BuildImageService;
import com.morningtider.spk.build.service.BuildTaskService;
import com.morningtider.spk.build.support.WorkerLease;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.upstream.dto.GitRepositoryAccessDto;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 在独立线程领取本机构建任务，管理租约并保存执行结果。
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "platform.local-build.enabled",
    havingValue = "true")
public class LocalBuildScheduler {

    @Resource
    private PlatformSettingsService policies;

    @Resource
    private BuildEnvironmentMonitor monitor;

    @Resource
    private BuildAdmission admission;

    @Value("${SPK_BUILD_TIMEOUT_SECONDS:900}")
    private int buildSeconds;

    @Resource
    private BuildTaskService tasks;

    @Resource
    private BuildImageService images;

    @Resource
    private BuildExecutor buildExecutor;

    private final ScheduledExecutorService executor =
        Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("spk-local-build").daemon().factory());

    private final ScheduledExecutorService heartbeatExecutor =
        Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform()
                .name("spk-local-build-heartbeat")
                .daemon()
                .factory());

    /** 启动后台构建轮询，与平台其他调度任务使用不同线程。 */
    @PostConstruct
    public void start() {
        executor.scheduleWithFixedDelay(this::runOnce, 0, 15, TimeUnit.SECONDS);
    }

    /** 停止调度并唤醒正在等待本机构建的线程。 */
    @PreDestroy
    public void stop() {
        executor.shutdownNow();
        heartbeatExecutor.shutdownNow();
        try {
            executor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException interruption) {
            Thread.currentThread().interrupt();
        }
    }

    private void runOnce() {
        try {
            if (images.hasQueued() || tasks.hasQueued()) {
                runAvailableBuild();
            }
        } catch (InterruptedException interruption) {
            Thread.currentThread().interrupt();
        } catch (Exception failure) {
            log.warn("本机构建执行失败（{}）",
                failure instanceof BuildException build
                    ? build.getErrorCode()
                    : failure.getClass().getSimpleName());
        }
    }

    private void runAvailableBuild() throws Exception {
        try (BuildExecutor.Session session = buildExecutor.prepare()) {
            if (session == null) {
                log.warn("本机构建环境预检未完成，构建任务留在队列中");
                return;
            }
            BuildImageDto.Claim image = images.hasQueued()
                ? images.claim(session.offlineImages(),
                      WorkerLease.LOCAL_ACCOUNT,
                      session.capacity().targetPlatform())
                : null;
            if (image != null) {
                images.finish(image.id(),
                    image.leaseId(),
                    session.prepareImage(image));
                return;
            }
            int schema = session.schemaVersion();
            if (!session
                    .capacity()
                    .supports(policies.automation().runtime(), buildSeconds)) {
                monitor.observe("local",
                    schema,
                    session.capacity(),
                    "本机执行器协议或资源额度不匹配",
                    null);
                return;
            }
            boolean pipeline = schema >= 2;
            monitor.observe("local",
                schema,
                session.capacity(),
                "正在匹配",
                null);
            BuildClaimDto claim = tasks.claim(pipeline,
                pipeline,
                Math.max(schema, 1),
                pipeline,
                true,
                true,
                pipeline,
                session.scriptTasks(),
                session.scriptFileTransfers(),
                session.scriptValueTransfers(),
                WorkerLease.LOCAL_ACCOUNT,
                session.capacity().targetPlatform(),
                session.dependencySourcesSha256(),
                session.pythonWheels(),
                session.dependencyCatalog(),
                session.dependencyCatalogV2(),
                session.buildkitPnpmRevisions());
            monitor.observe("local",
                schema,
                session.capacity(),
                claim == null ? "等待匹配任务" : "已领取",
                claim == null ? null : claim.task().id());
            if (claim != null) {
                try {
                    runClaimedBuild(session, claim);
                } finally {
                    monitor.observe("local",
                        schema,
                        session.capacity(),
                        "按需启动",
                        null);
                }
            }
        }
    }

    private void runClaimedBuild(BuildExecutor.Session session,
        BuildClaimDto claim) throws Exception {
        String task = claim.task().id();
        String lease = claim.leaseId();
        AtomicLong lastRenewal = new AtomicLong(System.nanoTime());
        ScheduledFuture<?> renewal = heartbeatExecutor.scheduleWithFixedDelay(() -> {
                try {
                    long requested = System.nanoTime();
                    tasks.heartbeat(task, lease, session.currentPhase());
                    lastRenewal.set(requested);
                    Resources sample = session.currentResources();
                    monitor.active("local",
                        task,
                        sample,
                        session.currentProcessSample());
                    if (sample != null) admission.sample(task, lease, sample);
                } catch (BuildException failure) {
                    if (BuildErrorCode.BUILD_LEASE_LOST.getCode().equals(failure.getErrorCode())) {
                        session.cancel();
                    }
                } catch (RuntimeException failure) {
                    log.warn("本机构建租约续期失败，任务 {}", task);
                } finally {
                    if (System.nanoTime() - lastRenewal.get() >=
                        TimeUnit.SECONDS.toNanos(70)) session.cancel();
                }
            },
            10,
            10,
            TimeUnit.SECONDS);
        BuildExecutor.Result result = null;
        try {
            GitRepositoryAccessDto access;
            try {
                access = tasks.gitAccess(task, lease);
            } catch (RuntimeException failure) {
                fail(claim, "fetch-source");
                return;
            }
            result = session.execute(claim, access);
            if (result == null) {
                fail(claim, "build-spk");
                return;
            }
            try {
                tasks.finish(task,
                    lease,
                    result.recipeSha256(),
                    result.failureStage(),
                    result.phaseTrace(),
                    result.actualImageId(),
                    result.actualImagePlatform(),
                    result.log(),
                    result.archive(),
                    result.artifact(),
                    result.scriptSucceeded(),
                    result.valuesOutput());
            } catch (ArtifactException | BuildException rejection) {
                boolean scriptOutputRejected =
                    BuildErrorCode.BUILD_SCRIPT_FILE_INVALID.getCode().equals(rejection.getErrorCode()) ||
                    BuildErrorCode.BUILD_SCRIPT_VALUES_INVALID.getCode().equals(rejection.getErrorCode());
                if (rejection instanceof BuildException &&
                    !scriptOutputRejected &&
                    !BuildErrorCode.BUILD_VERIFICATION_MISSING.getCode().equals(rejection.getErrorCode()) &&
                    !BuildErrorCode.BUILD_NATIVE_CONTAINER_DEPENDENCY.getCode().equals(rejection.getErrorCode())) {
                    throw rejection;
                }
                log.info("本机构建产物未入库，任务 {}，错误 {}",
                    task,
                    rejection.getErrorCode());
                tasks.finish(task,
                    lease,
                    null,
                    scriptOutputRejected ? "report-script" : "upload-spk",
                    result.phaseTrace(),
                    result.actualImageId(),
                    result.actualImagePlatform(),
                    result.log(),
                    result.archive(),
                    null);
            }
        } catch (BuildException failure) {
            if (!BuildErrorCode.BUILD_LEASE_LOST.getCode().equals(failure.getErrorCode())) {
                throw failure;
            }
            try {
                tasks.finish(task,
                    lease,
                    null,
                    null,
                    List.of(),
                    null,
                    null,
                    null,
                    result == null ? null : result.archive(),
                    null);
            } catch (BuildException expired) {
                if (!BuildErrorCode.BUILD_LEASE_LOST.getCode().equals(expired.getErrorCode())) {
                    throw expired;
                }
            }
        } finally {
            renewal.cancel(false);
        }
    }

    private void fail(BuildClaimDto claim, String stage) throws Exception {
        List<String> phases = "fetch-source".equals(stage)
            ? List.of("claimed:0", "fetch-source:0")
            : List.of("claimed:0", "fetch-source:0", "build-spk:0");
        tasks.finish(claim.task().id(),
            claim.leaseId(),
            null,
            stage,
            phases,
            null,
            null,
            null,
            null,
            null);
    }
}
