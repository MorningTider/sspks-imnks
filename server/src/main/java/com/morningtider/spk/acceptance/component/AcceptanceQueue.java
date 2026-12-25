package com.morningtider.spk.acceptance.component;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.morningtider.spk.acceptance.dto.AcceptancePolicy;
import com.morningtider.spk.acceptance.dto.AcceptanceStatus.Check;
import com.morningtider.spk.acceptance.entity.AcceptanceTaskDo;
import com.morningtider.spk.acceptance.exception.AcceptanceErrorCode;
import com.morningtider.spk.acceptance.exception.AcceptanceException;
import com.morningtider.spk.acceptance.execution.AgentBridge;
import com.morningtider.spk.acceptance.execution.NasAcceptanceExecutor;
import com.morningtider.spk.acceptance.execution.NasAcceptanceExecutor.Request;
import com.morningtider.spk.acceptance.mapper.AcceptanceTaskMapper;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DevicePackageDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.entity.DeviceDo;
import com.morningtider.spk.device.service.DeviceAgentService;
import com.morningtider.spk.device.service.DeviceService;
import com.morningtider.spk.preflight.dto.PreflightDto;
import com.morningtider.spk.preflight.service.PreflightService;
import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 后台执行测试设备验收。所有网络操作在事务外进行，锁从预检持续到最后一次只读核对结束。
 */
@Component
public class AcceptanceQueue {

    @Resource
    private AcceptanceGuard guard;

    @Resource
    private AcceptanceTaskMapper tasks;

    @Resource
    private AcceptanceRecords records;

    @Resource
    private PackageStore store;

    @Resource
    private DeviceService devices;

    @Resource
    private AgentBridge bridge;

    @Resource
    private DeviceAgentService agents;

    @Resource
    private PreflightService preflight;

    @Resource
    private NasAcceptanceExecutor executor;

    /**
     * 服务启动时恢复中断任务，仅允许重读收据，绝不重发变更。
     */
    public void recover() {
        tasks.recover(System.currentTimeMillis());
        for (AcceptanceTaskDo row : tasks.selectList(Wrappers.<AcceptanceTaskDo>lambdaQuery().eq(AcceptanceTaskDo::getState,
                "RECONCILING"))) {
            review(row, new ArrayList<>(records.checks(row)));
        }
    }

    /**
     * 为一台空闲测试机领取下一个完整授权的批次任务。
     *
     * @return 当次领取的任务，无可用设备则返回空
     */
    public AcceptanceTaskDo claim() {
        long now = System.currentTimeMillis();
        tasks.expire(now);
        AcceptanceTaskDo row = tasks.next(now);
        if (row != null) {
            row.setStartedAt(now);
            records.advance(row,
                "PREFLIGHT",
                "重新采集设备、核对升级基线与候选文件");
        }
        return row;
    }

    /**
     * 执行已领取的任务，并将不可确认的变更转交复核。
     *
     * @param task 已取得设备锁的任务
     */
    public void execute(AcceptanceTaskDo task) {
        List<Check> checks = new ArrayList<>();
        try {
            run(task, checks);
        } catch (RuntimeException failure) {
            AcceptanceTaskDo latest = records.get(task.getId());
            if (latest.getCompletedAt() != null) return;
            checks.add(new Check("执行条件",
                    "本次授权、连接、运行及文件持续有效",
                    "执行中止，未确认剩余步骤",
                    "UNKNOWN"));
            if ("INSTALLING".equals(latest.getState())) {
                review(latest, checks);
            } else {
                finish(latest,
                    checks,
                    "FAILED",
                    "未开始安装，预检或执行条件已失效");
            }
        }
    }

