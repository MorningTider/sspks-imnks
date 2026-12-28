package com.morningtider.spk.build.component;

import com.morningtider.spk.build.dto.WorkerPoolDto.Report;
import com.morningtider.spk.build.dto.WorkerPoolDto.Stats;
import com.morningtider.spk.build.dto.WorkerPoolMetrics;
import com.morningtider.spk.build.entity.WorkerPoolDo;
import com.morningtider.spk.build.entity.WorkerPoolDo.Instance;
import com.morningtider.spk.build.entity.WorkerPoolDo.Trend;
import com.morningtider.spk.build.mapper.WorkerPoolMapper;
import jakarta.annotation.Resource;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;

/**
 * 在队列写事务中核对真实进程和有效租约。每个身份独立计时、退避、注销。
 */
@Component
public class WorkerPoolHealth {

    private static final long STABLE_MILLIS = 60000;

    @Resource
    private WorkerPoolMapper mapper;

    @Resource
    private WorkerPoolDemand demand;

    @Resource
    private BuildEnvironmentMonitor monitor;

    /**
     * 核对主机最近确认的进程集合，保存回收和负载统计。
     *
     * @param row 当前主机
     * @param pids 本次上报的实际进程
     * @param report 本次采样
     * @param launchAllowed 当前主机是否允许启动新进程
     * @param now 当前时间，毫秒
     * @return 有耗尽重试次数的身份需要替换时返回真
     */
    public boolean sync(WorkerPoolDo row,
        Map<String, Integer> pids,
        Report report,
        boolean launchAllowed,
        long now) {
        WorkerPoolMetrics metrics = report.metrics();
        List<String> failed = metrics == null ? List.of() : metrics.failed();
        boolean replace = false;
        int running = 0;
        int busyCount = 0;
        for (Instance member : mapper.instances(row.getPool())) {
            Integer pid = pids.get(member.name());
            boolean busy = demand.busy(member.name(), now);
            if (pid != null) {
                running++;
                if (busy) busyCount++;
            }
            if (member.retiring()) {
                drain(row, member, pid, busy, now);
            } else if (pid != null) {
                observe(row, member, pid, busy, now);
            } else if (busy) {
                // 在途进程失联，冻结新任务，不触碰续租凭证，等待租约结束。
                mapper.report(member.name(), null, true, now);
                retire(row, member, now, "执行进程失联，等待在途租约结束");
            } else if (member.retryAt() <= now) {
                boolean lost = member.pid() != null;
                boolean timeout =
                    now - Math.max(member.createdAt(), member.retryAt()) >=
                    row.getStartupTimeoutSeconds() * 1000L;
                if (lost ||
                    failed.contains(member.name()) ||
                    (launchAllowed && timeout)) {
                    replace |= failure(row, member, now, lost, timeout);
                } else if (!launchAllowed) {
                    // 主机资源不足或采样中断期间不下发启动命令，也不消耗重试次数。
                    mapper.backoff(member.name(),
                        member.failures(),
                        now,
                        member.replacement());
                }
            }
        }
        updateMetrics(row, metrics, now);
        mapper.counters(row);
        Trend point = new Trend(now,
            report.check().resources().cpuPercent(),
            report.check().resources().availableBytes(),
            report.check().freeBytes(),
            report.check().resources().dockerUsedBytes(),
            running,
            busyCount);
        if (mapper.sample(row.getPool(), point) > 0) mapper.trimTrend(row.getPool());
        return replace;
    }

    private void drain(WorkerPoolDo row,
        Instance member,
        Integer pid,
        boolean busy,
        long now) {
        if (pid == null && !busy) {
            destroy(row, member.name(), now);
            return;
        }
        if (busy || !Objects.equals(pid, member.pid())) mapper.report(member.name(),
            pid,
            busy,
            now);
        if (member.retiringAt() == 0) mapper.draining(member.name(), now);
        else if (!busy &&
            !member.warned() &&
            now - Math.max(member.retiringAt(), member.lastBusy()) >=
                row.getStartupTimeoutSeconds() * 1000L) {
            mapper.warn(member.name());
            event(row.getPool(),
                now,
                "排空超时",
                member.name() + " 已无在途任务，主机仍未确认退出");
        }
    }

    private void observe(WorkerPoolDo row,
        Instance member,
        int pid,
        boolean busy,
        long now) {
        if (member.pid() == null || member.pid() != pid) {
            long elapsed =
                member.pid() == null
                    ? Math.max(0,
                          now - Math.max(member.createdAt(), member.retryAt()))
                    : 0;
            row.setStartupMillis(row.getStartupMillis() + elapsed);
            row.setStarts(row.getStarts() + 1);
            if (member.failures() > 0 || member.replacement()) row.setRecoveries(row.getRecoveries() + 1);
            mapper.started(member.name(), now);
            mapper.report(member.name(), pid, busy, now);
            event(row.getPool(),
                now,
                "已启动",
                member.name() + " · PID " + pid + " · " + elapsed + " 毫秒");
        } else {
            if (busy) mapper.report(member.name(), pid, true, now);
            if (member.failures() > 0 &&
                now - member.startedAt() >= STABLE_MILLIS) mapper.stable(member.name());
        }
    }

