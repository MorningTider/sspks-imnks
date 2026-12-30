package com.morningtider.spk.build.service.impl;

import com.morningtider.spk.build.component.BuildAdmission;
import com.morningtider.spk.build.component.WorkerPoolDemand;
import com.morningtider.spk.build.component.WorkerPoolDemand.Forecast;
import com.morningtider.spk.build.component.WorkerPoolHealth;
import com.morningtider.spk.build.dto.WorkerPoolDto;
import com.morningtider.spk.build.dto.WorkerPoolDto.Member;
import com.morningtider.spk.build.dto.WorkerPoolDto.Plan;
import com.morningtider.spk.build.dto.WorkerPoolDto.Policy;
import com.morningtider.spk.build.dto.WorkerPoolDto.Report;
import com.morningtider.spk.build.entity.WorkerPoolDo;
import com.morningtider.spk.build.entity.WorkerPoolDo.Instance;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.WorkerPoolMapper;
import com.morningtider.spk.build.service.BuildImageService;
import com.morningtider.spk.build.service.WorkerPoolService;
import jakarta.annotation.Resource;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 平台决定目标实例集合。主机只上报实际进程并执行该集合与本地的差异。
 * 伸缩、凭证注销和领取使用相同的写锁，缩容不撤销在途任务的续租能力。
 */
@Service
public class WorkerPoolServiceImpl implements WorkerPoolService {

    private static final int CAPACITY = 16;
    private static final long STALE_MS = 45000;
    private static final Pattern PROCESS = Pattern.compile("(wi-[a-f0-9]{20}):([1-9][0-9]{0,8})");
    private final SecureRandom ids = new SecureRandom();
    private final PasswordEncoder encoder =
        PasswordEncoderFactories.createDelegatingPasswordEncoder();
    private final Map<String, Report> samples = new ConcurrentHashMap<>();

    @Resource
    private WorkerPoolMapper mapper;

    @Resource
    private WorkerPoolDemand demand;

    @Resource
    private BuildAdmission admission;

    @Resource
    private WorkerPoolHealth health;

    @Resource
    private BuildImageService images;

    private static Policy policy(WorkerPoolDo row) {
        return new Policy(row.getRevision(),
            row.getMode(),
            row.getFixed(),
            row.getMinimum(),
            row.getMaximum(),
            row.getScaleUpSeconds(),
            row.getIdleSeconds(),
            row.getCooldownSeconds(),
            row.getScaleUpCooldownSeconds(),
            row.getStartupTimeoutSeconds(),
            row.getStartupRetries(),
            row.getCacheLimitMiB(),
            row.getCacheRetentionDays());
    }

    @Override
    @Transactional(readOnly = true)
    public List<WorkerPoolDto> list() {
        long now = System.currentTimeMillis();
        return mapper
            .all()
            .stream()
            .map(row -> {
                String key = row.getPool();
                List<Instance> instances = mapper.instances(key);
                Report report = samples.get(key);
                List<Member> members = instances
                    .stream()
                    .map(i ->
                        new Member(i.name(),
                            i.pid(),
                            demand.busy(i.name(), now),
                            i.failures(),
                            i.retryAt()))
                    .toList();
                return new WorkerPoolDto(key,
                    row.getHostId(),
                    row.getLastSeen(),
                    CAPACITY,
                    report == null ? null : report.check().resources(),
                    report == null ? null : report.capacity().targetPlatform(),
                    enabled(instances),
                    members,
                    row.getReason(),
                    policy(row),
                    mapper.events(key),
                    health.stats(row),
                    mapper.trend(key));
            })
            .toList();
    }

    @Override
    @Transactional
    public Policy save(String pool, Policy policy, String actor) {
        if (policy.minimum() > policy.maximum()) throw invalid();
        admission.lockQueue();
        WorkerPoolDo row = mapper.find(pool);
        if (row == null || row.getRevision() != policy.revision()) throw new BuildException(BuildErrorCode.BUILD_POLICY_CONFLICT);
        int reduction =
            "AUTO".equals(row.getMode()) && "AUTO".equals(policy.mode())
                ? row.getMinimum() - policy.minimum()
                : 0;
        row.setMode(policy.mode());
        row.setMinimum(policy.minimum());
        row.setMaximum(policy.maximum());
        row.setFixed(policy.fixed());
        row.setIdleSeconds(policy.idleSeconds());
        row.setCooldownSeconds(policy.cooldownSeconds());
        row.setScaleUpSeconds(policy.scaleUpSeconds());
        // 旧页面只提交原策略字段，扩展策略沿用最近一次保存值。
        if (policy.scaleUpCooldownSeconds() != null) row.setScaleUpCooldownSeconds(policy.scaleUpCooldownSeconds());
        if (policy.startupTimeoutSeconds() != null) row.setStartupTimeoutSeconds(policy.startupTimeoutSeconds());
        if (policy.startupRetries() != null) row.setStartupRetries(policy.startupRetries());
        if (policy.cacheLimitMiB() != null) row.setCacheLimitMiB(policy.cacheLimitMiB());
        if (policy.cacheRetentionDays() != null) row.setCacheRetentionDays(policy.cacheRetentionDays());
        mapper.tune(row);
        long now = System.currentTimeMillis();
        health.event(pool,
            now,
            "更新策略",
            actor +
                " · " +
                switch (policy.mode()) {
                    case "AUTO" -> "常驻 " +
                        policy.minimum() +
                        "，最多 " +
                        policy.maximum();
                    case "FIXED" -> "固定 " + policy.fixed() + " 个实例";
                    default -> "排空主机";
                });
        // 收紧上限立即禁止多余实例领取下一项，等待管理进程确认退出后再注销。
        applyLimits(row, reduction, now);
        if (mapper.save(row) != 1) throw new BuildException(BuildErrorCode.BUILD_POLICY_CONFLICT);
        return policy(mapper.find(pool));
    }

