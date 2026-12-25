package com.morningtider.spk.acceptance.service.impl;

import com.morningtider.spk.acceptance.component.AcceptanceGuard;
import com.morningtider.spk.acceptance.component.AcceptanceRecords;
import com.morningtider.spk.acceptance.dto.AcceptancePolicy;
import com.morningtider.spk.acceptance.dto.AcceptanceStatus;
import com.morningtider.spk.acceptance.dto.AcceptanceStatus.Check;
import com.morningtider.spk.acceptance.dto.AcceptanceTaskDto;
import com.morningtider.spk.acceptance.entity.AcceptanceTaskDo;
import com.morningtider.spk.acceptance.exception.AcceptanceErrorCode;
import com.morningtider.spk.acceptance.exception.AcceptanceException;
import com.morningtider.spk.acceptance.execution.AgentBridge;
import com.morningtider.spk.acceptance.mapper.AcceptanceTaskMapper;
import com.morningtider.spk.acceptance.service.AcceptanceAdminService;
import com.morningtider.spk.acceptance.service.AcceptanceService;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.device.dto.DeviceConnectionChanged;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DevicePackageDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.entity.DeviceDo;
import com.morningtider.spk.device.service.DeviceService;
import jakarta.annotation.Resource;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 创建和轮询时只访问平台数据库。执行测试机变更由独立队列负责。
 */
