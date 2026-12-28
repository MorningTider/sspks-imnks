package com.morningtider.spk.build.service.impl;

import com.morningtider.spk.build.component.BuildAdmission;
import com.morningtider.spk.build.component.BuildEnvironmentMonitor;
import com.morningtider.spk.build.component.WorkerPoolDemand;
import com.morningtider.spk.build.component.WorkerPoolDemand.Forecast;
import com.morningtider.spk.build.dto.WorkerPoolDto;
import com.morningtider.spk.build.dto.WorkerPoolDto.Member;
import com.morningtider.spk.build.dto.WorkerPoolDto.Policy;
import com.morningtider.spk.build.dto.WorkerPoolDto.Report;
import com.morningtider.spk.build.entity.WorkerPoolDo;
import com.morningtider.spk.build.entity.WorkerPoolDo.Instance;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.WorkerPoolMapper;
import com.morningtider.spk.build.service.WorkerPoolService;
import jakarta.annotation.Resource;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
    private BuildEnvironmentMonitor monitor;

    private static Policy policy(WorkerPoolDo row) {
        return new Policy(row.getRevision(),
            row.getMode(),
            row.getFixed(),
            row.getMinimum(),
            row.getMaximum(),
            row.getScaleUpSeconds(),
            row.getIdleSeconds(),
            row.getCooldownSeconds());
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
                            demand.busy(i.name(), now)))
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
                    mapper.events(key));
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
        row.setMode(policy.mode());
        row.setMinimum(policy.minimum());
        row.setMaximum(policy.maximum());
        row.setFixed(policy.fixed());
        row.setIdleSeconds(policy.idleSeconds());
        row.setCooldownSeconds(policy.cooldownSeconds());
        row.setScaleUpSeconds(policy.scaleUpSeconds());
        if (mapper.save(row) != 1) throw new BuildException(BuildErrorCode.BUILD_POLICY_CONFLICT);
        long now = System.currentTimeMillis();
        event(pool,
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
        shrinkTo(row, mapper.instances(pool), ceiling(row), now);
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
            mapper.provision(pool, name, encoded) != 1) throw stale();
    }

    @Override
    @Transactional
    public List<String> reconcile(String pool, Report report) {
        if (!report.hostId().equals(report.check().resources().hostId()) ||
            report.schema() < 0 ||
            report.capacity().buildLimit() < 0 ||
            report.capacity().clientLimit() < 0 ||
            report.capacity().builderLimit() < 0) throw invalid();
        Map<String, Integer> pids = processes(report.processes());
        admission.lockQueue();
        long now = System.currentTimeMillis();
        mapper.register(pool, report.hostId(), now);
        WorkerPoolDo row = bound(pool, report.hostId());
        if (now - row.getLastSeen() > STALE_MS) row.setDemandSince(0);
        row.setLastSeen(now);
        sync(pool, pids, now);
        decide(row, report, now);
        mapper.observe(row);
        samples.put(pool, report);
        return enabled(mapper.instances(pool));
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

    private void sync(String pool, Map<String, Integer> pids, long now) {
        for (Instance i : mapper.instances(pool)) {
            Integer pid = pids.get(i.name());
            boolean busy = demand.busy(i.name(), now);
            if (i.retiring() && pid == null && !busy) {
                mapper.destroy(i.name());
                monitor.forget(i.name());
                event(pool,
                    now,
                    "已销毁",
                    i.name() + " 已退出，身份及凭证已注销");
            } else {
                if (pid != null && !pid.equals(i.pid())) event(pool,
                    now,
                    "已启动",
                    i.name() + " · PID " + pid);
                if (busy || !Objects.equals(pid, i.pid())) mapper.report(i.name(),
                    pid,
                    busy,
                    now);
            }
        }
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

    private void shrinkTo(WorkerPoolDo row,
        List<Instance> instances,
        int target,
        long now) {
        List<Instance> candidates = new ArrayList<>(instances
                .stream()
                .filter(i -> !i.retiring())
                .toList());
        if (candidates.size() <= target) return;
        candidates.sort(Comparator.comparing((Instance i) ->
                demand.busy(i.name(), now)).thenComparingLong(Instance::lastBusy));
        for (int i = 0; i < candidates.size() - target; i++) retire(row,
            candidates.get(i),
            now,
            "策略下调");
    }

    private void retire(WorkerPoolDo row, Instance i, long now, String why) {
        mapper.retire(i.name());
        row.setChangedAt(now);
        row.setDemandSince(0);
        row.setReason(why + "，等待实例退出");
        event(row.getPool(), now, "排空", i.name() + " · " + why);
    }

    private void create(WorkerPoolDo row,
        long now,
        String reason,
        String intent) {
        byte[] bytes = new byte[10];
        ids.nextBytes(bytes);
        String name = "wi-" + HexFormat.of().formatHex(bytes);
        mapper.create(row.getPool(), name, now, intent);
        row.setDemandSince(0);
        row.setChangedAt(now);
        row.setReason(reason + "，等待进程启动");
        event(row.getPool(), now, "创建", name + " · " + reason);
    }

    private void decide(WorkerPoolDo row, Report report, long now) {
        List<Instance> members = mapper.instances(row.getPool());
        List<String> names = enabled(members);
        boolean auto = "AUTO".equals(row.getMode());
        int floor = auto ? row.getMinimum() : ceiling(row);
        if (members.size() != names.size()) {
            row.setReason("等待在途任务结束及主机确认退出");
            return;
        }
        if (names.size() < floor) {
            String block = demand.capacityBlock(row.getHostId(),
                report.check(),
                now);
            if (block != null) row.setReason(block);
            else create(row, now, auto ? "补足常驻实例" : "达到固定数量", null);
            return;
        }
        if (!auto) {
            row.setReason(names.isEmpty() ? "已排空" : "已达到固定数量");
            return;
        }
        boolean cold = names.isEmpty();
        boolean cooling =
            !cold &&
            now - row.getChangedAt() < 1000L * row.getCooldownSeconds();
        Forecast forecast =
            names.size() >= row.getMaximum()
                ? new Forecast(null, "已达实例上限")
                : demand.forecast(names,
                      row.getHostId(),
                      mapper.intents(now - STALE_MS),
                      now,
                      report.check(),
                      report.capacity(),
                      report.schema(),
                      report.offlineImages());
        row.setReason(forecast.reason());
        if (forecast.taskKey() != null) {
            if (row.getDemandSince() == 0) row.setDemandSince(now);
            // 首个实例没有现成执行端可用，无需空等扩容窗口。
            if (cold ||
                (!cooling &&
                    now - row.getDemandSince() >=
                        1000L * row.getScaleUpSeconds())) {
                create(row, now, "发现可执行任务", forecast.taskKey());
            } else row.setReason(cooling ? "等待伸缩冷却结束" : "队列持续有需求时扩容");
            return;
        }
        row.setDemandSince(0);
        if (!cooling && names.size() > floor) {
            members
                .stream()
                .filter(i ->
                        now - i.lastBusy() >= 1000L * row.getIdleSeconds() &&
                        !demand.busy(i.name(), now))
                .min(Comparator.comparingLong(Instance::lastBusy))
                .ifPresent(i -> retire(row, i, now, "连续空闲达到回收时间"));
        }
    }

    private void event(String pool, long now, String action, String detail) {
        mapper.event(pool, now, action, detail);
        mapper.trim(pool);
    }

    private static BuildException invalid() {
        return new BuildException(BuildErrorCode.BUILD_POOL_INVALID);
    }

    private static BuildException stale() {
        return new BuildException(BuildErrorCode.BUILD_POOL_STALE);
    }
}