    private void run(AcceptanceTaskDo task, List<Check> checks) {
        if (!"PREFLIGHT".equals(task.getState()) || task.getActor() == null) throw new AcceptanceException(AcceptanceErrorCode.STALE);
        AcceptancePolicy policy = records.policy(task.getPolicyJson());
        DeviceDo device = guard.live(task);
        boolean viaAgent = bridge.selected(task.getDeviceId());
        String channel = viaAgent ? "AGENT" : "SSH";
        if (viaAgent) bridge.refresh(device);
        PreflightDto report = viaAgent
            ? preflight.agentAcceptance(task.getDeviceId(),
                  task.getArtifactId(),
                  paths -> bridge.probe(device, task.getPackageId(), paths))
            : preflight.check(task.getDeviceId(),
                  task.getArtifactId(),
                  PreflightService.Channel.SSH);
        for (PreflightDto.Check check : report.checks()) {
            checks.add(new Check(check.item(),
                    check.expected(),
                    check.actual(),
                    check.verdict().name()));
        }
        DeviceDto before = devices.get(task.getDeviceId());
        if (!before.freshForAcceptance(System.currentTimeMillis()) ||
            !channel.equals(before.snapshot().source()) ||
            !Objects.equals(report.sampledAt(), before.lastSyncAt()) ||
            before.lastSyncAt() < task.getStartedAt() ||
            !task.getPackageId().equals(report.packageId()) ||
            !task.getVersion().equals(report.version()) ||
            !task.getDeviceId().equals(report.deviceId()) ||
            !task.getSha256().equals(report.sha256()) ||
            report.checks().isEmpty() ||
            report.verdict() != PreflightDto.Verdict.PASS ||
            !passed(checks)) {
            finish(task,
                checks,
                "FAILED",
                "预检未通过或快照不匹配，未传输 SPK");
            return;
        }
        DeviceSnapshotDto snapshot = before.snapshot();
        task.setModel(snapshot.model());
        task.setArchitecture(snapshot.architecture());
        task.setDsmVersion(snapshot.dsmVersion());
        DevicePackageDto original = installed(task, snapshot);
        task.setInstalledVersion(original == null ? null : original.version());
        boolean baseline =
            original == null
                ? policy.baseline() == null
                : policy.baseline() != null &&
                  policy.baseline().equals(original.version());
        checks.add(new Check("安装基线",
                Objects.toString(policy.baseline(), "未安装"),
                Objects.toString(task.getInstalledVersion(), "未安装"),
                baseline ? "PASS" : "BLOCKED"));
        if (!baseline) {
            finish(task,
                checks,
                "FAILED",
                "基线不匹配，禁止覆盖、降级或重复升级");
            return;
        }
        SpkFileVerification file = store.verifyFile(task.getArtifactId());
        if (!task.getSha256().equals(file.sha256())) throw new AcceptanceException(AcceptanceErrorCode.ARTIFACT);
        guard.live(task);
        task.setChecksJson(records.encode(checks));
        Request request = new Request(device,
            policy,
            file.file(),
            task.getPackageId(),
            task.getVersion(),
            task.getSha256(),
            task.getId());
        List<Check> execution = executor.execute(request, () -> {
            guard.live(task);
            if ("PREFLIGHT".equals(task.getState())) {
                records.advance(task,
                    "INSTALLING",
                    "预检通过，开始本次授权的设备操作");
            }
        });
        checks.addAll(execution);
        if (!"INSTALLING".equals(task.getState())) {
            finish(task,
                checks,
                "FAILED",
                "执行通道未就绪或设备拒绝操作，未提交变更");
            return;
        }
        if (execution.isEmpty() ||
            execution.stream().anyMatch(c -> "UNKNOWN".equals(c.verdict()))) {
            review(task, checks);
            return;
        }
        if (!passed(execution)) {
            finish(task,
                checks,
                "FAILED",
                "测试机检查未通过，请核对现场和可用副本");
            return;
        }
        guard.live(task);
        long afterStart = System.currentTimeMillis();
        if (viaAgent) bridge.refresh(device);
        DeviceDto after = viaAgent
            ? agents.sync(task.getDeviceId())
            : devices.sync(task.getDeviceId());
        DeviceSnapshotDto actual = after.snapshot();
        DevicePackageDto result =
            actual == null ? null : installed(task, actual);
        boolean confirmed =
            after.freshForAcceptance(System.currentTimeMillis()) &&
            channel.equals(actual.source()) &&
            (!viaAgent || after.lastSyncAt() >= afterStart) &&
            Objects.equals(task.getArchitecture(), actual.architecture()) &&
            Objects.equals(task.getModel(), actual.model()) &&
            Objects.equals(task.getDsmVersion(), actual.dsmVersion()) &&
            result != null &&
            "RUNNING".equals(result.status()) &&
            task.getVersion().equals(result.version());
        checks.add(new Check("执行后重新采集",
                task.getVersion() + " RUNNING",
                result == null
                    ? "未读到目标套件"
                    : result.version() + " " + result.status(),
                confirmed ? "PASS" : "UNKNOWN"));
        guard.live(task);
        finish(task,
            checks,
            confirmed ? "PASSED" : "REVIEW",
            confirmed ? "实机验收通过" : "设备清单与执行结果不一致，请人工核对");
    }

    private boolean passed(List<Check> checks) {
        return (!checks.isEmpty() &&
            checks.stream().allMatch(c -> "PASS".equals(c.verdict())));
    }

    private DevicePackageDto installed(AcceptanceTaskDo task,
        DeviceSnapshotDto snapshot) {
        return snapshot
            .packages()
            .stream()
            .filter(p -> task.getPackageId().equals(p.packageId()))
            .findFirst()
            .orElse(null);
    }

    private void review(AcceptanceTaskDo task, List<Check> checks) {
        try {
            AcceptancePolicy policy = records.policy(task.getPolicyJson());
            DeviceDo device = guard.targets(policy).get(task.getDeviceId());
            if (device == null ||
                !guard.identity(device).equals(task.getIdentityHash()) ||
                task.getCancelRequested() != 0) {
                throw new AcceptanceException(AcceptanceErrorCode.STALE);
            }
            guard.administrator(task.getActor());
            checks.addAll(executor.review(new Request(device,
                        policy,
                        null,
                        task.getPackageId(),
                        task.getVersion(),
                        task.getSha256(),
                        task.getId())));
        } catch (RuntimeException unavailable) {
            checks.add(new Check("中断复核",
                    "原设备可只读核实",
                    "未能核对收据，请检查授权与设备状态",
                    "UNKNOWN"));
        }
        finish(task,
            checks,
            "REVIEW",
            "任务中断，保留现场等待人工复核，未重发安装");
    }

    private void finish(AcceptanceTaskDo task,
        List<Check> checks,
        String state,
        String message) {
        AcceptanceTaskDo current = records.get(task.getId());
        if (current.getCompletedAt() != null) return;
        if (current.getCancelRequested() != 0) {
            boolean uncertain = !"PREFLIGHT".equals(current.getState());
            state = uncertain ? "REVIEW" : "CANCELLED";
            message = uncertain
                ? "已停止后续操作，已提交的变更需人工复核"
                : "已取消，未传输 SPK";
        } else if (current.getRevision() != task.getRevision()) {
            throw new AcceptanceException(AcceptanceErrorCode.STALE);
        } else if ("PASSED".equals(state) &&
            current.getDeadline() <= System.currentTimeMillis()) {
            state = "REVIEW";
            message = "已超时，请人工核对设备状态";
        }
        task.setRevision(current.getRevision());
        task.setChecksJson(records.encode(checks));
        task.setCompletedAt(System.currentTimeMillis());
        records.advance(task, state, message);
        if (!"PASSED".equals(state)) tasks.cancel(task.getRunId(),
            task.getNodeId(),
            null,
            System.currentTimeMillis());
    }
}