    private boolean failure(WorkerPoolDo row,
        Instance member,
        long now,
        boolean lost,
        boolean timeout) {
        if (!lost) row.setStartupFailures(row.getStartupFailures() + 1);
        String reason = lost
            ? "进程意外退出"
            : timeout
              ? "启动超时"
              : "启动失败";
        int failures = member.failures() + 1;
        mapper.invalidate(member.name());
        monitor.forget(member.name());
        if (failures > row.getStartupRetries()) {
            event(row.getPool(),
                now,
                "自动替换",
                member.name() +
                    " " +
                    reason +
                    "，重试已用完，撤销身份并按当前需求重新分配");
            mapper.retire(member.name());
            destroy(row, member.name(), now);
            return true;
        }
        long delay = Math.min(300L, 5L << (failures - 1));
        mapper.backoff(member.name(),
            failures,
            now + delay * 1000,
            member.replacement());
        event(row.getPool(),
            now,
            "启动失败",
            member.name() +
                " " +
                reason +
                "，" +
                delay +
                " 秒后第 " +
                failures +
                " 次重试");
        return false;
    }

    private void destroy(WorkerPoolDo row, String name, long now) {
        mapper.destroy(name);
        monitor.forget(name);
        row.setDestroyed(row.getDestroyed() + 1);
        event(row.getPool(), now, "已销毁", name + " 已退出，身份及凭证已注销");
    }

    /**
     * 停止接单。进程真正退出且租约结束后才删除身份。
     *
     * @param row 主机状态
     * @param member 待排空实例
     * @param now 服务器时间，毫秒
     * @param why 调度原因
     */
    public void retire(WorkerPoolDo row,
        Instance member,
        long now,
        String why) {
        mapper.retire(member.name());
        mapper.draining(member.name(), now);
        row.setChangedAt(now);
        row.setDemandSince(0);
        row.setReason(why + "，等待实例退出");
        event(row.getPool(), now, "排空", member.name() + " · " + why);
    }

    /**
     * 保存每台主机有界的调度与告警历史。
     *
     * @param pool 主机管理名称
     * @param now 服务器时间，毫秒
     * @param action 动作
     * @param detail 不含配置机密的说明
     */
    public void event(String pool, long now, String action, String detail) {
        mapper.event(pool, now, action, detail);
        mapper.trim(pool);
    }

    private void updateMetrics(WorkerPoolDo row,
        WorkerPoolMetrics metrics,
        long now) {
        if (metrics == null) return;
        if (metrics.cleanupErrors() > 0 &&
            (row.getCleanupErrors() == null ||
                metrics.cleanupErrors() != row.getCleanupErrors())) {
            event(row.getPool(),
                now,
                "清理异常",
                "管理进程累计 " +
                    metrics.cleanupErrors() +
                    " 次异常，待清理 " +
                    metrics.cleanupPending() +
                    " 项");
        }
        long containers = delta(metrics.containersRemoved(),
            row.getContainersRemoved());
        long directories = delta(metrics.directoriesRemoved(),
            row.getDirectoriesRemoved());
        long bytes = delta(metrics.cacheBytesRemoved(),
            row.getCacheBytesRemoved());
        if (containers > 0 || directories > 0 || bytes > 0) {
            event(row.getPool(),
                now,
                "资源回收",
                "容器 " +
                    containers +
                    " 个，目录 " +
                    directories +
                    " 个，缓存 " +
                    bytes +
                    " 字节");
        }
        row.setCleanupPending(metrics.cleanupPending());
        row.setContainersRemoved(metrics.containersRemoved());
        row.setDirectoriesRemoved(metrics.directoriesRemoved());
        row.setCacheBytesRemoved(metrics.cacheBytesRemoved());
        row.setCacheHits(metrics.cacheHits());
        row.setCacheMisses(metrics.cacheMisses());
        row.setCleanupErrors(metrics.cleanupErrors());
    }

    private static long delta(long current, Long previous) {
        return previous == null || current < previous
            ? current
            : current - previous;
    }

    /**
     * 汇总当前主机的持久统计。没有启动或领取样本时不推断耗时。
     *
     * @param row 主机及统计累加值
     * @return 管理端展示数据
     */
    public Stats stats(WorkerPoolDo row) {
        return new Stats(row.getStarts(),
            row.getStartupFailures(),
            row.getStarts() == 0
                ? null
                : row.getStartupMillis() / row.getStarts(),
            row.getQueueCount() == 0
                ? null
                : row.getQueueMillis() / row.getQueueCount(),
            row.getRecoveries(),
            row.getDestroyed(),
            row.getCleanupPending(),
            row.getContainersRemoved(),
            row.getDirectoriesRemoved(),
            row.getCacheBytesRemoved(),
            row.getCacheHits(),
            row.getCacheMisses(),
            row.getCleanupErrors());
    }
}
