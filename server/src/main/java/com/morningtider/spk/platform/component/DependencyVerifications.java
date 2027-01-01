package com.morningtider.spk.platform.component;

import com.morningtider.spk.platform.component.DependencyFileVerifier.Report;
import com.morningtider.spk.platform.dto.DependencySources;
import com.morningtider.spk.platform.dto.DependencySources.Repository;
import com.morningtider.spk.platform.dto.DependencySources.Route;
import com.morningtider.spk.platform.dto.DependencyTimeout;
import com.morningtider.spk.platform.dto.ResourceFetchSettings.WorkerRoutes;
import com.morningtider.spk.platform.dto.ServicePolicy;
import com.morningtider.spk.platform.exception.ResourceFetchErrorCode;
import com.morningtider.spk.platform.exception.ResourceFetchException;
import com.morningtider.spk.platform.service.DependencySourcesService;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.platform.vo.DependencyVerificationVo.Claim;
import com.morningtider.spk.platform.vo.DependencyVerificationVo.History;
import com.morningtider.spk.platform.vo.DependencyVerificationVo.Recent;
import com.morningtider.spk.platform.vo.DependencyVerificationVo.Status;
import jakarta.annotation.Resource;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/**
 * 管理短期文件验证结果。提交时冻结授权，轮询不重新下载或返回其他管理员的结果。
 */
@Component
public class DependencyVerifications {

    @Resource
    private DependencySourcesService sources;

    @Resource
    private DeploymentProxies proxies;

    @Resource
    private DependencyFileVerifier verifier;

    @Resource
    private PlatformSettingsService settings;

    private record ProbeWorker(long lastSeen, boolean catalogV2) {
        boolean supports(boolean requiresV2) {
            return !requiresV2 || catalogV2;
        }
    }

    private final Map<String, ProbeWorker> workers = new HashMap<>();
    private final Map<String, Job> jobs = new LinkedHashMap<>();

    /** 只允许返回固定的探测结论和已限长的摘要、计量值。 */
    public enum Outcome {
        VERIFIED("Worker 已核验固定样本"),
        ACCESS("Worker 无法通过授权、代理或证书检查"),
        UNAVAILABLE("Worker 连接超时或来源暂不可用"),
        MISSING("Worker 未找到指定样本"),
        INVALID("Worker 样本格式、大小或校验值不符"),
        POLICY("请核对 Worker 的网络、依赖源授权目录及代理配置");

        final String message;

        Outcome(String message) {
            this.message = message;
        }
    }

    private record Configuration(String catalog,
        long policy,
        String network,
        String dependency,
        String tool) {}

    private record Key(String actor,
        Configuration configuration,
        String ecosystem,
        Route route,
        DependencyTimeout timeout,
        String worker) {}

    private static final class Job {

        final Key key;
        final long started = System.nanoTime();
        final long startedAt = System.currentTimeMillis();
        final CompletableFuture<Report> report;
        final DependencySources snapshot;
        String lease;
        String resolvedProxy;

        Job(Key key,
            CompletableFuture<Report> report,
            DependencySources snapshot) {
            this.key = key;
            this.report = report;
            this.snapshot = snapshot;
        }

        boolean waiting() {
            return snapshot != null && lease == null && !report.isDone();
        }

        String proxy() {
            if (!"@inherit".equals(key.route().proxy())) return key
                .route()
                .proxy();
            return key.ecosystem().startsWith("tool-")
                ? key.configuration().tool()
                : key.configuration().dependency();
        }

        Recent recent(String id) {
            return new Recent(id,
                key.ecosystem(),
                key.route().source(),
                key.route().proxy(),
                key.worker(),
                startedAt,
                report.getNow(null),
                waiting(),
                resolvedProxy == null ? proxy() : resolvedProxy);
        }
    }

    private Configuration configuration() {
        ServicePolicy policy = settings.automation().services();
        return new Configuration(sources.catalog().catalog(),
            sources.policyRevision(),
            proxies.digest(),
            policy.dependencyProxy(),
            policy.toolchainProxy());
    }

    /**
     * 解析授权基址和时限，旧客户端可同步等待同一验证流程。
     *
     * @param catalog 目录摘要
     * @param ecosystem 生态标识
     * @param route 来源与代理标识
     * @return 单次验证结果
     */
    public CompletableFuture<Report> verify(String catalog,
        String ecosystem,
        Route route) {
        Repository repository = sources.verificationSource(catalog,
            ecosystem,
            route);
        return verifier.start(repository,
            route.proxy(),
            sources.timeout(ecosystem));
    }

