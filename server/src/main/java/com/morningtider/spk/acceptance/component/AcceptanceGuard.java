package com.morningtider.spk.acceptance.component;

import com.morningtider.spk.acceptance.dto.AcceptancePolicy;
import com.morningtider.spk.acceptance.entity.AcceptanceTaskDo;
import com.morningtider.spk.acceptance.exception.AcceptanceErrorCode;
import com.morningtider.spk.acceptance.exception.AcceptanceException;
import com.morningtider.spk.acceptance.execution.AgentBridge;
import com.morningtider.spk.acceptance.mapper.AcceptanceTaskMapper;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.entity.SpkOriginDo;
import com.morningtider.spk.artifact.mapper.SpkSourceMapper;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.auth.mapper.AdminAccountMapper;
import com.morningtider.spk.device.entity.DeviceDo;
import com.morningtider.spk.device.mapper.DeviceMapper;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import jakarta.annotation.Resource;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.commons.codec.digest.DigestUtils;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 任务创建、重新授权、远端变更和证据放行共用的身份核对。
 */
@Component
public class AcceptanceGuard {

    @Resource
    private DeviceMapper devices;

    @Resource
    private AgentBridge bridge;

    /**
     * 没有 SSH 指纹的测试机以设备编号加锁，身份轮换不会绕过互斥。
     *
     * @param device 设备
     * @return 设备互斥键
     */
    public String key(DeviceDo device) {
        return StringUtils.hasText(device.getFingerprint())
            ? device.getFingerprint()
            : "agent-" + device.getId();
    }

    @Resource
    private AcceptanceRecords records;

    @Resource
    private AcceptanceTaskMapper tasks;

    @Resource
    private UpstreamWorkflowRunMapper runs;

    @Resource
    private AdminAccountMapper accounts;

    @Resource
    private PackageStore store;

    @Resource
    private SpkSourceMapper sources;

    @Resource
    private SpkSourceService sourcePolicy;

    /**
     * 仅展开一次目标集合。组成员有任意无效配置则拒绝整组。
     *
     * @param policy 已校验的规则
     * @return 以设备标识索引的测试设备
     */
    public Map<String, DeviceDo> targets(AcceptancePolicy policy) {
        List<DeviceDo> all = devices.selectList(null);
        Map<String, DeviceDo> result = new HashMap<>();
        Set<String> keys = new HashSet<>();
        for (DeviceDo target : all) {
            boolean included =
                policy.deviceId() != null
                    ? policy.deviceId().equals(target.getId())
                    : policy.groupName().equals(target.getGroupName());
            if (!included) continue;
            if (!target.isEnabled() ||
                !"TEST".equals(target.getEnvironment()) ||
                (!bridge.selected(target.getId()) &&
                    (!StringUtils.hasText(target.getCiphertext()) ||
                        !StringUtils.hasText(target.getUsername()) ||
                        !StringUtils.hasText(target.getFingerprint()))) ||
                !keys.add(key(target)) ||
                all
                    .stream()
                    .anyMatch(other ->
                            !"TEST".equals(other.getEnvironment()) &&
                            overlaps(target, other))) {
                throw new AcceptanceException(AcceptanceErrorCode.DEVICE);
            }
            result.put(target.getId(), target);
        }
        if (result.isEmpty() || result.size() > 32) throw new AcceptanceException(AcceptanceErrorCode.DEVICE);
        return result;
    }

    private boolean overlaps(DeviceDo target, DeviceDo other) {
        if (key(target).equals(key(other))) return true;
        if (target.getPort() != other.getPort()) return false;
        for (String host : Arrays.asList(target.getHost(),
            target.getFallbackHost())) {
            if (StringUtils.hasText(host) &&
                (host.equalsIgnoreCase(other.getHost()) ||
                    host.equalsIgnoreCase(other.getFallbackHost()))) return true;
        }
        return false;
    }

    /**
     * 采集快照会改变设备修订号，验收身份只绑定连接与分组配置。
     *
     * @param row 设备
     * @return 不可公开的配置摘要
     */
    public String identity(DeviceDo row) {
        String identity = DigestUtils.sha256Hex(records.encode(Arrays.asList(row.getId(),
                    row.getHost(),
                    row.getPort(),
                    row.getFallbackHost(),
                    row.getUsername(),
                    row.getFingerprint(),
                    row.getEnvironment(),
                    row.getGroupName(),
                    row.getAuthType(),
                    row.getCiphertext())));
        return bridge.selected(row.getId())
            ? DigestUtils.sha256Hex(identity + ":" + bridge.binding(row))
            : identity;
    }