    @Override
    @Transactional
    public void provision(String pool,
        String hostId,
        String name,
        String password) {
        if (!password.matches("[0-9a-f]{64}") ||
            !name.matches("wi-[0-9a-f]{20}")) throw invalid();
        String encoded = encoder.encode(password);
        admission.lockQueue();
        long now = System.currentTimeMillis();
        WorkerPoolDo row = bound(pool, hostId);
        if (now - row.getLastSeen() > STALE_MS ||
            demand.busy(name, now) ||
            mapper.provision(pool, name, encoded, now) != 1) throw stale();
    }

    @Override
    @Transactional
    public Plan reconcile(String pool, Report report) {
        if (!report.hostId().equals(report.check().resources().hostId()) ||
            (report.check().freeBytes() != null &&
                report.check().freeBytes() < 0) ||
            (report.check().minimumFreeBytes() != null &&
                report.check().minimumFreeBytes() < 1) ||
            report.schema() < 0 ||
            report.capacity().buildLimit() < 0 ||
            report.capacity().clientLimit() < 0 ||
            report.capacity().builderLimit() < 0) throw invalid();
        Map<String, Integer> pids = processes(report.processes());
        admission.lockQueue();
        long now = System.currentTimeMillis();
        if (mapper.register(pool, report.hostId(), now) > 0) mapper.setup(pool);
        WorkerPoolDo row = bound(pool, report.hostId());
        if (now - row.getLastSeen() > STALE_MS) row.setDemandSince(0);
        row.setLastSeen(now);
        String launchBlock = demand.capacityBlock(row.getHostId(),
            report.check(),
            now);
        boolean replacing = health.sync(row,
            pids,
            report,
            launchBlock == null,
            now);
        if (ceiling(row) > 0) {
            int rejected = images.discardInvalid(report.offlineImages(),
                report.capacity().targetPlatform(),
                now);
            if (rejected > 0) health.event(pool,
                now,
                "预热失效",
                "已结束 " + rejected + " 个镜像来源不可用的预热请求");
        }
        decide(row, report, now, replacing, launchBlock);
        List<Instance> members = mapper.instances(pool);
        if (launchBlock != null &&
            members.stream().anyMatch(i -> !i.retiring() && i.pid() == null)) {
            row.setReason(launchBlock);
        }
        mapper.observe(row);
        samples.put(pool, report);
        List<String> targets = members
            .stream()
            .filter(i ->
                    !i.retiring() &&
                    i.retryAt() <= now &&
                    (i.pid() != null || launchBlock == null))
            .map(Instance::name)
            .toList();
        return new Plan(targets,
            row.getCacheLimitMiB(),
            row.getCacheRetentionDays());
    }

    private WorkerPoolDo bound(String pool, String host) {
        WorkerPoolDo row = mapper.find(pool);
        if (row == null || !row.getHostId().equals(host)) throw stale();
        return row;
    }

    private static Map<String, Integer> processes(String value) {
        Map<String, Integer> result = new HashMap<>();
        if (value.isEmpty()) return result;
        if (value.length() > 640) throw invalid();
        for (String entry : value.split(",", -1)) {
            Matcher match = PROCESS.matcher(entry);
            if (!match.matches()) throw invalid();
            Integer pid = Integer.valueOf(match.group(2));
            if (result.containsValue(pid) ||
                result.put(match.group(1), pid) != null ||
                result.size() > CAPACITY) throw invalid();
        }
        return result;
    }

    private static List<String> enabled(List<Instance> members) {
        return members
            .stream()
            .filter(i -> !i.retiring())
            .map(Instance::name)
            .toList();
    }

    private static int ceiling(WorkerPoolDo row) {
        return switch (row.getMode()) {
            case "FIXED" -> row.getFixed();
            case "AUTO" -> row.getMaximum();
            default -> 0;
        };
    }

