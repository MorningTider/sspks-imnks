package com.morningtider.spk.platform.component;

import com.morningtider.spk.platform.component.DependencyFileVerifier.Report;
import com.morningtider.spk.platform.dto.DependencySources.Repository;
import com.morningtider.spk.platform.dto.DependencySources.Route;
import com.morningtider.spk.platform.exception.ResourceFetchErrorCode;
import com.morningtider.spk.platform.exception.ResourceFetchException;
import com.morningtider.spk.platform.service.DependencySourcesService;
import jakarta.annotation.Resource;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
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

    private final Map<String, Job> jobs = new LinkedHashMap<>();

    /**
     * 验证尚未完成时 report 为空。
     */
    public record Status(String id, Report report) {}

    private record Job(String actor,
        String catalog,
        String network,
        long started,
        CompletableFuture<Report> report) {}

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
        String network = proxies.digest();
        CompletableFuture<Report> report = verify(catalog, ecosystem, route);
        String id = UUID.randomUUID().toString();
        synchronized (jobs) {
            purge();
            if (jobs.size() >= 256) {
                String oldest = jobs
                    .entrySet()
                    .stream()
                    .filter(entry -> entry.getValue().report().isDone())
                    .findFirst()
                    .orElseThrow()
                    .getKey();
                jobs.remove(oldest);
            }
            jobs.put(id,
                new Job(actor, catalog, network, System.nanoTime(), report));
        }
        return new Status(id, report.getNow(null));
    }

    /**
     * 使用任务标识查找当前管理员的结果。目录变更后需按新授权重新验证。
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
        if (job == null || !actor.equals(job.actor())) throw new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_CHECK_EXPIRED);
        if (!Objects.equals(job.network(), proxies.digest()) ||
            !job.catalog().equals(sources.catalog().catalog())) throw new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_SOURCE_STALE);
        return new Status(id, job.report().getNow(null));
    }

    private void purge() {
        long now = System.nanoTime();
        jobs.values().removeIf(job -> now - job.started() >= TimeUnit.MINUTES.toNanos(10));
    }
}