    /**
     * 登记后台验证，避免长时间占用反向代理的请求连接。
     *
     * @param actor 管理员
     * @param catalog 来源授权摘要
     * @param ecosystem 生态标识
     * @param route 来源与代理标识
     * @return 本次任务的唯一标识及可用结果
     */
    public Status start(String actor,
        String catalog,
        String ecosystem,
        Route route) {
        return start(actor, catalog, ecosystem, route, null);
    }

    /**
     * 同一发起人、出口、执行端和配置的在途检测只提交一次。切页恢复不触发新的下载。
     *
     * @param actor 当前管理员
     * @param catalog 当前授权目录摘要
     * @param ecosystem 生态标识
     * @param route 当前出口
     * @param worker 指定 HTTP Worker 账号，空值表示平台
     * @return 后台任务状态
     */
    public Status start(String actor,
        String catalog,
        String ecosystem,
        Route route,
        String worker) {
        Configuration config = configuration();
        if (!config.catalog().equals(catalog)) throw stale();
        Repository source =
            worker == null
                ? sources.verificationSource(catalog, ecosystem, route)
                : null;
        DependencySources snapshot =
            worker == null
                ? null
                : sources.probeSnapshot(catalog, ecosystem, route);
        Key key = new Key(actor,
            config,
            ecosystem,
            route,
            sources.timeout(ecosystem),
            worker);
        boolean requiresV2 = worker != null && sources.requiresCatalogV2();
        synchronized (jobs) {
            purge();
            for (Map.Entry<String, Job> entry : jobs.entrySet()) {
                Job job = entry.getValue();
                if (!job.report.isDone() && job.key.equals(key)) return new Status(entry.getKey(), null);
            }
            if (worker != null) {
                ProbeWorker selected = workers.get(worker);
                if (selected == null || !selected.supports(requiresV2)) throw missing();
                if (jobs
                        .values()
                        .stream()
                        .anyMatch(job ->
                                worker.equals(job.key.worker()) &&
                                !job.report.isDone()) ||
                    jobs
                        .values()
                        .stream()
                        .filter(job -> job.snapshot != null && !job.report.isDone())
                        .count() >= 8) throw new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_CHECK_BUSY);
            }
            if (jobs.size() >= 256) {
                String oldest = jobs
                    .entrySet()
                    .stream()
                    .filter(entry -> entry.getValue().report.isDone())
                    .findFirst()
                    .orElseThrow()
                    .getKey();
                jobs.remove(oldest);
            }
            String id = UUID.randomUUID().toString();
            CompletableFuture<Report> report =
                worker == null
                    ? verifier.start(source, route.proxy(), key.timeout())
                    : new CompletableFuture<>();
            Job job = new Job(key, report, snapshot);
            jobs.put(id, job);
            if (worker != null) {
                CompletableFuture.delayedExecutor(90, TimeUnit.SECONDS).execute(() -> {
                        synchronized (jobs) {
                            if (job.waiting()) report.complete(failed(job,
                                    "指定 Worker 在 90 秒内未领取，请确认实例在线且空闲"));
                        }
                    });
            }
            return new Status(id, report.getNow(null));
        }
    }

    private Report failed(Job job, String message) {
        return new Report(false,
            message,
            null,
            0,
            0,
            null,
            DependencySamples.select(job.key.ecosystem()).path());
    }

    /**
     * 读取自己的有效检测，按执行端、生态和出口去重。无须在浏览器持久化任务标识。
     *
     * @param actor 当前管理员
     * @return 最新检测及可选实例
     */
    public History recent(String actor) {
        Map<Key, Recent> recent = new LinkedHashMap<>();
        Map<String, DependencyTimeout> timeouts = new HashMap<>();
        Configuration config = configuration();
        boolean requiresV2 = sources.requiresCatalogV2();
        List<String> names;
        synchronized (jobs) {
            purge();
            names = workers
                .entrySet()
                .stream()
                .filter(entry -> entry.getValue().supports(requiresV2))
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
            jobs.forEach((id, job) -> {
                if (actor.equals(job.key.actor()) &&
                    job.key.configuration().equals(config)) {
                    recent.remove(job.key);
                    recent.put(job.key, job.recent(id));
                }
            });
        }
        List<Recent> rows = recent
            .entrySet()
            .stream()
            .filter(row ->
                row
                    .getKey()
                    .timeout()
                    .equals(timeouts.computeIfAbsent(row.getKey().ecosystem(),
                            sources::timeout)))
            .map(Map.Entry::getValue)
            .toList()
            .reversed();
        return new History(names, rows);
    }

    /**
     * 使用任务标识查找当前管理员的结果。配置变更后需重新验证。
     *
     * @param actor 当前管理员
     * @param id 任务标识
     * @return 验证状态
     */
    public Status poll(String actor, String id) {
        Job job;
        synchronized (jobs) {
            purge();
            job = jobs.get(id);
        }
        if (job == null || !actor.equals(job.key.actor())) throw missing();
        if (!current(job)) throw stale();
        return new Status(id, job.report.getNow(null));
    }

    private boolean current(Job job) {
        return (job.key.configuration().equals(configuration()) &&
            job.key.timeout().equals(sources.timeout(job.key.ecosystem())));
    }

    /**
     * 兼容未上报完整目录能力的执行端。
     *
     * @param worker 已认证的 Worker
     * @return 独占探测租约，无待处理探测时为空
     */
    public Claim claim(String worker) {
        return claim(worker, false);
    }

    /**
     * 仅支持当前目录协议的目标执行账号可领取，优先服务正式构建。
     *
     * @param worker 已认证的 Worker
     * @param catalogV2 能否读取包含默认源的完整目录
     * @return 独占探测租约，无适配的检测时为空
     */
    public Claim claim(String worker, boolean catalogV2) {
        Job job;
        String id;
        synchronized (jobs) {
            purge();
            workers.put(worker, new ProbeWorker(System.nanoTime(), catalogV2));
            Map.Entry<String, Job> entry = jobs
                .entrySet()
                .stream()
                .filter(item ->
                        worker.equals(item.getValue().key.worker()) &&
                        item.getValue().waiting())
                .findFirst()
                .orElse(null);
            if (entry == null) return null;
            job = entry.getValue();
            id = entry.getKey();
        }
        if (!catalogV2 && sources.requiresCatalogV2()) return null;
        boolean valid = current(job);
        synchronized (jobs) {
            if (!job.waiting()) return null;
            if (!valid) {
                job.report.complete(failed(job, "配置已变更，请重新检测"));
                return null;
            }
            job.lease = UUID.randomUUID().toString();
            job.report.completeOnTimeout(failed(job, "未按时收到 Worker 检测结果"),
                job.key.timeout().fileSeconds() + 15L,
                TimeUnit.SECONDS);
            return new Claim(id,
                job.lease,
                job.key.ecosystem(),
                new WorkerRoutes(null,
                    null,
                    job.key.configuration().dependency(),
                    null,
                    job.key.configuration().network()),
                job.snapshot,
                job.key.timeout().fileSeconds());
        }
    }

    /**
     * 只接收当前租约的首次回报，已失效的任务禁止回写。
     *
     * @param worker 已认证的 Worker
     * @param id 探测标识
     * @param leaseId 租约标识
     * @param outcome 受限的探测结论
     * @param bytes 样本字节数
     * @param elapsedMillis 用时毫秒
     * @param digest 样本摘要
     * @param proxy Worker 实际使用的代理标识
     */
    public void finish(String worker,
        String id,
        String leaseId,
        Outcome outcome,
        int bytes,
        long elapsedMillis,
        String digest,
        String proxy) {
        Job job;
        synchronized (jobs) {
            purge();
            job = jobs.get(id);
            if (job == null ||
                !worker.equals(job.key.worker()) ||
                job.lease == null ||
                !job.lease.equals(leaseId) ||
                job.report.isDone()) throw missing();
        }
        if (!current(job)) throw stale();
        DependencySamples sample = DependencySamples.select(job.key.ecosystem());
        boolean ok = outcome == Outcome.VERIFIED;
        if (bytes < 0 ||
            bytes > 4194304 ||
            elapsedMillis < 0 ||
            elapsedMillis > 315000 ||
            (proxy != null &&
                !(job.proxy() == null
                    ? "@direct".equals(proxy) || "@inherit".equals(proxy)
                    : job.proxy().equals(proxy))) ||
            (digest != null && !digest.matches("[a-f0-9]{64}")) ||
            (ok &&
                (bytes == 0 ||
                    digest == null ||
                    proxy == null ||
                    (sample.expected() != null &&
                        !sample.expected().equals(digest))))) throw new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_SOURCE_INVALID);
        synchronized (jobs) {
            if (job.report.isDone()) throw missing();
            job.resolvedProxy = proxy;
            job.report.complete(new Report(ok,
                    outcome.message,
                    ok ? 200 : null,
                    bytes,
                    elapsedMillis,
                    digest,
                    sample.path()));
        }
    }

    private static ResourceFetchException missing() {
        return new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_CHECK_EXPIRED);
    }

    private static ResourceFetchException stale() {
        return new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_SOURCE_STALE);
    }

    private void purge() {
        long now = System.nanoTime();
        jobs.values().removeIf(job -> now - job.started >= TimeUnit.MINUTES.toNanos(10));
        workers
            .values()
            .removeIf(worker ->
                    now - worker.lastSeen() >= TimeUnit.SECONDS.toNanos(90));
    }
}