    private void applyLimits(WorkerPoolDo row, int reduction, long now) {
        List<Instance> candidates = new ArrayList<>(mapper
                .instances(row.getPool())
                .stream()
                .filter(i -> !i.retiring())
                .toList());
        int required = Math.max(0, candidates.size() - ceiling(row));
        if (required == 0 && reduction <= 0) return;
        candidates.sort(Comparator.comparing((Instance i) ->
                demand.busy(i.name(), now)).thenComparingLong(Instance::lastBusy));
        for (int i = 0; i < required; i++) health.retire(row,
            candidates.get(i),
            now,
            "策略下调");
        if (reduction <= required) return;
        // 上限已排空的名额抵扣本次常驻减量。启动中、重试中的身份不能替代已运行的常驻进程。
        List<Instance> running = candidates
            .stream()
            .skip(required)
            .filter(i -> i.pid() != null)
            .toList();
        int extra = Math.min(reduction - required,
            running.size() - row.getMinimum());
        Report report = samples.get(row.getPool());
        if (extra > 0 &&
            report != null &&
            now - row.getLastSeen() <= STALE_MS &&
            !demand.hasPendingWork(report, now)) {
            running
                .stream()
                .filter(i -> !demand.busy(i.name(), now))
                .limit(extra)
                .forEach(i -> health.retire(row, i, now, "手动下调常驻实例数"));
        }
    }

    private void create(WorkerPoolDo row,
        long now,
        String reason,
        String intent,
        boolean replacing) {
        byte[] bytes = new byte[10];
        ids.nextBytes(bytes);
        String name = "wi-" + HexFormat.of().formatHex(bytes);
        mapper.create(row.getPool(), name, now, intent);
        // 持续性故障下即使重试次数设为零，也不能每次心跳都创建进程。
        if (replacing) mapper.backoff(name, 0, now + 30000, true);
        row.setDemandSince(0);
        row.setChangedAt(now);
        row.setReason(reason +
                (replacing ? "，替代实例将在 30 秒后启动" : "，等待进程启动"));
        health.event(row.getPool(),
            now,
            "创建",
            name + " · " + row.getReason());
    }

    private void decide(WorkerPoolDo row,
        Report report,
        long now,
        boolean replacing,
        String launchBlock) {
        List<Instance> members = mapper.instances(row.getPool());
        List<String> names = enabled(members);
        boolean auto = "AUTO".equals(row.getMode());
        int floor = auto ? row.getMinimum() : ceiling(row);
        // 正在排空的实例只占自己的名额，剩余名额可用于恢复或扩容。
        boolean full = members.size() >= ceiling(row);
        if (full && names.size() < floor) {
            row.setReason("等待主机释放实例名额");
            return;
        }
        if (names.size() < floor) {
            if (launchBlock != null) row.setReason(launchBlock);
            else create(row,
                now,
                auto ? "补足常驻实例" : "达到固定数量",
                null,
                replacing);
            return;
        }
        if (!auto) {
            if (members.size() != names.size()) row.setReason("等待在途任务结束及主机确认退出");
            else if (names.isEmpty()) row.setReason("已排空");
            else if (members.stream().anyMatch(i -> i.pid() == null)) row.setReason("等待启动或重试");
            else row.setReason("已达到固定数量");
            return;
        }
        boolean upCooling =
            now - row.getChangedAt() < 1000L * row.getScaleUpCooldownSeconds();
        boolean downCooling =
            now - row.getChangedAt() < 1000L * row.getCooldownSeconds();
        Forecast forecast = full
            ? new Forecast(null, "已达实例上限")
            : demand.forecast(demand.available(members),
                  row.getHostId(),
                  mapper.intents(now - STALE_MS),
                  now,
                  report.check(),
                  report.capacity(),
                  report.schema(),
                  report.offlineImages(),
                  report.pythonWheels());
        row.setReason(forecast.reason());
        if (forecast.taskKey() != null) {
            if (row.getDemandSince() == 0) row.setDemandSince(now);
            // 首个实例没有现成执行端可用，无需空等扩容窗口。
            if (names.isEmpty() ||
                (!upCooling &&
                    now - row.getDemandSince() >=
                        1000L * row.getScaleUpSeconds())) {
                create(row,
                    now,
                    "发现可执行任务",
                    forecast.taskKey(),
                    replacing);
            } else row.setReason(upCooling ? "等待扩容冷却结束" : "队列持续有需求时扩容");
            return;
        }
        row.setDemandSince(0);
        if (members.size() != names.size()) row.setReason("等待在途任务结束及主机确认退出");
        if (!downCooling && names.size() > floor) {
            members
                .stream()
                .filter(i ->
                        !i.retiring() &&
                        i.pid() != null &&
                        now - i.lastBusy() >= 1000L * row.getIdleSeconds() &&
                        !demand.busy(i.name(), now))
                .min(Comparator.comparingLong(Instance::lastBusy))
                .ifPresent(i ->
                    health.retire(row, i, now, "连续空闲达到回收时间"));
        }
    }

    private static BuildException invalid() {
        return new BuildException(BuildErrorCode.BUILD_POOL_INVALID);
    }

    private static BuildException stale() {
        return new BuildException(BuildErrorCode.BUILD_POOL_STALE);
    }
}