@Service
public class AcceptanceServiceImpl
    implements AcceptanceService, AcceptanceAdminService
{

    private static final long DAY = Duration.ofDays(1).toMillis();

    @Resource
    private AcceptanceTaskMapper tasks;

    @Resource
    private AcceptanceRecords records;

    @Resource
    private AcceptanceGuard guard;

    @Resource
    private AgentBridge bridge;

    @Resource
    private DeviceService devices;

    @Resource
    private AuthenticationManager accountAuthenticationManager;

    @Override
    public void validate(String policyJson) {
        records.policy(policyJson);
    }

    @Transactional
    @Override
    public AcceptanceStatus tick(String projectId,
        String runId,
        String nodeId,
        String artifactId,
        String policyJson) {
        AcceptancePolicy policy = records.policy(policyJson);
        guard.active(runId, projectId);
        List<AcceptanceTaskDo> batch = tasks.batch(runId, nodeId);
        if (batch.isEmpty()) {
            Map<String, DeviceDo> targets = guard.targets(policy);
            SpkArtifactDto artifact = guard.candidate(projectId,
                runId,
                artifactId,
                policy);
            for (DeviceDo target : targets.values()) {
                create(projectId,
                    runId,
                    nodeId,
                    artifact,
                    policy,
                    target,
                    targets.size());
            }
            return new AcceptanceStatus("WAITING",
                "等待管理员逐台授权，共 " + targets.size() + " 台测试设备");
        }
        long now = System.currentTimeMillis();
        for (AcceptanceTaskDo row : batch) {
            if (row.getCancelRequested() != 0 ||
                Set.of("FAILED", "CANCELLED", "REVIEW").contains(row.getState()) ||
                (!"PASSED".equals(row.getState()) && row.getDeadline() <= now)) {
                tasks.cancel(runId, nodeId, null, now);
                String reason =
                    row.getDeadline() <= now && row.getCompletedAt() == null
                        ? "等待授权或执行超时"
                        : row.getMessage();
                return new AcceptanceStatus("FAILED",
                    "实机验收未通过，" + reason + "。重新验收请新建运行");
            }
        }
        guard.match(batch, projectId, artifactId, policy);
        long passed = batch
            .stream()
            .filter(t -> "PASSED".equals(t.getState()))
            .count();
        if (passed == batch.size()) {
            evidence(batch);
            return new AcceptanceStatus("PASSED",
                passed + " 台测试设备全部通过实机验收");
        }
        long waiting = batch
            .stream()
            .filter(t -> "AWAITING_AUTH".equals(t.getState()))
            .count();
        return new AcceptanceStatus("WAITING",
            "实机验收已通过 " +
                passed +
                " / " +
                batch.size() +
                " 台，待授权 " +
                waiting +
                " 台");
    }

    private void create(String projectId,
        String runId,
        String nodeId,
        SpkArtifactDto artifact,
        AcceptancePolicy policy,
        DeviceDo device,
        int count) {
        AcceptanceTaskDo row = new AcceptanceTaskDo();
        row.setId(UUID.randomUUID().toString());
        row.setProjectId(projectId);
        row.setRunId(runId);
        row.setNodeId(nodeId);
        row.setArtifactId(artifact.getId());
        row.setPackageId(artifact.getPackageId());
        row.setVersion(artifact.getVersion());
        row.setSha256(artifact.getSha256());
        row.setDeviceId(device.getId());
        row.setDeviceName(device.getName());
        row.setHost(device.getHost());
        row.setDeviceKey(guard.key(device));
        row.setIdentityHash(guard.identity(device));
        row.setTargetCount(count);
        row.setCreatedAt(System.currentTimeMillis());
        row.setDeadline(row.getCreatedAt() + DAY);
        row.setPolicyJson(records.encode(policy));
        row.setChecksJson("[]");
        row.setState("AWAITING_AUTH");
        row.setMessage("等待管理员单独确认目标设备和制品");
        DeviceSnapshotDto snapshot = devices.get(device.getId()).snapshot();
        if (snapshot != null) {
            row.setModel(snapshot.model());
            row.setArchitecture(snapshot.architecture());
            row.setDsmVersion(snapshot.dsmVersion());
            row.setInstalledVersion(snapshot
                    .packages()
                    .stream()
                    .filter(pkg -> row.getPackageId().equals(pkg.packageId()))
                    .map(DevicePackageDto::version)
                    .findFirst()
                    .orElse(null));
        }
        tasks.insert(row);
    }

    @Override
    public void requirePassed(String runId,
        String nodeId,
        String artifactId,
        String policyJson) {
        requireEvidence(runId, nodeId, artifactId, policyJson, false);
    }

    @Override
    public void requireCompleted(String runId,
        String nodeId,
        String artifactId,
        String policyJson) {
        requireEvidence(runId, nodeId, artifactId, policyJson, true);
    }

    private void requireEvidence(String runId,
        String nodeId,
        String artifactId,
        String policyJson,
        boolean completed) {
        List<AcceptanceTaskDo> batch = tasks.batch(runId, nodeId);
        if (batch.isEmpty()) throw new AcceptanceException(AcceptanceErrorCode.EVIDENCE);
        String projectId = batch.getFirst().getProjectId();
        if (completed) guard.completed(runId, projectId);
        else guard.active(runId, projectId);
        guard.match(batch, projectId, artifactId, records.policy(policyJson));
        evidence(batch);
    }

    private void evidence(List<AcceptanceTaskDo> batch) {
        long now = System.currentTimeMillis();
        for (AcceptanceTaskDo row : batch) {
            List<Check> checks = records.checks(row);
            if (!"PASSED".equals(row.getState()) ||
                row.getCompletedAt() == null ||
                row.getActor() == null ||
                row.getCancelRequested() != 0 ||
                row.getAuthorizedAt() == null ||
                row.getStartedAt() == null ||
                row.getCompletedAt() > now ||
                row.getCompletedAt() <= now - DAY ||
                row.getCompletedAt() > row.getDeadline() ||
                checks.isEmpty() ||
                checks
                    .stream()
                    .anyMatch(check -> !"PASS".equals(check.verdict()))) {
                throw new AcceptanceException(AcceptanceErrorCode.EVIDENCE);
            }
            DeviceDto device = devices.get(row.getDeviceId());
            DeviceSnapshotDto snapshot = device.snapshot();
            if (snapshot == null ||
                !(bridge.selected(row.getDeviceId()) ? "AGENT" : "SSH").equals(snapshot.source()) ||
                !Objects.equals(row.getModel(), snapshot.model()) ||
                !Objects.equals(row.getArchitecture(),
                    snapshot.architecture()) ||
                !Objects.equals(row.getDsmVersion(), snapshot.dsmVersion()) ||
                snapshot
                    .packages()
                    .stream()
                    .noneMatch(p ->
                            row.getPackageId().equals(p.packageId()) &&
                            row.getVersion().equals(p.version()) &&
                            "RUNNING".equals(p.status()))) {
                throw new AcceptanceException(AcceptanceErrorCode.EVIDENCE);
            }
        }
    }

    @Override
    public void cancel(String runId) {
        tasks.cancel(runId, null, null, System.currentTimeMillis());
    }

    /**
     * 配置被替换后撤销未使用的授权。
     *
     * @param event 配置变更
     */
    @EventListener
    public void changed(DeviceConnectionChanged event) {
        tasks.cancel(null, null, event.id(), System.currentTimeMillis());
    }

    @Override
    public List<AcceptanceTaskDto> recent(String runId) {
        return tasks.recent(runId).stream().map(records::describe).toList();
    }

    @Override
    public AcceptanceTaskDto authorize(String id,
        String actor,
        String password,
        Long revision,
        String host,
        String sha256) {
        AcceptanceTaskDo row = records.get(id);
        if (!"AWAITING_AUTH".equals(row.getState()) ||
            !Objects.equals(revision, row.getRevision())) throw new AcceptanceException(AcceptanceErrorCode.STALE);
        if (!row.getHost().equals(host) ||
            !row.getSha256().equals(sha256) ||
            password == null ||
            password.isBlank()) {
            throw new AcceptanceException(AcceptanceErrorCode.DENIED);
        }
        try {
            Authentication confirmed =
                accountAuthenticationManager.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(actor,
                        password));
            if (!confirmed.isAuthenticated() ||
                !actor.equals(confirmed.getName()) ||
                confirmed
                    .getAuthorities()
                    .stream()
                    .noneMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()))) {
                throw new AcceptanceException(AcceptanceErrorCode.DENIED);
            }
        } catch (AuthenticationException failure) {
            throw new AcceptanceException(AcceptanceErrorCode.DENIED);
        }
        guard.administrator(actor);
        guard.live(row);
        row.setActor(actor);
        row.setAuthorizedAt(System.currentTimeMillis());
        row.setDeadline(row.getAuthorizedAt() +
                1000L * records.policy(row.getPolicyJson()).timeoutSeconds());
        records.advance(row, "QUEUED", "已授权，等待同组授权完成及设备空闲");
        return records.describe(row);
    }

    @Override
    @Transactional
    public AcceptanceTaskDto stop(String id) {
        AcceptanceTaskDo row = records.get(id);
        if (row.getCompletedAt() != null) throw new AcceptanceException(AcceptanceErrorCode.STALE);
        tasks.cancel(row.getRunId(),
            row.getNodeId(),
            null,
            System.currentTimeMillis());
        return records.describe(records.get(id));
    }
}