    /**
     * 限制为本项目流水线构建的原始制品，人工上传后重复入库不能获得权限。
     *
     * @param projectId 当前项目
     * @param runId 当前运行
     * @param artifactId 候选制品
     * @param policy 验收规则
     * @return 制品元数据
     */
    public SpkArtifactDto candidate(String projectId,
        String runId,
        String artifactId,
        AcceptancePolicy policy) {
        SpkArtifactDto artifact = store.find(artifactId, false);
        SpkOriginDo origin = sources.original(artifactId);
        if (!Set.of("DRAFT", "APPROVED", "PUBLISHED").contains(artifact.getState()) ||
            origin == null ||
            !"BUILD".equals(origin.getKind()) ||
            !projectId.equals(origin.getProjectId()) ||
            !StringUtils.hasText(origin.getRunId()) ||
            !StringUtils.hasText(origin.getBuildRevisionId()) ||
            !SpkVersion.isNumeric(artifact.getVersion()) ||
            (policy.baseline() != null &&
                SpkVersion.compare(artifact.getVersion(), policy.baseline()) <=
                    0)) {
            throw new AcceptanceException(AcceptanceErrorCode.ARTIFACT);
        }
        sourcePolicy.requireAllowed(artifact, runId);
        return artifact;
    }

    /**
     * 核实授权和运行的有效性，防止已取消、改配或替换制品的任务继续操作。
     *
     * @param row 当前锁定的任务
     * @return 本次允许使用的测试连接
     */
    public DeviceDo live(AcceptanceTaskDo row) {
        AcceptanceTaskDo current = records.get(row.getId());
        if (current.getRevision() != row.getRevision() ||
            current.getCancelRequested() != 0 ||
            current.getDeadline() <= System.currentTimeMillis()) throw new AcceptanceException(AcceptanceErrorCode.STALE);
        active(row.getRunId(), row.getProjectId());
        List<AcceptanceTaskDo> batch = tasks.batch(row.getRunId(),
            row.getNodeId());
        if (batch
                .stream()
                .anyMatch(t ->
                        t.getCancelRequested() != 0 ||
                        Set.of("FAILED",
                            "CANCELLED",
                            "REVIEW",
                            "RECONCILING").contains(t.getState()))) {
            throw new AcceptanceException(AcceptanceErrorCode.STALE);
        }
        if (row.getActor() != null) administrator(row.getActor());
        return match(batch,
            row.getProjectId(),
            row.getArtifactId(),
            records.policy(row.getPolicyJson())).get(row.getDeviceId());
    }

    /**
     * 在放行前重新比对冻结的设备集合、配置及候选文件。
     *
     * @param batch 同节点的全部记录
     * @param projectId 项目
     * @param artifactId 目标制品
     * @param policy 固定策略
     * @return 当前连接
     */
    public Map<String, DeviceDo> match(List<AcceptanceTaskDo> batch,
        String projectId,
        String artifactId,
        AcceptancePolicy policy) {
        if (batch.isEmpty()) throw new AcceptanceException(AcceptanceErrorCode.EVIDENCE);
        Map<String, DeviceDo> selected = targets(policy);
        SpkArtifactDto artifact = candidate(projectId,
            batch.getFirst().getRunId(),
            artifactId,
            policy);
        String json = records.encode(policy);
        if (selected.size() != batch.size()) throw new AcceptanceException(AcceptanceErrorCode.EVIDENCE);
        for (AcceptanceTaskDo row : batch) {
            DeviceDo device = selected.get(row.getDeviceId());
            if (device == null ||
                !identity(device).equals(row.getIdentityHash()) ||
                row.getTargetCount() != batch.size() ||
                !projectId.equals(row.getProjectId()) ||
                !json.equals(row.getPolicyJson()) ||
                !artifactId.equals(row.getArtifactId()) ||
                !artifact.getSha256().equals(row.getSha256()) ||
                !artifact.getPackageId().equals(row.getPackageId()) ||
                !artifact.getVersion().equals(row.getVersion())) {
                throw new AcceptanceException(AcceptanceErrorCode.EVIDENCE);
            }
        }
        return selected;
    }

    /**
     * 核对管理员尚未被撤权。
     *
     * @param actor 授权人
     */
    public void administrator(String actor) {
        String role = accounts.findRole(actor);
        if (accounts.selectById(actor) == null ||
            (role != null && !"ADMIN".equals(role))) throw new AcceptanceException(AcceptanceErrorCode.DENIED);
    }

    /**
     * 复查已成功结束的运行，排除失败与取消。
     *
     * @param runId 流程运行
     * @param projectId 目标项目
     */
    public void completed(String runId, String projectId) {
        UpstreamWorkflowRunDo run = runs.selectById(runId);
        if (run == null ||
            !projectId.equals(run.getProjectId()) ||
            runs.cancellation(runId) != null ||
            !"SUCCEEDED".equals(run.getState())) throw new AcceptanceException(AcceptanceErrorCode.STALE);
    }

    /**
     * 拒绝已结束、已撤回或项目不匹配的运行。
     *
     * @param runId 流程运行
     * @param projectId 目标项目
     */
    public void active(String runId, String projectId) {
        UpstreamWorkflowRunDo run = runs.selectById(runId);
        if (run == null ||
            !projectId.equals(run.getProjectId()) ||
            runs.cancellation(runId) != null ||
            !Set.of("QUEUED", "RUNNING", "WAITING").contains(run.getState())) throw new AcceptanceException(AcceptanceErrorCode.STALE);
    }
}
